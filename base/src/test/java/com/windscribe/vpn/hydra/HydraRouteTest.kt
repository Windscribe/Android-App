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

    private val withStaticIp =
        HydraProfile.parse(
            """
            {"version":3,"kind":"windscribe.hydra.profile","fronts":[{
              "datacenter":"yyz-12-wg.example.com","datacenter_id":12,"exit_port":443,
              "entry_ip":"203.0.113.5","entry_port":51820}],"static_ips":[{
              "server":"198.51.100.7","exit_port":443,"entry_ip":"203.0.113.5","entry_port":8443}]}
            """.trimIndent(),
        )
    private val staticIp = withStaticIp.staticIps.single()
    private val server = "198.51.100.7"

    @Test
    fun `WireGuard to a mapped static IP goes through its entry`() {
        assertEquals(
            HydraRoute.Through(staticIp),
            HydraRoute.decideForStaticIp(withStaticIp, server, PROTO_WIRE_GUARD, protocolChosenByUser = true),
        )
        assertEquals("203.0.113.5:8443", HydraRoute.decideForStaticIp(withStaticIp, server, PROTO_WIRE_GUARD, false)?.entry?.entryEndpoint)
    }

    @Test
    fun `a protocol the app picked becomes WireGuard through the static IP's entry`() {
        assertEquals(
            HydraRoute.Through(staticIp),
            HydraRoute.decideForStaticIp(withStaticIp, server, PROTO_IKev2, protocolChosenByUser = false),
        )
    }

    @Test
    fun `a protocol other than WireGuard picked by the user at a mapped static IP is refused`() {
        assertEquals(
            HydraRoute.NeedsWireGuard(staticIp),
            HydraRoute.decideForStaticIp(withStaticIp, server, PROTO_IKev2, protocolChosenByUser = true),
        )
    }

    @Test
    fun `a static IP no entry names connects as without a profile`() {
        assertNull(HydraRoute.decideForStaticIp(withStaticIp, "198.51.100.8", PROTO_IKev2, protocolChosenByUser = true))
        assertNull(HydraRoute.decideForStaticIp(withStaticIp, null, PROTO_WIRE_GUARD, protocolChosenByUser = false))
        assertNull(HydraRoute.decideForStaticIp(profile, server, PROTO_WIRE_GUARD, protocolChosenByUser = false))
        assertNull(HydraRoute.decideForStaticIp(null, server, PROTO_WIRE_GUARD, protocolChosenByUser = false))
    }

    @Test
    fun `static IP entries leave datacenter fronts as they are`() {
        assertEquals(
            HydraRoute.decide(profile, toronto, PROTO_WIRE_GUARD, protocolChosenByUser = true),
            HydraRoute.decide(withStaticIp, toronto, PROTO_WIRE_GUARD, protocolChosenByUser = true),
        )
        assertNull(HydraRoute.decide(withStaticIp, 14, PROTO_WIRE_GUARD, protocolChosenByUser = true))
    }
}
