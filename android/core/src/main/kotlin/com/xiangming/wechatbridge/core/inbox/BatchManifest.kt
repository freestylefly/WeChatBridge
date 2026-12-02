package com.xiangming.wechatbridge.core.inbox

import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

/** How the file was obtained. Raw values match Swift `LoadStrategy`. */
@Serializable
enum class LoadStrategy {
    /** A byte stream was copied (Android: `ContentResolver.openInputStream`). */
    @SerialName("fileRepresentation")
    FILE_REPRESENTATION,

    /** The host only offered a file URL. */
    @SerialName("fileURL")
    FILE_URL,
}

@Serializable
data class ManifestItem(
    @SerialName("id")
    @Serializable(with = UuidSerializer::class)
    val id: UUID,
    /** Sanitised name; also the on-disk filename inside the item's UUID directory. */
    val displayName: String,
    /** Relative to the batch directory. Absolute paths are never persisted. */
    val relativePath: String,
    val contentType: String? = null,
    val byteCount: Long,
    /** Position in the original share, kept so history preserves the sender's order. */
    val itemIndex: Int,
    val attachmentIndex: Int,
    val loadStrategy: LoadStrategy,
)

/**
 * `manifest.json`. Field names are the Swift `Codable` keys, so a manifest is
 * readable by the Mac and iOS builds and vice versa.
 */
@Serializable
data class BatchManifest(
    @SerialName("batchID")
    @Serializable(with = UuidSerializer::class)
    val batchId: UUID,
    @Serializable(with = Iso8601InstantSerializer::class)
    val createdAt: Instant,
    val items: List<ManifestItem>,
    /**
     * Added after the first builds shipped, so it decodes as optional and
     * defaults to the clipboard copy without bumping the schema version.
     */
    val action: ShareAction = ShareAction.CLIPBOARD,
    @Required
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
) {
    fun encode(): ByteArray = inboxJson.encodeToString(serializer(), this).toByteArray(Charsets.UTF_8)

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1

        /** Throws `SerializationException` / `IllegalArgumentException` on malformed input. */
        fun decode(bytes: ByteArray): BatchManifest =
            inboxJson.decodeFromString(serializer(), bytes.toString(Charsets.UTF_8))
    }
}
