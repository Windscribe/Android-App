/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.hydra

import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_WIRE_GUARD

/**
 * How a connect reaches a server list location that a hydra front names. Such a location is reached
 * through its front, with WireGuard, or not at all: no other node, protocol or direct address.
 */
sealed interface HydraRoute {
    val front: HydraFront

    /** WireGuard to the node at [nodeIndex], with [front]'s entry as the peer endpoint. */
    data class Through(
        val nodeIndex: Int,
        val hostname: String,
        override val front: HydraFront,
    ) : HydraRoute

    /** The user picked a protocol hydra cannot carry, so the connect is refused. */
    data class NeedsWireGuard(
        override val front: HydraFront,
    ) : HydraRoute

    companion object {
        /**
         * @param protocolChosenByUser the attempt's protocol is the user's own pick, not the app's.
         * @return null when no front names any of [nodeHostnames]: connect as without a profile.
         */
        fun decide(
            profile: HydraProfile?,
            nodeHostnames: List<String?>,
            protocol: String,
            protocolChosenByUser: Boolean,
        ): HydraRoute? {
            val nodeIndex = profile?.preferredNodeIndex(nodeHostnames) ?: return null
            if (nodeIndex == -1) return null
            val hostname = nodeHostnames[nodeIndex] ?: return null
            val front = profile.frontFor(hostname) ?: return null
            return if (protocol != PROTO_WIRE_GUARD && protocolChosenByUser) {
                NeedsWireGuard(front)
            } else {
                Through(nodeIndex, hostname, front)
            }
        }
    }
}
