/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.hydra

import com.windscribe.vpn.serverlist.entity.Datacenter

/**
 * A front as Preferences lists it. [name] is the server list's own name for the datacenter when
 * [inServerList]; otherwise it is the profile's free-text label, which proves nothing.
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
            name = name ?: front.location.ifBlank { front.datacenter },
            inServerList = name != null,
        )
    }

/**
 * One line of what Preferences says about a profile's locations. [All] and [Front] are what the user
 * has to select to go through hydra; [More] and [Hint] support them.
 */
sealed interface HydraLocationLine {
    /** The profile fronts every datacenter. */
    data object All : HydraLocationLine

    /** A front by name; one not in the server list is marked so. */
    data class Front(
        val listing: HydraFrontListing,
    ) : HydraLocationLine

    /** How many fronts are left unnamed. */
    data class More(
        val count: Int,
    ) : HydraLocationLine

    /** Select the location to go through hydra: [single] when the profile fronts one. */
    data class Hint(
        val single: Boolean,
    ) : HydraLocationLine

    companion object {
        /** Fronts named before the rest are counted. */
        const val NAMED = 3
    }
}

/**
 * The profile's locations as Preferences shows them: all of them, or the first [HydraLocationLine.NAMED]
 * fronts named against [datacenters], how many more, and the hint to select one.
 */
fun HydraProfile.locationLines(datacenters: List<Datacenter>): List<HydraLocationLine> {
    if (all) return listOf(HydraLocationLine.All)
    val listed = listing(datacenters)
    return buildList {
        listed.take(HydraLocationLine.NAMED).forEach { add(HydraLocationLine.Front(it)) }
        if (listed.size > HydraLocationLine.NAMED) add(HydraLocationLine.More(listed.size - HydraLocationLine.NAMED))
        add(HydraLocationLine.Hint(single = listed.size == 1))
    }
}
