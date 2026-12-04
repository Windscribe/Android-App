/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.hydra

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.windscribe.vpn.serverlist.entity.StaticRegion
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * A `windscribe.hydra.profile`: private UDP entry points, each fronting one Windscribe datacenter
 * ([fronts]) or one of the user's static IPs ([staticIps]). The rules are hydra's own
 * (`src/profile.rs`), so a file hydra writes is a file we accept.
 *
 * [all] is hydra's word that [fronts] covers every Windscribe datacenter. Only Preferences reads it;
 * a connect still needs a front with the location's datacenter id. Static IPs don't count toward it.
 */
data class HydraProfile(
    val hydraId: String,
    val createdAt: String,
    val fronts: List<HydraFront>,
    val all: Boolean = false,
    val staticIps: List<HydraStaticIp> = emptyList(),
) {
    /** The front for the datacenter with id [datacenterId] (the server list's `id`, `Datacenter.id`). */
    fun frontFor(datacenterId: Int): HydraFront? = fronts.firstOrNull { it.fronts(datacenterId) }

    /** The entry for the static IP whose WireGuard server is [server] ([StaticRegion.wireGuardServer]). */
    fun staticIpFor(server: String?): HydraStaticIp? = staticIps.firstOrNull { it.server == server }

    companion object {
        const val KIND = "windscribe.hydra.profile"
        const val VERSION = 2

        /** [VERSION] with [staticIps], which only it may have. */
        const val VERSION_STATIC_IPS = 3
        const val MAX_BYTES = 64 * 1024

        /** @throws HydraProfileException naming what is wrong. */
        fun parse(raw: String): HydraProfile = HydraProfileParser.parse(raw)

        /**
         * A profile saved at import, read without judging it again, so a later, stricter app keeps it.
         *
         * @throws HydraProfileException when it cannot be read at all.
         */
        fun stored(raw: String): HydraProfile = HydraProfileParser.read(raw)

        /**
         * A profile file's text, read no further than [MAX_BYTES].
         *
         * @throws HydraProfileException when the file is larger or not UTF-8.
         */
        fun readText(input: InputStream): String {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                bytes.write(buffer, 0, read)
                if (bytes.size() > MAX_BYTES) throw HydraProfileException(TOO_LARGE)
            }
            return try {
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes.toByteArray()))
                    .toString()
            } catch (_: CharacterCodingException) {
                throw HydraProfileException("profile is not valid UTF-8")
            }
        }

        internal const val TOO_LARGE = "profile is larger than 64 KiB"
        internal const val VERSION_1 = "this profile is from an older hydra and names one server; ask for a new one"
    }
}

/** A hydra entry the app dials instead of a Windscribe server: a [HydraFront] or a [HydraStaticIp]. */
sealed interface HydraEntry {
    val entryIp: String
    val entryPort: Int

    /** What the entry forwards to, for logs: a datacenter's hostname, else its id, or a static IP's server. */
    val target: String

    val entryEndpoint: String
        get() = "$entryIp:$entryPort"

    /** [entryEndpoint] for logs. The entry is often also the user's own egress address. */
    val redactedEntryEndpoint: String
        get() = "${entryIp.substringBeforeLast('.')}.***:$entryPort"
}

/**
 * One hydra entry and the datacenter behind it. [location] is the profile's own label. [datacenter] is the
 * datacenter's WireGuard hostname, which hydra resolves; the app matches on [datacenterId] and only logs it.
 * [datacenter] and [exitPort] are optional: nothing in the app needs them.
 */
data class HydraFront(
    val location: String,
    val datacenter: String?,
    val datacenterId: Int,
    val exitPort: Int?,
    override val entryIp: String,
    override val entryPort: Int,
    val protocol: String,
) : HydraEntry {
    override val target: String
        get() = datacenter ?: "datacenter $datacenterId"

    /** [datacenterId] is this front's datacenter. A location with no datacenter has id 0, which none has. */
    fun fronts(datacenterId: Int): Boolean = datacenterId == this.datacenterId
}

/** One hydra entry and the user's static IP behind it, matched on [server]: the static IP's WireGuard server. */
data class HydraStaticIp(
    val server: String,
    val exitPort: Int,
    override val entryIp: String,
    override val entryPort: Int,
) : HydraEntry {
    override val target: String
        get() = server
}

/**
 * The address the app dials for this static IP over WireGuard, which a [HydraStaticIp.server] names. It is
 * also the static IP's `wg_ip`, the address in the `Endpoint` of a WireGuard config made for it.
 */
val StaticRegion.wireGuardServer: String?
    get() = getStaticIpNode()?.ip3

/** This static IP as the static IP list names it: its city and address. */
val StaticRegion.displayName: String
    get() = listOfNotNull(cityName, staticIp).filter(String::isNotBlank).joinToString(" ")

/** The WireGuard peer endpoint: [entry]'s when hydra fronts the node, else the node's own. */
fun wireGuardPeerEndpoint(
    entry: HydraEntry?,
    nodeIp: String,
    port: String,
): String = entry?.entryEndpoint ?: "$nodeIp:$port"

class HydraProfileException(
    message: String,
    /** [message] with what the entry reveals about the user taken out. */
    val logMessage: String = message,
) : Exception(message)

private object HydraProfileParser {
    private val PROFILE_FIELDS = setOf("version", "kind", "hydra_id", "created_at", "fronts", "all", "static_ips")
    private val FRONT_FIELDS =
        setOf("location", "datacenter", "datacenter_id", "exit_port", "entry_ip", "entry_port", "protocol")
    private val STATIC_IP_FIELDS = setOf("server", "exit_port", "entry_ip", "entry_port")
    private val DIGITS = Regex("[0-9]+")
    private val POSITION = Regex("""line \d+ column \d+""")

    fun parse(raw: String): HydraProfile {
        if (raw.toByteArray(Charsets.UTF_8).size > HydraProfile.MAX_BYTES) fail(HydraProfile.TOO_LARGE)
        if (isVersion1(raw)) fail(HydraProfile.VERSION_1)
        val reader = JsonReader(StringReader(raw)).apply { strictness = Strictness.STRICT }
        val profile =
            try {
                readProfile(reader).also {
                    if (reader.peek() != JsonToken.END_DOCUMENT) fail("unexpected content after the profile")
                }
            } catch (_: IOException) {
                val position = POSITION.find(reader.toString())?.value
                fail(if (position != null) "not valid JSON at $position" else "not valid JSON")
            }
        validate(profile)
        return profile.profile
    }

    fun read(raw: String): HydraProfile {
        val reader = JsonReader(StringReader(raw)).apply { strictness = Strictness.STRICT }
        return try {
            readProfile(reader).profile
        } catch (_: IOException) {
            fail("not valid JSON")
        }
    }

    /** hydra's own order: a version 1 profile gets this message before its fields are judged. */
    private fun isVersion1(raw: String): Boolean =
        try {
            val reader = JsonReader(StringReader(raw)).apply { strictness = Strictness.STRICT }
            var version1 = false
            if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                reader.beginObject()
                while (reader.hasNext()) {
                    if (reader.nextName() == "version" && reader.peek() == JsonToken.NUMBER) {
                        version1 = reader.nextString() == "1"
                    } else {
                        reader.skipValue()
                    }
                }
                reader.endObject()
            }
            version1 && reader.peek() == JsonToken.END_DOCUMENT
        } catch (_: IOException) {
            false
        }

    private class Parsed(
        val version: String,
        val kind: String,
        val profile: HydraProfile,
        /** The profile has `static_ips`, even an empty list. */
        val hasStaticIps: Boolean,
    )

    private fun readProfile(reader: JsonReader): Parsed {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) fail("profile must be a JSON object")
        val seen = mutableSetOf<String>()
        var version: String? = null
        var kind: String? = null
        var hydraId = ""
        var createdAt = ""
        var fronts: List<HydraFront>? = null
        var all = false
        var staticIps: List<HydraStaticIp>? = null
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            if (name !in PROFILE_FIELDS) fail("unknown field $name")
            if (!seen.add(name)) fail("duplicate field $name")
            when (name) {
                "version" -> version = readInteger(reader, name)
                "kind" -> kind = readString(reader, name)
                "hydra_id" -> hydraId = readString(reader, name)
                "created_at" -> createdAt = readString(reader, name)
                "fronts" -> fronts = readFronts(reader)
                "all" -> all = readBoolean(reader, name)
                "static_ips" -> staticIps = readStaticIps(reader)
            }
        }
        reader.endObject()
        return Parsed(
            version = version ?: fail("missing field version"),
            kind = kind ?: fail("missing field kind"),
            profile =
                HydraProfile(hydraId, createdAt, fronts ?: fail("missing field fronts"), all, staticIps.orEmpty()),
            hasStaticIps = staticIps != null,
        )
    }

    private fun readFronts(reader: JsonReader): List<HydraFront> {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) fail("fronts must be a list")
        val fronts = mutableListOf<HydraFront>()
        reader.beginArray()
        while (reader.hasNext()) {
            fronts += readFront(reader, "front ${fronts.size + 1}")
        }
        reader.endArray()
        return fronts
    }

    private fun readFront(
        reader: JsonReader,
        front: String,
    ): HydraFront {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) fail("$front must be an object")
        val seen = mutableSetOf<String>()
        var location = ""
        var datacenter: String? = null
        var datacenterId: Int? = null
        var exitPort: Int? = null
        var entryIp: String? = null
        var entryPort: Int? = null
        var protocol = "wireguard"
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            if (name !in FRONT_FIELDS) fail("$front: unknown field $name")
            if (!seen.add(name)) fail("$front: duplicate field $name")
            val field = "$front: $name"
            when (name) {
                "location" -> location = readString(reader, field)
                "datacenter" -> datacenter = readString(reader, field)
                "datacenter_id" -> datacenterId = readId(reader, field)
                "exit_port" -> exitPort = readPort(reader, field)
                "entry_ip" -> entryIp = readIpv4(reader, field)
                "entry_port" -> entryPort = readPort(reader, field)
                "protocol" -> protocol = readString(reader, field)
            }
        }
        reader.endObject()
        return HydraFront(
            location = location,
            datacenter = datacenter,
            datacenterId = datacenterId ?: fail("$front: missing field datacenter_id"),
            exitPort = exitPort,
            entryIp = entryIp ?: fail("$front: missing field entry_ip"),
            entryPort = entryPort ?: fail("$front: missing field entry_port"),
            protocol = protocol,
        )
    }

    private fun readStaticIps(reader: JsonReader): List<HydraStaticIp> {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) fail("static_ips must be a list")
        val staticIps = mutableListOf<HydraStaticIp>()
        reader.beginArray()
        while (reader.hasNext()) {
            staticIps += readStaticIp(reader, "static IP ${staticIps.size + 1}")
        }
        reader.endArray()
        return staticIps
    }

    private fun readStaticIp(
        reader: JsonReader,
        staticIp: String,
    ): HydraStaticIp {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) fail("$staticIp must be an object")
        val seen = mutableSetOf<String>()
        var server: String? = null
        var exitPort: Int? = null
        var entryIp: String? = null
        var entryPort: Int? = null
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            if (name !in STATIC_IP_FIELDS) fail("$staticIp: unknown field $name")
            if (!seen.add(name)) fail("$staticIp: duplicate field $name")
            val field = "$staticIp: $name"
            when (name) {
                "server" -> server = readIpv4(reader, field)
                "exit_port" -> exitPort = readPort(reader, field)
                "entry_ip" -> entryIp = readIpv4(reader, field)
                "entry_port" -> entryPort = readPort(reader, field)
            }
        }
        reader.endObject()
        return HydraStaticIp(
            server = server ?: fail("$staticIp: missing field server"),
            exitPort = exitPort ?: fail("$staticIp: missing field exit_port"),
            entryIp = entryIp ?: fail("$staticIp: missing field entry_ip"),
            entryPort = entryPort ?: fail("$staticIp: missing field entry_port"),
        )
    }

    private fun validate(parsed: Parsed) {
        if (parsed.kind != HydraProfile.KIND) fail("unsupported profile kind \"${parsed.kind}\"")
        val version2 = parsed.version == HydraProfile.VERSION.toString()
        if (!version2 && parsed.version != HydraProfile.VERSION_STATIC_IPS.toString()) {
            fail("unsupported profile version ${parsed.version}")
        }
        if (version2 && parsed.hasStaticIps) fail("static_ips needs profile version ${HydraProfile.VERSION_STATIC_IPS}")
        val fronts = parsed.profile.fronts
        val staticIps = parsed.profile.staticIps
        if (fronts.isEmpty() && staticIps.isEmpty()) {
            fail(if (version2) "profile has no fronts" else "profile has no fronts and no static IPs")
        }
        val entries = mutableMapOf<String, String>()
        fronts.forEachIndexed { index, front ->
            val name = "front ${index + 1}"
            if (front.protocol != "wireguard") fail("$name: unsupported protocol \"${front.protocol}\"")
            front.datacenter?.let { if (!isHostname(it)) fail("$name: datacenter \"$it\" is not a hostname") }
            entries.put(front.entryEndpoint, front.target)?.let { other ->
                fail(
                    "$name: entry ${front.entryEndpoint} already maps to $other",
                    "$name: entry ${front.redactedEntryEndpoint} already maps to $other",
                )
            }
        }
        val servers = mutableMapOf<String, HydraStaticIp>()
        staticIps.forEachIndexed { index, staticIp ->
            val name = "static IP ${index + 1}"
            if (staticIp.server == "0.0.0.0") fail("$name: server can't be 0.0.0.0")
            entries.put(staticIp.entryEndpoint, staticIp.server)?.let { other ->
                fail(
                    "$name: entry ${staticIp.entryEndpoint} already maps to $other",
                    "$name: entry ${staticIp.redactedEntryEndpoint} already maps to $other",
                )
            }
            servers.put(staticIp.server, staticIp)?.let { other ->
                fail(
                    "$name: ${staticIp.server} already has entry ${other.entryEndpoint}",
                    "$name: ${staticIp.server} already has entry ${other.redactedEntryEndpoint}",
                )
            }
        }
    }

    private fun readString(
        reader: JsonReader,
        field: String,
    ): String {
        if (reader.peek() != JsonToken.STRING) fail("$field must be a string")
        return reader.nextString()
    }

    private fun readBoolean(
        reader: JsonReader,
        field: String,
    ): Boolean {
        if (reader.peek() != JsonToken.BOOLEAN) fail("$field must be true or false")
        return reader.nextBoolean()
    }

    /** The literal, so a version beyond any integer type is still reported as unsupported. */
    private fun readInteger(
        reader: JsonReader,
        field: String,
    ): String {
        if (reader.peek() != JsonToken.NUMBER) fail("$field must be a number")
        val literal = reader.nextString()
        if (!DIGITS.matches(literal)) fail("$field must be a whole number")
        return literal
    }

    private fun readPort(
        reader: JsonReader,
        field: String,
    ): Int {
        if (reader.peek() != JsonToken.NUMBER) fail("$field must be a number")
        val literal = reader.nextString()
        val port = literal.takeIf { DIGITS.matches(it) }?.toIntOrNull()
        if (port == null || port !in 1..65535) fail("$field must be 1-65535")
        return port
    }

    private fun readId(
        reader: JsonReader,
        field: String,
    ): Int {
        if (reader.peek() != JsonToken.NUMBER) fail("$field must be a number")
        val literal = reader.nextString()
        val id = literal.takeIf { DIGITS.matches(it) }?.toIntOrNull()
        if (id == null || id < 1) fail("$field must be a positive whole number")
        return id
    }

    private fun readIpv4(
        reader: JsonReader,
        field: String,
    ): String {
        val value = readString(reader, field)
        if (!isDottedIpv4(value)) fail("$field must be a dotted IPv4 address")
        return value
    }

    /** As hydra's `is_hostname`: dot-separated labels of ASCII letters, digits and inner hyphens. */
    private fun isHostname(name: String): Boolean =
        name.length <= 253 &&
            '.' in name &&
            name.split('.').all { label ->
                label.length in 1..63 &&
                    !label.startsWith('-') &&
                    !label.endsWith('-') &&
                    label.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }
            }

    /** As Rust's `Ipv4Addr` parses it: four decimal octets, no leading zeros. */
    private fun isDottedIpv4(value: String): Boolean {
        val octets = value.split('.')
        return octets.size == 4 &&
            octets.all { octet ->
                octet.length in 1..3 &&
                    octet.all { it in '0'..'9' } &&
                    (octet.length == 1 || octet[0] != '0') &&
                    octet.toInt() <= 255
            }
    }

    private fun fail(
        message: String,
        logMessage: String = message,
    ): Nothing = throw HydraProfileException(message, logMessage)
}
