/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.hydra

import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_WIRE_GUARD

/**
 * How a connect reaches a server list location whose datacenter a hydra front names. Such a location
 * is reached through its front, with WireGuard, or not at all: no other protocol or direct address.
 */
sealed interface HydraRoute {
    val front: HydraFront

    /** WireGuard to a node of the datacenter, with [front]'s entry as the peer endpoint. */
    data class Through(
        override val front: HydraFront,
    ) : HydraRoute

    /** The user picked a protocol hydra cannot carry, so the connect is refused. */
    data class NeedsWireGuard(
        override val front: HydraFront,
    ) : HydraRoute

    companion object {
        /**
         * @param datacenterId the id of the datacenter being connected to (`Datacenter.id`).
         * @param protocolChosenByUser the attempt's protocol is the user's own pick, not the app's.
         * @return null when no front names the datacenter: connect as without a profile.
         */
        fun decide(
            profile: HydraProfile?,
            datacenterId: Int,
            protocol: String,
            protocolChosenByUser: Boolean,
        ): HydraRoute? {
            val front = profile?.frontFor(datacenterId) ?: return null
            return if (protocol != PROTO_WIRE_GUARD && protocolChosenByUser) {
                NeedsWireGuard(front)
            } else {
                Through(front)
            }
        }
    }
}
