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
    val entryEndpoint: String,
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
            entryEndpoint = front.entryEndpoint,
            inServerList = name != null,
        )
    }
