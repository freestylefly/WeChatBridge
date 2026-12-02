package com.xiangming.wechatbridge.core.inbox

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.Instant

/** What became of a batch, as far as the user is concerned. */
@Serializable
data class BatchOutcome(
    val kind: Kind,
    /** Failure text, so the history can say why something did not arrive. */
    val detail: String? = null,
    @Serializable(with = Iso8601InstantSerializer::class)
    val at: Instant,
) {
    @Serializable(with = OutcomeKindSerializer::class)
    enum class Kind(val rawValue: String) {
        /** Handed to the target app for the user. */
        DELIVERED("delivered"),

        /** Written to the clipboard and nothing else. */
        COPIED("copied"),

        /** A forward that did not happen. */
        FAILED("failed"),

        /** The request was found too late to carry out; nothing was done. */
        EXPIRED("expired"),
    }
}

/** The retired `shelved` decodes as expired: those files were never delivered. */
internal object OutcomeKindSerializer : KSerializer<BatchOutcome.Kind> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.xiangming.wechatbridge.core.inbox.BatchOutcome.Kind", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: BatchOutcome.Kind) = encoder.encodeString(value.rawValue)

    override fun deserialize(decoder: Decoder): BatchOutcome.Kind {
        val raw = decoder.decodeString()
        if (raw == "shelved") return BatchOutcome.Kind.EXPIRED
        return BatchOutcome.Kind.entries.firstOrNull { it.rawValue == raw }
            ?: throw SerializationException("Unknown batch outcome: $raw")
    }
}

/**
 * The app's own notes about a batch: `ready/<batch-id>/state.json`.
 *
 * Kept beside the manifest because the two have different writers: the
 * receiver owns the manifest, the app owns this file.
 */
@Serializable
data class BatchState(
    /** Null only while a forward has been noticed but not yet carried out. */
    val outcome: BatchOutcome?,
    /** Which share entry actually produced this batch; outlives `intent.json`. */
    val action: ShareAction? = null,
    /** The app a 「发送到自定义」 batch was pointed at, as named on screen then. */
    val targetName: String? = null,
    /** Snapshot of the group title recognised when the batch arrived. */
    val chatName: String? = null,
    /** The scene's stable id and its name at the time of use. */
    @SerialName("sceneID")
    val sceneId: String? = null,
    val sceneName: String? = null,
    @Required
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
) {
    /**
     * [targetName] null means "leave it alone": passing null must not erase the
     * name a custom forward already wrote.
     */
    fun withOutcome(outcome: BatchOutcome?, targetName: String? = null): BatchState =
        copy(outcome = outcome, targetName = targetName ?: this.targetName)

    /** Records scene/group metadata; null leaves an existing value alone. */
    fun withContext(
        chatName: String? = null,
        sceneId: String? = null,
        sceneName: String? = null,
    ): BatchState = copy(
        chatName = chatName ?: this.chatName,
        sceneId = sceneId ?: this.sceneId,
        sceneName = sceneName ?: this.sceneName,
    )

    fun encode(): ByteArray = inboxJson.encodeToString(serializer(), this).toByteArray(Charsets.UTF_8)

    companion object {
        const val FILE_NAME = "state.json"
        const val CURRENT_SCHEMA_VERSION = 1

        fun decode(bytes: ByteArray): BatchState =
            inboxJson.decodeFromString(serializer(), bytes.toString(Charsets.UTF_8))

        /**
         * The state a batch gets the first time the app ever sees it.
         *
         * A clipboard copy is already done, and is stamped with the batch's own
         * creation time rather than now. [requestedAction] (from `intent.json`)
         * wins over the manifest's older default.
         */
        fun initial(
            manifest: BatchManifest,
            requestedAction: ShareAction? = null,
            targetName: String? = null,
        ): BatchState {
            val action = requestedAction ?: manifest.action
            return when (action) {
                ShareAction.CLIPBOARD -> BatchState(
                    outcome = BatchOutcome(BatchOutcome.Kind.COPIED, at = manifest.createdAt),
                    action = action,
                    targetName = targetName,
                )
                else -> BatchState(outcome = null, action = action, targetName = targetName)
            }
        }
    }
}
