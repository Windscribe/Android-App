# Packet path

How a packet gets between the TUN and the protocol engine, and what that costs.

See [VPN backend](VPN_BACKEND.md) for who owns the TUN and how engines attach.

## Two paths

An engine is handed one of two descriptors when it starts.

| | Engine receives | Mux in the path |
|---|---|---|
| **Direct** | a `dup` of the TUN | no |
| **Muxed** | one end of a socketpair | yes, two pump threads |

`TunnelManager.connect()` takes the direct path when both hold:

- the engine declares `VpnEngine.supportsDirectTun()` — only WireGuard does
- no DNS stage is installed, i.e. the user is not on proxy DNS

Otherwise it attaches through `PacketMux`.

The socketpair exists so an engine, which closes the descriptor it is given, cannot take the
interface down with it. A `dup` satisfies that on its own: the engine closes its dup, the host's TUN
survives, and the next engine gets a fresh one. What the socketpair buys *over* a dup is the ability
to see the packets, which only DNS interception needs.

## Why the direct path exists

The mux costs a thread handoff per packet. Measured on a 32-bit TV, backgrounded: 104 ms of CPU per
MB and ~570 extra context switches per MB, with the ingress pump taking 208 **non-voluntary**
switches per MB — it is preempted, not blocking. That is why contention hurts the muxed path
disproportionately.

Batching the socketpair with `recvmmsg`/`sendmmsg`, enlarging its buffers, and sharding the writes
across threads were each measured and discarded. The first two changed nothing; sharding was slower,
because a `VpnService` tun is single-queue and concurrent writes contend on one kernel lock. The cost
is the handoff, so the only thing that removes it is not having one.

## Constraints on the direct path

**The TUN cannot be replaced underneath a direct engine.** The engine holds a dup of the descriptor
it was given, and only a fresh attach can hand it another. `PacketMux.setTun()` reports a mux failure
in that case so the session is rebuilt rather than going silently dead.

This is why IKEv2 does not opt in: `excludeSelfWhileHolding()` replaces the TUN mid-connect, so a
direct IKEv2 engine is left holding the old one and carries nothing.

**Traffic counters stop.** `PacketMux.traffic()` sees no plaintext while bypassed. Callers that watch
it must substitute the engine's own counters — see the WireGuard traffic monitor in
[VPN backend](VPN_BACKEND.md).

## Muxed path

Two pump threads, one per direction, each polling `{source, wakeup pipe}`:

- a poll drains to `EAGAIN` rather than polling per packet, bounded by `DRAIN_BUDGET`
- the burst runs in `nativeDrain`, so it costs one JNI transition instead of two per packet
- egress keeps the Java path whenever a DNS stage is installed, so interception is unaffected
- `POLLERR`/`POLLHUP`/`POLLNVAL` on the source ends the pump; the descriptor only changes with the
  epoch, which arrives on the wakeup pipe

## Engine thread priority

The threads that carry packets must not sit behind ordinary background work. Each engine raises
priority where its workers are created, because each inherits it differently:

| Engine | Workers | Raised in |
|---|---|---|
| WireGuard | Go runtime threads | `GoBackend` — around `loadLibrary` and `wgTurnOn`, then restored |
| IKEv2 | charon's pool | `CharonVpnService.run()` |
| OpenVPN | `libovpnexec.so` child process | `OpenVPNThread.run()`, inherited at fork |

Go's threads inherit from whichever thread first calls into Go, so the raise is scoped to that call
and restored afterwards — the dispatcher thread is shared and must not keep it.
