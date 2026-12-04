/* SPDX-License-Identifier: Apache-2.0
 *
 * Copyright © 2024 Windscribe Limited. All Rights Reserved.
 */

#include <android/set_abort_message.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdlib.h>
#include <stddef.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define ABORT_MSG_CAPACITY 4096
#define READ_CHUNK 4000

/* How long the signal handler yields to the drain thread before giving up. */
#define ABORT_HANDOFF_MAX_MS 500

/* Bounded extra draining so the message carries the goroutine stack, not just the
 * first line. Worst case DRAIN_ROUNDS * DRAIN_QUIET_MS, inside the handoff. */
#define DRAIN_ROUNDS 16
#define DRAIN_QUIET_MS 25

/* Play vitals displays only the abort message's first line, and for signal
 * crashes the report opens with just "SIGSEGV: segmentation violation". The
 * summary line prepended to the report carries the header plus the first frame
 * of the dying goroutine, so the one line vitals keeps identifies the crash. */
#define SUMMARY_CAPACITY 320

static struct sigaction previous_sigabrt;
/* Set once the runtime has raised, which it only does after writing the whole
 * report - so it doubles as "no more output is coming". */
static volatile sig_atomic_t runtime_raised;
static char abort_msg[ABORT_MSG_CAPACITY];
static char final_msg[SUMMARY_CAPACITY + ABORT_MSG_CAPACITY];
static size_t abort_msg_len;
static int crash_pipe_fd;

static void append_abort_msg(const char *data, size_t len)
{
	size_t space = ABORT_MSG_CAPACITY - 1 - abort_msg_len;

	if (space == 0)
		return;
	if (len > space)
		len = space;
	memcpy(abort_msg + abort_msg_len, data, len);
	abort_msg_len += len;
	abort_msg[abort_msg_len] = '\0';
}

static const char *after_last_slash(const char *start, const char *end)
{
	const char *p;

	for (p = end; p > start; p--)
		if (p[-1] == '/')
			return p;
	return start;
}

static int runtime_frame(const char *line, size_t len)
{
	static const char *const prefixes[] = { "runtime.", "runtime:", "internal/", "panic(", "created by " };
	size_t i;

	for (i = 0; i < sizeof(prefixes) / sizeof(prefixes[0]); i++) {
		size_t n = strlen(prefixes[i]);

		if (len >= n && memcmp(line, prefixes[i], n) == 0)
			return 1;
	}
	return 0;
}

static size_t append_capped(char *dst, size_t pos, size_t cap, const char *src, size_t len)
{
	size_t space = cap - 1 - pos;

	if (len > space)
		len = space;
	memcpy(dst + pos, src, len);
	return pos + len;
}

static void set_summarized_abort_msg(void)
{
	char summary[SUMMARY_CAPACITY];
	const char *header_end = memchr(abort_msg, '\n', abort_msg_len);
	const char *func = NULL, *func_end = NULL;
	const char *loc = NULL, *loc_end = NULL;
	const char *line;
	size_t pos;

	if (header_end == NULL) {
		android_set_abort_message(abort_msg);
		return;
	}

	for (line = header_end + 1; *line != '\0';) {
		const char *eol = strchr(line, '\n');
		size_t len = eol ? (size_t)(eol - line) : strlen(line);

		if (len > 0 && line[0] != '\t' && memchr(line, '(', len) != NULL &&
		    !runtime_frame(line, len)) {
			const char *args = line + len;
			const char *p;

			/* The argument list opens after an identifier character; a '('
			 * after '.' is a receiver like "(*Peer)". */
			for (p = line + 1; p < line + len; p++) {
				if (*p == '(' && p[-1] != '.') {
					args = p;
					break;
				}
			}
			func = after_last_slash(line, args);
			func_end = args;

			/* "\t/path/file.go:123 +0xabc" on the following line. */
			if (eol != NULL && eol[1] == '\t') {
				const char *l = eol + 2;
				const char *lend = strchr(l, '\n');

				if (lend == NULL)
					lend = abort_msg + abort_msg_len;
				loc = after_last_slash(l, lend);
				for (p = loc; p + 1 < lend; p++) {
					if (p[0] == ' ' && p[1] == '+') {
						lend = p;
						break;
					}
				}
				loc_end = lend;
			}
			break;
		}
		if (eol == NULL)
			break;
		line = eol + 1;
	}

	if (func == NULL) {
		android_set_abort_message(abort_msg);
		return;
	}

	if (header_end > abort_msg) {
		pos = append_capped(summary, 0, sizeof(summary), abort_msg, (size_t)(header_end - abort_msg));
		pos = append_capped(summary, pos, sizeof(summary), " @ ", 3);
	} else {
		/* "fatal error:" headers print before the runtime marks itself dying, so
		 * they reach stderr but never this pipe - the report starts blank. */
		pos = append_capped(summary, 0, sizeof(summary), "go crash @ ", 11);
	}
	pos = append_capped(summary, pos, sizeof(summary), func, (size_t)(func_end - func));
	if (loc != NULL && loc_end > loc) {
		pos = append_capped(summary, pos, sizeof(summary), " ", 1);
		pos = append_capped(summary, pos, sizeof(summary), loc, (size_t)(loc_end - loc));
	}
	summary[pos] = '\0';

	pos = append_capped(final_msg, 0, sizeof(final_msg), summary, pos);
	pos = append_capped(final_msg, pos, sizeof(final_msg), "\n", 1);
	pos = append_capped(final_msg, pos, sizeof(final_msg), abort_msg, abort_msg_len);
	final_msg[pos] = '\0';
	android_set_abort_message(final_msg);
}

/* Has to be a plain pthread: runtime.fatalpanic calls freezetheworld() before it
 * prints, so no goroutine will be scheduled again. */
static void *crash_reader(void *unused)
{
	char chunk[READ_CHUNK];
	int rounds;

	(void)unused;
	pthread_setname_np(pthread_self(), "go-crash-drain");

	/* Blocks until the runtime writes a report. Nothing else is ever written to
	 * this pipe, so anything arriving here means the process is dying. */
	for (;;) {
		ssize_t n = read(crash_pipe_fd, chunk, sizeof(chunk));

		if (n < 0) {
			if (errno == EINTR)
				continue;
			return NULL;
		}
		if (n == 0)
			return NULL;
		append_abort_msg(chunk, (size_t)n);
		break;
	}

	/* Until the runtime has raised and nothing more is queued. A quiet pipe alone is
	 * not enough: formatting the goroutine stack leaves a gap after the first line. */
	for (rounds = 0; rounds < DRAIN_ROUNDS && abort_msg_len < ABORT_MSG_CAPACITY - 1; rounds++) {
		struct pollfd pfd;
		ssize_t n;

		pfd.fd = crash_pipe_fd;
		pfd.events = POLLIN;
		pfd.revents = 0;
		if (poll(&pfd, 1, DRAIN_QUIET_MS) > 0 && (pfd.revents & POLLIN) != 0) {
			n = read(crash_pipe_fd, chunk, sizeof(chunk));
			if (n <= 0)
				break;
			append_abort_msg(chunk, (size_t)n);
			continue;
		}
		if (runtime_raised)
			break;
	}

	set_summarized_abort_msg();

	/* Normal thread context, handler removed first: an abort() from inside a signal
	 * handler loses the message. The runtime logs the full report under tag "Go". */
	sigaction(SIGABRT, &previous_sigabrt, NULL);
	abort();
	return NULL;
}

/* Go writes its whole report before raising, so the drain thread has data waiting and
 * only needs scheduling. Sleeping yields to it so it aborts from normal thread context,
 * the only way the message survives.
 *
 * Safe to take this handler: sigInstallGoHandler skips every non-_SigPanic signal in
 * c-archive and c-shared builds. */
static void await_drain_then_die(int sig, siginfo_t *info, void *ctx)
{
	int i;

	(void)sig;
	(void)ctx;

	/* A real abort() from elsewhere in the process already carries its own
	 * message. Don't delay it. */
	if (info == NULL || info->si_code == SI_QUEUE) {
		sigaction(SIGABRT, &previous_sigabrt, NULL);
		raise(SIGABRT);
		return;
	}

	runtime_raised = 1;

	for (i = 0; i < ABORT_HANDOFF_MAX_MS; i++) {
		struct timespec one_ms = { 0, 1000000 };

		nanosleep(&one_ms, NULL);
	}

	/* The drain never got there; die without a message rather than hang. */
	sigaction(SIGABRT, &previous_sigabrt, NULL);
	raise(SIGABRT);
}

/* Takes ownership of pipe_fd, which is deliberately never closed: a broken pipe
 * would stall the runtime mid-report. */
int wgStartCrashReader(int pipe_fd)
{
	pthread_t thread;
	struct sigaction sa;

	crash_pipe_fd = pipe_fd;
	fcntl(pipe_fd, F_SETPIPE_SZ, 1 << 20);
	if (pthread_create(&thread, NULL, crash_reader, NULL) != 0)
		return -1;
	pthread_detach(thread);

	memset(&sa, 0, sizeof(sa));
	sa.sa_sigaction = await_drain_then_die;
	/* SA_ONSTACK because this arrives on a Go thread, which runs on an altstack. */
	sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
	sigemptyset(&sa.sa_mask);
	sigaction(SIGABRT, &sa, &previous_sigabrt);

	return 0;
}
