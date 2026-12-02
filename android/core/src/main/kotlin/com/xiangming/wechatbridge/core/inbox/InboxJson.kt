package com.xiangming.wechatbridge.core.inbox

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The JSON dialect of the Mac / iOS inbox (`BatchManifest.encoder()`):
 * ISO-8601 dates, absent keys for nil optionals, unknown keys ignored the way
 * Swift `Codable` ignores them.
 */
@OptIn(ExperimentalSerializationApi::class)
internal val inboxJson: Json = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
    // Swift's synthesized `encode(to:)` omits nil optionals entirely.
    explicitNulls = false
    // `schemaVersion` and `action` have Kotlin defaults but must still be written.
    encodeDefaults = true
    ignoreUnknownKeys = true
    // `decodeIfPresent` reads an explicit `null` as "absent": `"action": null`
    // becomes the default rather than an unreadable manifest.
    coerceInputValues = true
}

/**
 * Foundation encodes `UUID` as its upper-case `uuidString` and accepts either
 * case on the way in.
 */
internal object UuidSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.xiangming.wechatbridge.core.inbox.UUID", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UUID) {
        encoder.encodeString(value.toString().uppercase())
    }

    override fun deserialize(decoder: Decoder): UUID {
        val raw = decoder.decodeString()
        // `UUID.fromString` is lenient about group lengths; Foundation is not.
        if (!UUID_PATTERN.matches(raw)) throw SerializationException("Invalid UUID: $raw")
        return UUID.fromString(raw)
    }

    private val UUID_PATTERN =
        Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
}

/**
 * `JSONEncoder.DateEncodingStrategy.iso8601`: whole seconds, `Z` suffix.
 * Sub-second precision is dropped on write, exactly as on the Mac, because
 * Foundation's `.iso8601` decoder rejects fractional seconds. Reading is a
 * little more lenient (any offset, optional fraction).
 */
internal object Iso8601InstantSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.xiangming.wechatbridge.core.inbox.Instant", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) {
        encoder.encodeString(DateTimeFormatter.ISO_INSTANT.format(value.truncatedTo(ChronoUnit.SECONDS)))
    }

    override fun deserialize(decoder: Decoder): Instant {
        val raw = decoder.decodeString()
        return try {
            OffsetDateTime.parse(raw, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant()
        } catch (e: DateTimeParseException) {
            throw SerializationException("Invalid ISO-8601 date: $raw", e)
        }
    }
}

/** The canonical on-disk name of a batch directory: Foundation's `uuidString`. */
internal fun UUID.directoryName(): String = toString().uppercase()
