/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.hydra

import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_WIRE_GUARD

/**
 * How a connect reaches a location a hydra entry fronts: a server list location whose datacenter a
 * front names, or a static IP whose server a static IP entry names. Such a location is reached through
 * its entry, with WireGuard, or not at all: no other protocol or direct address.
 */
sealed interface HydraRoute {
    val entry: HydraEntry

    /** WireGuard to the location, with [entry]'s address as the peer endpoint. */
    data class Through(
        override val entry: HydraEntry,
    ) : HydraRoute

    /** The user picked a protocol hydra cannot carry, so the connect is refused. */
    data class NeedsWireGuard(
        override val entry: HydraEntry,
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
        ): HydraRoute? = through(profile?.frontFor(datacenterId), protocol, protocolChosenByUser)

        /**
         * @param server the static IP's WireGuard server, its [wireGuardServer].
         * @return null when no static IP entry names the server: connect as without a profile.
         */
        fun decideForStaticIp(
            profile: HydraProfile?,
            server: String?,
            protocol: String,
            protocolChosenByUser: Boolean,
        ): HydraRoute? = through(profile?.staticIpFor(server), protocol, protocolChosenByUser)

        private fun through(
            entry: HydraEntry?,
            protocol: String,
            protocolChosenByUser: Boolean,
        ): HydraRoute? {
            entry ?: return null
            return if (protocol != PROTO_WIRE_GUARD && protocolChosenByUser) {
                NeedsWireGuard(entry)
            } else {
                Through(entry)
            }
        }
    }
}
