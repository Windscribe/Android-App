/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.hydra

import com.windscribe.vpn.serverlist.entity.Datacenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class HydraProfileTest {
    private fun front(
        datacenter: String = "yyz-12-wg.example.com",
        datacenterId: String = "12",
        entryIp: String = "203.0.113.5",
        entryPort: String = "443",
        location: String = "Toronto · The 6",
        extra: String = "",
    ): String =
        """
        {
          "location": "$location",
          "datacenter": "$datacenter",
          "datacenter_id": $datacenterId,
          "exit_port": 443,
          "entry_ip": "$entryIp",
          "entry_port": $entryPort,
          "protocol": "wireguard"$extra
        }
        """.trimIndent()

    private fun profile(
        fronts: String = front(),
        version: String = "2",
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
            listOf(HydraFront("Toronto · The 6", "yyz-12-wg.example.com", 12, 443, "203.0.113.5", 443, "wireguard")),
            parsed.fronts,
        )
    }

    @Test
    fun `optional fields default as hydra defaults them`() {
        val raw =
            """
            {"version":2,"kind":"windscribe.hydra.profile","fronts":[{
              "datacenter":"yyz-12-wg.example.com","datacenter_id":12,"exit_port":443,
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
    fun `all is read as written, and false when absent`() {
        assertTrue(HydraProfile.parse(profile(extra = ",\n\"all\": true")).all)
        assertFalse(HydraProfile.parse(profile(extra = ",\n\"all\": false")).all)
        assertFalse(HydraProfile.parse(profile()).all)
    }

    @Test
    fun `all that is not true or false is rejected`() {
        for (value in listOf("\"true\"", "1", "null", "[]")) {
            assertEquals(value, "all must be true or false", rejection(profile(extra = ",\n\"all\": $value")))
        }
        assertEquals("duplicate field all", rejection(profile(extra = ",\n\"all\": true,\n\"all\": true")))
    }

    @Test
    fun `accepting all accepts no other new field`() {
        assertEquals("unknown field All", rejection(profile(extra = ",\n\"All\": true")))
        assertEquals("unknown field every", rejection(profile(extra = ",\n\"all\": true,\n\"every\": true")))
        assertEquals("front 1: unknown field all", rejection(profile(fronts = front(extra = ",\n\"all\": true"))))
    }

    @Test
    fun `a pasted PrivateKey makes the profile invalid`() {
        assertEquals(
            "front 1: unknown field PrivateKey",
            rejection(profile(fronts = front(extra = ",\n\"PrivateKey\": \"x\""))),
        )
    }

    @Test
    fun `a field naming one server, as version 1 did, makes the profile invalid`() {
        assertEquals(
            "front 1: unknown field exit_ip",
            rejection(profile(fronts = front(extra = ",\n\"exit_ip\": \"198.51.100.10\""))),
        )
        assertEquals(
            "front 1: unknown field exit_hostname",
            rejection(profile(fronts = front(extra = ",\n\"exit_hostname\": \"ca-056.example.com\""))),
        )
    }

    @Test
    fun `a version 1 profile is refused with its own message`() {
        val raw =
            """
            {"version":1,"kind":"windscribe.hydra.profile","hydra_id":"my-server","fronts":[{
              "location":"Toronto","exit_hostname":"ca-056.example","exit_ip":"198.51.100.10","exit_port":443,
              "entry_ip":"203.0.113.5","entry_port":443,"protocol":"wireguard"}]}
            """.trimIndent()

        assertEquals("this profile is from an older hydra and names one server; ask for a new one", rejection(raw))
        assertEquals(HydraProfile.VERSION_1, rejection(profile(fronts = front(), version = "1")))
    }

    @Test
    fun `an IPv6 entry is rejected`() {
        assertEquals(
            "front 1: entry_ip must be a dotted IPv4 address",
            rejection(profile(fronts = front(entryIp = "2001:db8::1"))),
        )
    }

    @Test
    fun `the datacenter must be a hostname`() {
        for (datacenter in listOf("", "localhost", "a..example", "-a.example", "a-.example", "a b.example", "a_b.example")) {
            assertEquals(
                "datacenter $datacenter",
                "front 1: datacenter \"$datacenter\" is not a hostname",
                rejection(profile(fronts = front(datacenter = datacenter))),
            )
        }
        val longLabel = "a".repeat(64) + ".example"
        assertEquals(
            "front 1: datacenter \"$longLabel\" is not a hostname",
            rejection(profile(fronts = front(datacenter = longLabel))),
        )
        val labels = List(4) { "a".repeat(62) }.joinToString(".")
        assertEquals(
            "front 1: datacenter \"$labels.ab\" is not a hostname",
            rejection(profile(fronts = front(datacenter = "$labels.ab"))),
        )
        for (datacenter in listOf("$labels.a", "locl-1-wg.dev.test", "YYZ-12-WG.example.com")) {
            assertEquals(
                datacenter,
                HydraProfile
                    .parse(profile(fronts = front(datacenter = datacenter)))
                    .fronts
                    .single()
                    .datacenter,
            )
        }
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
        assertEquals("unsupported profile version 3", rejection(profile(version = "3")))
    }

    @Test
    fun `a profile without fronts is rejected`() {
        assertEquals("profile has no fronts", rejection(profile(fronts = "")))
    }

    @Test
    fun `two fronts on the same entry are rejected`() {
        val fronts = front(datacenter = "yyz-12-wg.example.com") + "," + front(datacenter = "yyz-13-wg.example.com")

        val refused =
            assertThrows(HydraProfileException::class.java) { HydraProfile.parse(profile(fronts = fronts)) }

        assertEquals("front 2: entry 203.0.113.5:443 already maps to yyz-12-wg.example.com", refused.message)
        assertEquals("front 2: entry 203.0.113.***:443 already maps to yyz-12-wg.example.com", refused.logMessage)
    }

    @Test
    fun `a protocol other than wireguard is rejected`() {
        val raw = profile().replace("\"protocol\": \"wireguard\"", "\"protocol\": \"openvpn\"")

        assertEquals("front 1: unsupported protocol \"openvpn\"", rejection(raw))
    }

    @Test
    fun `a missing required field is named`() {
        assertEquals("front 1: missing field exit_port", rejection(profile().replace("\"exit_port\": 443,", "")))
        assertEquals(
            "front 1: missing field datacenter",
            rejection(profile().replace("\"datacenter\": \"yyz-12-wg.example.com\",", "")),
        )
        assertEquals("front 1: missing field datacenter_id", rejection(profile().replace("\"datacenter_id\": 12,", "")))
    }

    @Test
    fun `a datacenter id is a positive whole number`() {
        assertEquals(
            2147483647,
            HydraProfile
                .parse(profile(fronts = front(datacenterId = "2147483647")))
                .fronts
                .single()
                .datacenterId,
        )
        for (id in listOf("0", "-1", "12.5", "1e2", "2147483648")) {
            assertEquals(
                id,
                "front 1: datacenter_id must be a positive whole number",
                rejection(profile(fronts = front(datacenterId = id))),
            )
        }
        assertEquals("front 1: datacenter_id must be a number", rejection(profile(fronts = front(datacenterId = "\"12\""))))
    }

    @Test
    fun `a repeated field is rejected`() {
        assertEquals("duplicate field version", rejection(profile(extra = ",\n\"version\": 2")))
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
    fun `a front matches its datacenter's id`() {
        val parsed = HydraProfile.parse(profile(fronts = front(datacenterId = "12")))

        assertEquals("203.0.113.5:443", parsed.frontFor(12)?.entryEndpoint)
    }

    @Test
    fun `no front matches another datacenter's id, even under this one's hostname, or a location with none`() {
        val parsed = HydraProfile.parse(profile(fronts = front(datacenter = "yyz-12-wg.example.com", datacenterId = "3")))

        assertNull(parsed.frontFor(12))
        assertNull(parsed.frontFor(0))
    }

    @Test
    fun `a front is listed by the server list's name for its datacenter`() {
        val fronts =
            front(datacenter = "yyz-12-wg.example.com", datacenterId = "12", location = "Anywhere") + "," +
                front(datacenter = "atl-1-wg.example.com", datacenterId = "1", entryPort = "1443", location = "Atlantis") + "," +
                front(datacenter = "zzz-9-wg.example.com", datacenterId = "9", entryPort = "2443", location = "")
        val toronto =
            Datacenter().apply {
                id = 12
                nodeName = "Toronto"
                nickName = "The 6"
            }
        val montreal =
            Datacenter().apply {
                id = 14
                nodeName = "Montreal"
                nickName = "Bagel Poutine"
            }

        assertEquals(
            listOf(
                HydraFrontListing("Toronto The 6", inServerList = true),
                HydraFrontListing("Atlantis", inServerList = false),
                HydraFrontListing("zzz-9-wg.example.com", inServerList = false),
            ),
            HydraProfile.parse(profile(fronts = fronts)).listing(listOf(montreal, toronto)),
        )
    }

    @Test
    fun `the peer endpoint is the front's entry, or the node's own without one`() {
        val front = HydraProfile.parse(profile(fronts = front(entryPort = "51820"))).fronts.single()

        assertEquals("203.0.113.5:51820", wireGuardPeerEndpoint(front, "198.51.100.10", "443"))
        assertEquals("198.51.100.10:443", wireGuardPeerEndpoint(null, "198.51.100.10", "443"))
    }
}
