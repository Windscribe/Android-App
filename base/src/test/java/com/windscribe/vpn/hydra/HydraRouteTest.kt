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
            {"version":2,"kind":"windscribe.hydra.profile","fronts":[{
              "datacenter":"yyz-12-wg.example.com","datacenter_id":12,"exit_port":443,
              "entry_ip":"203.0.113.5","entry_port":51820}]}
            """.trimIndent(),
        )
    private val front = profile.fronts.single()
    private val toronto = 12

    @Test
    fun `a datacenter no front names connects as without a profile`() {
        assertNull(HydraRoute.decide(profile, 14, PROTO_IKev2, protocolChosenByUser = true))
        assertNull(HydraRoute.decide(profile, 0, PROTO_WIRE_GUARD, protocolChosenByUser = false))
        assertNull(HydraRoute.decide(null, toronto, PROTO_WIRE_GUARD, protocolChosenByUser = false))
    }

    @Test
    fun `WireGuard to a fronted datacenter goes through the front`() {
        assertEquals(
            HydraRoute.Through(front),
            HydraRoute.decide(profile, toronto, PROTO_WIRE_GUARD, protocolChosenByUser = true),
        )
    }

    @Test
    fun `a protocol the app picked becomes WireGuard through the front`() {
        assertEquals(
            HydraRoute.Through(front),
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
