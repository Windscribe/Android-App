/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.hydra

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * A `windscribe.hydra.profile`: private UDP entry points, each fronting one Windscribe datacenter.
 * The rules are hydra's own (`src/profile.rs`), so a file hydra writes is a file we accept.
 *
 * [all] is hydra's word that [fronts] covers every Windscribe datacenter. Only Preferences reads it;
 * a connect still needs a front with the location's datacenter id.
 */
data class HydraProfile(
    val hydraId: String,
    val createdAt: String,
    val fronts: List<HydraFront>,
    val all: Boolean = false,
) {
    /** The front for the datacenter with id [datacenterId] (the server list's `id`, `Datacenter.id`). */
    fun frontFor(datacenterId: Int): HydraFront? = fronts.firstOrNull { it.fronts(datacenterId) }

    companion object {
        const val KIND = "windscribe.hydra.profile"
        const val VERSION = 2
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

/**
 * One hydra entry and the datacenter behind it. [location] is the profile's own label. [datacenter] is the
 * datacenter's WireGuard hostname, which hydra resolves; the app matches on [datacenterId] and only logs it.
 */
data class HydraFront(
    val location: String,
    val datacenter: String,
    val datacenterId: Int,
    val exitPort: Int,
    val entryIp: String,
    val entryPort: Int,
    val protocol: String,
) {
    val entryEndpoint: String
        get() = "$entryIp:$entryPort"

    /** [entryEndpoint] for logs. The entry is often also the user's own egress address. */
    val redactedEntryEndpoint: String
        get() = "${entryIp.substringBeforeLast('.')}.***:$entryPort"

    /** [datacenterId] is this front's datacenter. A location with no datacenter has id 0, which none has. */
    fun fronts(datacenterId: Int): Boolean = datacenterId == this.datacenterId
}

/** The WireGuard peer endpoint: [front]'s entry when one fronts the node's datacenter, else the node's own. */
fun wireGuardPeerEndpoint(
    front: HydraFront?,
    nodeIp: String,
    port: String,
): String = front?.entryEndpoint ?: "$nodeIp:$port"

class HydraProfileException(
    message: String,
    /** [message] with what the entry reveals about the user taken out. */
    val logMessage: String = message,
) : Exception(message)

private object HydraProfileParser {
    private val PROFILE_FIELDS = setOf("version", "kind", "hydra_id", "created_at", "fronts", "all")
    private val FRONT_FIELDS =
        setOf("location", "datacenter", "datacenter_id", "exit_port", "entry_ip", "entry_port", "protocol")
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
            }
        }
        reader.endObject()
        return Parsed(
            version = version ?: fail("missing field version"),
            kind = kind ?: fail("missing field kind"),
            profile = HydraProfile(hydraId, createdAt, fronts ?: fail("missing field fronts"), all),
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
            datacenter = datacenter ?: fail("$front: missing field datacenter"),
            datacenterId = datacenterId ?: fail("$front: missing field datacenter_id"),
            exitPort = exitPort ?: fail("$front: missing field exit_port"),
            entryIp = entryIp ?: fail("$front: missing field entry_ip"),
            entryPort = entryPort ?: fail("$front: missing field entry_port"),
            protocol = protocol,
        )
    }

    private fun validate(parsed: Parsed) {
        if (parsed.kind != HydraProfile.KIND) fail("unsupported profile kind \"${parsed.kind}\"")
        if (parsed.version != HydraProfile.VERSION.toString()) fail("unsupported profile version ${parsed.version}")
        val fronts = parsed.profile.fronts
        if (fronts.isEmpty()) fail("profile has no fronts")
        val entries = mutableMapOf<String, String>()
        fronts.forEachIndexed { index, front ->
            val name = "front ${index + 1}"
            if (front.protocol != "wireguard") fail("$name: unsupported protocol \"${front.protocol}\"")
            if (!isHostname(front.datacenter)) fail("$name: datacenter \"${front.datacenter}\" is not a hostname")
            entries.put(front.entryEndpoint, front.datacenter)?.let { other ->
                fail(
                    "$name: entry ${front.entryEndpoint} already maps to $other",
                    "$name: entry ${front.redactedEntryEndpoint} already maps to $other",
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
