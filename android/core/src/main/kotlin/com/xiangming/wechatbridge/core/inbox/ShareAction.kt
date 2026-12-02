package com.xiangming.wechatbridge.core.inbox

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Required
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.Duration
import java.time.Instant

/**
 * Which share entry produced a batch. Raw values are the Swift `ShareAction`
 * raw values, so a manifest written on any platform names the same entry.
 *
 * Only the data half is ported: Mac bundle identifiers, `Info.plist` lookup and
 * the localized titles live in `:app` (string resources keyed by [rawValue]).
 */
@Serializable(with = ShareActionSerializer::class)
enum class ShareAction(val rawValue: String) {
    CODEX("codex"),
    CLAUDE("claude"),
    DOUBAO("doubao"),
    QWEN("qwen"),
    WORK_BUDDY("workBuddy"),
    WE_SIGHT("weSight"),
    DEEP_SEEK_HARNESS("deepSeekHarness"),
    OBSIDIAN("obsidian"),
    FOLDER("folder"),
    COLLECT("collect"),
    CLIPBOARD("clipboard"),
    CUSTOM("custom"),
    ;

    /** Whether the app still has something to do once the files are durable. */
    val needsIntent: Boolean
        get() = when (this) {
            COLLECT, CLIPBOARD -> false
            else -> true
        }

    companion object {
        /** Exact raw value, or null. The retired `shelf` is handled by the serializer only. */
        fun fromRawValue(raw: String): ShareAction? = entries.firstOrNull { it.rawValue == raw }
    }
}

/** Decodes the retired `shelf` as a clipboard copy; anything unknown fails closed. */
internal object ShareActionSerializer : KSerializer<ShareAction> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.xiangming.wechatbridge.core.inbox.ShareAction", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: ShareAction) = encoder.encodeString(value.rawValue)

    override fun deserialize(decoder: Decoder): ShareAction {
        val raw = decoder.decodeString()
        if (raw == "shelf") return ShareAction.CLIPBOARD
        return ShareAction.fromRawValue(raw) ?: throw SerializationException("Unknown share action: $raw")
    }
}

/**
 * A one-shot request attached to a committed batch: `ready/<id>/intent.json`.
 *
 * Ported for JSON parity with Mac / iOS and so that a legacy manifest without
 * `action` can still recover its request. On Android the receiver and the app
 * are one process, so `:app` will normally act directly and need not write one.
 */
@Serializable
data class BatchIntent(
    val action: ShareAction,
    @Serializable(with = Iso8601InstantSerializer::class)
    val requestedAt: Instant,
    /** Which app 「发送到自定义」 was pointed at (an Android package name here). */
    val targetBundleIdentifier: String? = null,
    /** Stored beside the identifier so a failure can still name the app. */
    val targetDisplayName: String? = null,
    @Required
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
) {
    fun isFresh(now: Instant = Instant.now()): Boolean =
        Duration.between(requestedAt, now) < FRESHNESS_WINDOW

    fun encode(): ByteArray = inboxJson.encodeToString(serializer(), this).toByteArray(Charsets.UTF_8)

    companion object {
        const val FILE_NAME = "intent.json"
        const val CURRENT_SCHEMA_VERSION = 1

        /** An intent found later than this is recorded as expired and never run. */
        val FRESHNESS_WINDOW: Duration = Duration.ofSeconds(90)

        fun decode(bytes: ByteArray): BatchIntent =
            inboxJson.decodeFromString(serializer(), bytes.toString(Charsets.UTF_8))
    }
}

/** What [InboxReader.consumeIntent] found. */
sealed class ConsumedIntent {
    /** No request attached, already consumed, or from a schema this build cannot read. */
    data object None : ConsumedIntent()

    /** Requested recently: carry it out. */
    data class Ready(val intent: BatchIntent) : ConsumedIntent()

    /** Requested too long ago to act on. Record it, do not run it. */
    data class Expired(val intent: BatchIntent) : ConsumedIntent()

    val action: ShareAction?
        get() = when (this) {
            None -> null
            is Ready -> intent.action
            is Expired -> intent.action
        }
}
