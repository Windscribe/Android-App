/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.backend.utils

import org.junit.Assert.assertEquals
import org.junit.Test

/** What the uploadable debug log may say about the address a peer answers on. */
class EndpointRedactionTest {
    @Test
    fun `a dotted quad keeps everything but its last octet`() {
        assertEquals("Endpoint = 165.245.230.***:443", "Endpoint = 165.245.230.33:443".withoutEndpointHost())
        assertEquals("Endpoint = 167.88.50.***:443", "Endpoint = 167.88.50.4:443".withoutEndpointHost())
    }

    @Test
    fun `a host that is not a dotted quad keeps nothing`() {
        assertEquals("Endpoint = ***:443", "Endpoint = [2001:db8::1]:443".withoutEndpointHost())
        assertEquals("Endpoint = ***:443", "Endpoint = yvr-124-wg.example.com:443".withoutEndpointHost())
    }

    @Test
    fun `an endpoint with no port is still redacted`() {
        assertEquals("Endpoint = 10.0.0.***", "Endpoint = 10.0.0.7".withoutEndpointHost())
    }
}
