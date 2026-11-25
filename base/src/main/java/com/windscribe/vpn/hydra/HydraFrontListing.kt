/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.hydra

import com.windscribe.vpn.serverlist.entity.Datacenter
import com.windscribe.vpn.serverlist.entity.StaticRegion

/**
 * A front as Preferences lists it. [name] is the server list's own name for the datacenter when
 * [inServerList]; otherwise it is the profile's free-text label, which proves nothing, else the
 * datacenter's hostname, else its id.
 */
data class HydraFrontListing(
    val name: String,
    val inServerList: Boolean,
)

/** Each front, named by the datacenter in [datacenters] with its id. */
fun HydraProfile.listing(datacenters: List<Datacenter>): List<HydraFrontListing> =
    fronts.map { front ->
        val name =
            datacenters
                .firstOrNull { front.fronts(it.id) }
                ?.let { listOfNotNull(it.nodeName, it.nickName).filter(String::isNotBlank).joinToString(" ") }
                ?.ifBlank { null }
        HydraFrontListing(
            name = name ?: front.location.ifBlank { front.datacenter ?: front.datacenterId.toString() },
            inServerList = name != null,
        )
    }

/**
 * One line of what Preferences says about a profile's locations. [All], [Front] and [StaticIp] are what
 * the user has to select to go through hydra; [More] and [Hint] support them.
 */
sealed interface HydraLocationLine {
    /** The profile fronts every datacenter. */
    data object All : HydraLocationLine

    /** A front by name; one not in the server list is marked so. */
    data class Front(
        val listing: HydraFrontListing,
    ) : HydraLocationLine

    /**
     * A static IP by [name]: the static IP list's own name for it when [inStaticIps], else the entry's
     * server, which none of the user's static IPs is on.
     */
    data class StaticIp(
        val name: String,
        val inStaticIps: Boolean,
    ) : HydraLocationLine

    /** How many fronts and static IPs are left unnamed. */
    data class More(
        val count: Int,
    ) : HydraLocationLine

    /** Select the location to go through hydra: [single] when the profile fronts one. */
    data class Hint(
        val single: Boolean,
    ) : HydraLocationLine

    companion object {
        /** Fronts and static IPs named before the rest are counted. */
        const val NAMED = 3
    }
}

/**
 * The profile's locations as Preferences shows them: all of them, or the fronts named against
 * [datacenters]; then each static IP entry as the user's static IPs in [staticRegions] on its server.
 * The first [HydraLocationLine.NAMED] of those are named and the rest counted, and the hint to select
 * one follows unless all are fronted.
 */
fun HydraProfile.locationLines(
    datacenters: List<Datacenter>,
    staticRegions: List<StaticRegion>,
): List<HydraLocationLine> {
    val allFronted = all && fronts.isNotEmpty()
    val frontLines = if (allFronted) emptyList() else listing(datacenters).map { HydraLocationLine.Front(it) }
    val staticIpLines =
        staticIps.flatMap { entry ->
            staticRegions
                .filter { it.wireGuardServer == entry.server }
                .map { it.displayName }
                .filter(String::isNotBlank)
                .map { HydraLocationLine.StaticIp(it, inStaticIps = true) }
                .ifEmpty { listOf(HydraLocationLine.StaticIp(entry.server, inStaticIps = false)) }
        }
    val listed = frontLines + staticIpLines
    return buildList {
        if (allFronted) add(HydraLocationLine.All)
        addAll(listed.take(HydraLocationLine.NAMED))
        if (listed.size > HydraLocationLine.NAMED) add(HydraLocationLine.More(listed.size - HydraLocationLine.NAMED))
        if (!allFronted) add(HydraLocationLine.Hint(single = listed.size == 1))
    }
}
