/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.hydra

import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_IKev2
import com.windscribe.vpn.apppreference.PreferencesKeyConstants.PROTO_WIRE_GUARD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HydraRouteTest {
    private val profile =
        HydraProfile.parse(
            """
            {"version":1,"kind":"windscribe.hydra.profile","fronts":[{
              "exit_hostname":"ca-057.example","exit_ip":"198.51.100.57","exit_port":443,
              "entry_ip":"203.0.113.5","entry_port":51820}]}
            """.trimIndent(),
        )
    private val front = profile.fronts.single()
    private val toronto = listOf("ca-056.example", "CA-057.example")

    @Test
    fun `a location no front names connects as without a profile`() {
        assertNull(HydraRoute.decide(profile, listOf("us-001.example"), PROTO_IKev2, protocolChosenByUser = true))
        assertNull(HydraRoute.decide(null, toronto, PROTO_WIRE_GUARD, protocolChosenByUser = false))
    }

    @Test
    fun `WireGuard to a fronted location goes through the front to its node`() {
        assertEquals(
            HydraRoute.Through(1, "CA-057.example", front),
            HydraRoute.decide(profile, toronto, PROTO_WIRE_GUARD, protocolChosenByUser = true),
        )
    }

    @Test
    fun `a protocol the app picked becomes WireGuard through the front`() {
        assertEquals(
            HydraRoute.Through(1, "CA-057.example", front),
            HydraRoute.decide(profile, toronto, PROTO_IKev2, protocolChosenByUser = false),
        )
    }

    @Test
    fun `a protocol other than WireGuard picked by the user is refused`() {
        assertEquals(
            HydraRoute.NeedsWireGuard(front),
            HydraRoute.decide(profile, toronto, PROTO_IKev2, protocolChosenByUser = true),
        )
    }
}
