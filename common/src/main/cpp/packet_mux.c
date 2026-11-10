/*
 * Copyright (c) 2026 Windscribe Limited.
 */

#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <sys/socket.h>
#include <unistd.h>

/*
 * android.system.Os.fcntlInt is public SDK only from API 30; below that the hidden-API check
 * denies the call outright, so the descriptor flags have to be set through libc.
 *
 * Returns errno, or 0 on success.
 */
JNIEXPORT jint JNICALL
Java_com_windscribe_common_tunnel_PacketMux_nativeSetNonBlocking(JNIEnv *env, jclass clazz, jint fd) {
    (void) env;
    (void) clazz;

    int flags = fcntl(fd, F_GETFL, 0);
    if (flags == -1) {
        return errno;
    }
    if (fcntl(fd, F_SETFL, flags | O_NONBLOCK) == -1) {
        return errno;
    }
    return 0;
}

/* One per pump thread; the two pumps never share. */
static __thread unsigned char g_buf[65536];

/*
 * Forwards up to `budget` packets from srcFd to dstFd, stopping on EAGAIN. Doing the burst here
 * costs one JNI transition instead of two per packet.
 *
 * Both descriptors are non-blocking, so a congested peer costs a dropped packet, as in Java.
 *
 * Returns packets forwarded, or -1 if the descriptor is gone.
 */
JNIEXPORT jint JNICALL
Java_com_windscribe_common_tunnel_PacketMux_nativeDrain(JNIEnv *env, jclass clazz,
                                                        jint srcFd, jint dstFd,
                                                        jint maxLen, jint budget) {
    (void) env;
    (void) clazz;

    if (maxLen <= 0 || (size_t) maxLen > sizeof(g_buf)) {
        maxLen = (jint) sizeof(g_buf);
    }

    jint forwarded = 0;
    for (jint i = 0; i < budget; i++) {
        ssize_t n = read(srcFd, g_buf, (size_t) maxLen);
        if (n < 0) {
            if (errno == EINTR) {
                i--;
                continue;
            }
            if (errno == EAGAIN || errno == EWOULDBLOCK) {
                break; /* nothing left queued */
            }
            /* EBADF/ECONNRESET/EPIPE: the descriptor moved or the peer went away. */
            return forwarded > 0 ? forwarded : -1;
        }
        if (n == 0) {
            break; /* EOF */
        }

        for (;;) {
            ssize_t w = write(dstFd, g_buf, (size_t) n);
            if (w >= 0) {
                forwarded++;
                break;
            }
            if (errno == EINTR) {
                continue;
            }
            /* EAGAIN: peer congested. Drop, as the Java path does, rather than spin. */
            break;
        }
    }
    return forwarded;
}
