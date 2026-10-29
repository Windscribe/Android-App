/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.hydra

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class HydraProfileTest {
    private fun front(
        exitHostname: String = "ca-056.example",
        entryIp: String = "203.0.113.5",
        entryPort: String = "443",
        extra: String = "",
    ): String =
        """
        {
          "location": "Toronto",
          "exit_hostname": "$exitHostname",
          "exit_ip": "198.51.100.10",
          "exit_port": 443,
          "entry_ip": "$entryIp",
          "entry_port": $entryPort,
          "protocol": "wireguard"$extra
        }
        """.trimIndent()

    private fun profile(
        fronts: String = front(),
        version: String = "1",
        kind: String = "\"windscribe.hydra.profile\"",
        extra: String = "",
    ): String =
        """
        {
          "version": $version,
          "kind": $kind,
          "hydra_id": "my-server",
          "created_at": "2026-10-28T19:00:00Z",
          "fronts": [$fronts]$extra
        }
        """.trimIndent()

    private fun rejection(raw: String): String = assertThrows(HydraProfileException::class.java) { HydraProfile.parse(raw) }.message!!

    @Test
    fun `a profile hydra writes parses`() {
        val parsed = HydraProfile.parse(profile())

        assertEquals("my-server", parsed.hydraId)
        assertEquals("2026-10-28T19:00:00Z", parsed.createdAt)
        assertEquals(
            listOf(HydraFront("Toronto", "ca-056.example", "198.51.100.10", 443, "203.0.113.5", 443, "wireguard")),
            parsed.fronts,
        )
    }

    @Test
    fun `optional fields default as hydra defaults them`() {
        val raw =
            """
            {"version":1,"kind":"windscribe.hydra.profile","fronts":[{
              "exit_hostname":"ca-056.example","exit_ip":"198.51.100.10","exit_port":443,
              "entry_ip":"203.0.113.5","entry_port":443}]}
            """.trimIndent()

        val parsed = HydraProfile.parse(raw)

        assertEquals("", parsed.hydraId)
        assertEquals("", parsed.fronts.single().location)
        assertEquals("wireguard", parsed.fronts.single().protocol)
    }

    @Test
    fun `an unknown top-level field is rejected`() {
        assertEquals("unknown field operator", rejection(profile(extra = ",\n\"operator\": \"x\"")))
    }

    @Test
    fun `a pasted PrivateKey makes the profile invalid`() {
        assertEquals(
            "front 1: unknown field PrivateKey",
            rejection(profile(fronts = front(extra = ",\n\"PrivateKey\": \"x\""))),
        )
    }

    @Test
    fun `an IPv6 address is rejected`() {
        val raw = profile().replace("\"198.51.100.10\"", "\"2001:db8::1\"")

        assertEquals("front 1: exit_ip must be a dotted IPv4 address", rejection(raw))
    }

    @Test
    fun `a hostname or an empty entry_ip is rejected`() {
        assertEquals(
            "front 1: entry_ip must be a dotted IPv4 address",
            rejection(profile(fronts = front(entryIp = "hydra.example"))),
        )
        assertEquals(
            "front 1: entry_ip must be a dotted IPv4 address",
            rejection(profile(fronts = front(entryIp = ""))),
        )
    }

    @Test
    fun `an octet with a leading zero is rejected, as Rust's parser rejects it`() {
        assertEquals(
            "front 1: entry_ip must be a dotted IPv4 address",
            rejection(profile(fronts = front(entryIp = "203.0.113.05"))),
        )
    }

    @Test
    fun `ports outside 1-65535 or not whole numbers are rejected`() {
        for (port in listOf("0", "65536", "443.5", "-1", "1e3")) {
            assertEquals(
                "port $port",
                "front 1: entry_port must be 1-65535",
                rejection(profile(fronts = front(entryPort = port))),
            )
        }
        assertEquals(
            "front 1: entry_port must be a number",
            rejection(profile(fronts = front(entryPort = "\"443\""))),
        )
    }

    @Test
    fun `the wrong kind or version is rejected`() {
        assertEquals(
            "unsupported profile kind \"windscribe.other\"",
            rejection(profile(kind = "\"windscribe.other\"")),
        )
        assertEquals("unsupported profile version 2", rejection(profile(version = "2")))
    }

    @Test
    fun `a profile without fronts is rejected`() {
        assertEquals("profile has no fronts", rejection(profile(fronts = "")))
    }

    @Test
    fun `two fronts on the same entry are rejected`() {
        val fronts = front(exitHostname = "ca-056.example") + "," + front(exitHostname = "ca-057.example")

        assertEquals(
            "front 2: entry 203.0.113.5:443 already maps to ca-056.example",
            rejection(profile(fronts = fronts)),
        )
    }

    @Test
    fun `a protocol other than wireguard is rejected`() {
        val raw = profile().replace("\"protocol\": \"wireguard\"", "\"protocol\": \"openvpn\"")

        assertEquals("front 1: unsupported protocol \"openvpn\"", rejection(raw))
    }

    @Test
    fun `a blank exit_hostname is rejected`() {
        assertEquals("front 1: exit_hostname is required", rejection(profile(fronts = front(exitHostname = "  "))))
    }

    @Test
    fun `a missing required field is named`() {
        val raw = profile().replace("\"exit_port\": 443,", "")

        assertEquals("front 1: missing field exit_port", rejection(raw))
    }

    @Test
    fun `a repeated field is rejected`() {
        assertEquals("duplicate field version", rejection(profile(extra = ",\n\"version\": 1")))
    }

    @Test
    fun `text that is not one JSON object is rejected`() {
        assertEquals("profile must be a JSON object", rejection("[]"))
        assertTrue(rejection("{,}").startsWith("not valid JSON"))
        assertThrows(HydraProfileException::class.java) { HydraProfile.parse(profile() + " {}") }
    }

    @Test
    fun `a profile over 64 KiB is rejected`() {
        val padded = profile().replace("\"my-server\"", "\"" + "x".repeat(HydraProfile.MAX_BYTES) + "\"")

        assertEquals("profile is larger than 64 KiB", rejection(padded))
        assertEquals(
            "profile is larger than 64 KiB",
            assertThrows(HydraProfileException::class.java) {
                HydraProfile.readText(ByteArrayInputStream(padded.toByteArray()))
            }.message,
        )
    }

    @Test
    fun `a file is read as UTF-8 and nothing else`() {
        assertEquals(profile(), HydraProfile.readText(ByteArrayInputStream(profile().toByteArray())))
        assertEquals(
            "profile is not valid UTF-8",
            assertThrows(HydraProfileException::class.java) {
                HydraProfile.readText(ByteArrayInputStream(byteArrayOf(0x7b, 0xff.toByte(), 0x7d)))
            }.message,
        )
    }

    @Test
    fun `a front matches its node case-insensitively and trimmed`() {
        val parsed = HydraProfile.parse(profile(fronts = front(exitHostname = " CA-056.Example ")))

        assertEquals("203.0.113.5:443", parsed.frontFor("ca-056.example")?.entryEndpoint)
        assertEquals("203.0.113.5:443", parsed.frontFor("  CA-056.EXAMPLE\n")?.entryEndpoint)
    }

    @Test
    fun `no front matches another node, a prefix of the hostname, or nothing`() {
        val parsed = HydraProfile.parse(profile())

        assertNull(parsed.frontFor("ca-057.example"))
        assertNull(parsed.frontFor("ca-056"))
        assertNull(parsed.frontFor(""))
        assertNull(parsed.frontFor(null))
    }

    @Test
    fun `the preferred node is the first one a front names`() {
        val fronts =
            front(exitHostname = "ca-057.example", entryPort = "1443") + "," + front(exitHostname = "ca-056.example")
        val parsed = HydraProfile.parse(profile(fronts = fronts))

        assertEquals(1, parsed.preferredNodeIndex(listOf("ca-055.example", "ca-056.example", "ca-057.example")))
        assertEquals(-1, parsed.preferredNodeIndex(listOf("ca-055.example", null)))
    }

    @Test
    fun `the peer endpoint is the front's entry, or the node's own without one`() {
        val front = HydraProfile.parse(profile(fronts = front(entryPort = "51820"))).fronts.single()

        assertEquals("203.0.113.5:51820", wireGuardPeerEndpoint(front, "198.51.100.10", "443"))
        assertEquals("198.51.100.10:443", wireGuardPeerEndpoint(null, "198.51.100.10", "443"))
    }
}
