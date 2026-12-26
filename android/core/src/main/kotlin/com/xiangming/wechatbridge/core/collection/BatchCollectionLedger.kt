package com.xiangming.wechatbridge.core.collection

import com.xiangming.wechatbridge.core.collection.BatchCollection.Status
import com.xiangming.wechatbridge.core.inbox.InboxFiles
import com.xiangming.wechatbridge.core.inbox.Iso8601InstantSerializer
import com.xiangming.wechatbridge.core.inbox.UuidSerializer
import com.xiangming.wechatbridge.core.inbox.inboxJson
import com.xiangming.wechatbridge.core.scene.trimFoundationWhitespace
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.text.BreakIterator
import java.time.Instant
import java.util.Locale
import java.util.UUID

/** Why a ledger operation was refused. The app maps each case to a localized message. */
class BatchCollectionException(val failure: Failure) : Exception(failure.name) {
    enum class Failure {
        /** The group or the member is gone (Swift: 部分收集文件已不存在，请查看批次。). */
        MISSING,

        /** The group is being delivered (正在交付，请稍后操作。). */
        BUSY,

        /** The group has no files (这组收集没有文件。). */
        EMPTY,

        /** The ledger or an argument is unusable (收集记录无法读取，原始文件已保留。). */
        INVALID,
    }
}

/**
 * Only the app writes this ledger. Original batches stay in Ready, with no
 * duplicate payloads. Seen IDs survive detaching a member so reload cannot
 * unexpectedly collect it again after a crash or restart.
 *
 * Port of Swift `BatchCollectionLedger`. Swift's value semantics are replaced
 * by a mutable object; use [copy] where a snapshot is needed. Not thread-safe:
 * keep one writer.
 */
class BatchCollectionLedger private constructor(
    private val items: MutableList<BatchCollection>,
    private val seen: MutableSet<UUID>,
) {
    constructor() : this(mutableListOf(), mutableSetOf())

    val schemaVersion: Int get() = SCHEMA_VERSION

    val collections: List<BatchCollection> get() = items.toList()

    val seenBatchIDs: Set<UUID> get() = seen.toSet()

    /** The open (collecting) group, if any. */
    val current: BatchCollection? get() = items.firstOrNull { it.status == Status.COLLECTING }

    /**
     * Members of every group not yet delivered. Pass to
     * `InboxReader.pruneHistory(excluding = ...)` so retention never deletes them.
     */
    val protectedBatchIDs: Set<UUID>
        get() = items.filter { it.status != Status.DELIVERED }.flatMap { it.batchIDs }.toSet()

    fun copy(): BatchCollectionLedger = BatchCollectionLedger(items.toMutableList(), seen.toMutableSet())

    /**
     * Adds [batchID] to the open group, opening one if needed. A batch seen
     * before is never collected again; the id of the group holding it (or
     * [batchID] itself when it was detached) is returned.
     */
    fun append(batchID: UUID, at: Instant = Instant.now()): UUID {
        if (batchID in seen) {
            return items.firstOrNull { batchID in it.batchIDs }?.id ?: batchID
        }
        if (current == null) items += BatchCollection(createdAt = at)
        val index = items.indexOfFirst { it.status == Status.COLLECTING }
        items[index] = items[index].let { it.copy(batchIDs = it.batchIDs + batchID) }
        seen += batchID
        return items[index].id
    }

    /** Reopens a parked or failed group, parking whichever is open. */
    fun resume(id: UUID) {
        val index = editableIndex(id)
        if (items[index].batchIDs.isEmpty()) throw BatchCollectionException(BatchCollectionException.Failure.EMPTY)
        parkCurrent()
        items[index] = items[index].copy(status = Status.COLLECTING, detail = null)
    }

    fun parkCurrent() {
        for (i in items.indices) {
            if (items[i].status == Status.COLLECTING) items[i] = items[i].copy(status = Status.DRAFT)
        }
    }

    /** Trimmed, at most 120 characters (grapheme clusters, as Swift `prefix`). */
    fun rename(id: UUID, to: String) {
        val index = editableIndex(id)
        items[index] = items[index].copy(name = to.trimFoundationWhitespace().prefixGraphemes(MAX_NAME_LENGTH))
    }

    fun setDefaultChatName(id: UUID, name: String) {
        val trimmed = name.trimFoundationWhitespace()
        if (trimmed.isEmpty()) throw BatchCollectionException(BatchCollectionException.Failure.INVALID)
        val index = editableIndex(id)
        items[index] = items[index].copy(defaultChatName = trimmed)
    }

    /**
     * Detaches [batchID] from group [from]; it stays in [seenBatchIDs]. Returns
     * its former position for [restore]. An emptied group becomes a draft.
     */
    fun remove(batchID: UUID, from: UUID): Int {
        val index = editableIndex(from)
        val position = items[index].batchIDs.indexOf(batchID)
        if (position < 0) throw BatchCollectionException(BatchCollectionException.Failure.MISSING)
        val members = items[index].batchIDs.toMutableList().also { it.removeAt(position) }
        items[index] = items[index].copy(
            batchIDs = members,
            status = if (members.isEmpty()) Status.DRAFT else items[index].status,
        )
        return position
    }

    /** Undo of [remove]: re-inserts at [position] (clamped), unless another group took it. */
    fun restore(batchID: UUID, to: UUID, at: Int) {
        val index = editableIndex(to)
        if (items.any { batchID in it.batchIDs }) throw BatchCollectionException(BatchCollectionException.Failure.BUSY)
        val members = items[index].batchIDs.toMutableList()
        members.add(at.coerceIn(0, members.size), batchID)
        items[index] = items[index].copy(batchIDs = members)
    }

    /** Freeze before enqueueing any paste. Later shares cannot enter this group. */
    fun beginDelivery(id: UUID): List<UUID> {
        val index = editableIndex(id)
        if (items[index].batchIDs.isEmpty()) throw BatchCollectionException(BatchCollectionException.Failure.EMPTY)
        items[index] = items[index].copy(status = Status.DELIVERING, detail = null)
        return items[index].batchIDs
    }

    fun finishDelivery(id: UUID, succeeded: Boolean, target: String, detail: String, scene: String? = null) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0 || items[index].status != Status.DELIVERING) {
            throw BatchCollectionException(BatchCollectionException.Failure.MISSING)
        }
        items[index] = items[index].copy(
            status = if (succeeded) Status.DELIVERED else Status.RETRY,
            targetName = target,
            detail = detail,
            sceneName = scene,
        )
    }

    /**
     * After a restart nothing is delivering any more: such groups become
     * retryable, files kept. [detail] defaults to the Swift L10n source key;
     * the app may pass its localized text.
     */
    fun recoverInterruptedDeliveries(detail: String = INTERRUPTED_DETAIL) {
        for (i in items.indices) {
            if (items[i].status == Status.DELIVERING) items[i] = items[i].copy(status = Status.RETRY, detail = detail)
        }
    }

    /** Drops the group record. The member batches stay in Ready (and in [seenBatchIDs]). */
    fun forget(id: UUID) {
        items.removeAt(editableIndex(id))
    }

    private fun editableIndex(id: UUID): Int {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) throw BatchCollectionException(BatchCollectionException.Failure.MISSING)
        if (items[index].status == Status.DELIVERING) throw BatchCollectionException(BatchCollectionException.Failure.BUSY)
        return index
    }

    // region Persistence

    /**
     * `collections.json` as Swift writes it: sorted keys, ISO-8601 dates,
     * upper-case UUIDs, nil optionals omitted, `seenBatchIDs` sorted for a
     * stable file.
     */
    fun encode(): String {
        val dto = LedgerDto(
            schemaVersion = SCHEMA_VERSION,
            collections = items.map(CollectionDto::of),
            seenBatchIDs = seen.sortedBy { it.toString().uppercase() },
        )
        val element = inboxJson.encodeToJsonElement(LedgerDto.serializer(), dto)
        return inboxJson.encodeToString(JsonElement.serializer(), sorted(element))
    }

    /** Atomic write, owner-only permissions (0600). */
    @Throws(IOException::class)
    fun save(file: File) {
        InboxFiles.writeAtomically(file, encode().toByteArray(Charsets.UTF_8))
        try {
            Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
        } catch (_: UnsupportedOperationException) {
            // Not a POSIX file system: nothing to tighten.
        }
    }

    override fun equals(other: Any?): Boolean =
        other is BatchCollectionLedger && items == other.items && seen == other.seen

    override fun hashCode(): Int = 31 * items.hashCode() + seen.hashCode()

    override fun toString(): String = "BatchCollectionLedger(collections=$items, seenBatchIDs=$seen)"

    // endregion

    @Serializable
    private class LedgerDto(
        val schemaVersion: Int,
        val collections: List<CollectionDto>,
        val seenBatchIDs: List<@Serializable(with = UuidSerializer::class) UUID>,
    )

    /**
     * The wire shape of a [BatchCollection]. Unlike the class (whose defaults
     * mirror Swift's `init`), every non-optional key is required, as in
     * Swift's synthesized `init(from:)`: a missing `name` fails the load.
     */
    @Serializable
    private class CollectionDto(
        @Serializable(with = UuidSerializer::class) val id: UUID,
        @Serializable(with = Iso8601InstantSerializer::class) val createdAt: Instant,
        val name: String,
        val batchIDs: List<@Serializable(with = UuidSerializer::class) UUID>,
        val status: Status,
        val targetName: String? = null,
        val detail: String? = null,
        val sceneName: String? = null,
        val defaultChatName: String? = null,
    ) {
        fun toCollection() = BatchCollection(
            id, createdAt, name, batchIDs, status, targetName, detail, sceneName, defaultChatName,
        )

        companion object {
            fun of(c: BatchCollection) = CollectionDto(
                c.id, c.createdAt, c.name, c.batchIDs, c.status,
                c.targetName, c.detail, c.sceneName, c.defaultChatName,
            )
        }
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_NAME_LENGTH = 120

        /** Swift's L10n source string for an interrupted delivery. */
        const val INTERRUPTED_DETAIL = "交付被中断，原始文件已保留。请确认目标附件后再重试。"

        /** A missing file is an empty ledger. Anything unreadable fails closed. */
        @Throws(IOException::class, SerializationException::class, BatchCollectionException::class)
        fun load(file: File): BatchCollectionLedger {
            if (!file.exists()) return BatchCollectionLedger()
            return decode(file.readBytes().toString(Charsets.UTF_8))
        }

        /**
         * Decodes and validates. Throws [SerializationException] for malformed
         * or incomplete JSON and [BatchCollectionException] (INVALID) for a
         * ledger that decodes but is inconsistent.
         */
        fun decode(text: String): BatchCollectionLedger {
            val dto = strictJson.decodeFromString(LedgerDto.serializer(), text)
            val groups = dto.collections.map { it.toCollection() }
            val members = groups.flatMap { it.batchIDs }
            val seenSet = dto.seenBatchIDs.toSet()
            val valid = dto.schemaVersion == SCHEMA_VERSION &&
                groups.map { it.id }.toSet().size == groups.size &&
                members.toSet().size == members.size &&
                seenSet.containsAll(members) &&
                groups.count { it.status == Status.COLLECTING } <= 1
            if (!valid) throw BatchCollectionException(BatchCollectionException.Failure.INVALID)
            return BatchCollectionLedger(groups.toMutableList(), seenSet.toMutableSet())
        }

        /**
         * Like the inbox dialect but without input coercion: an unknown
         * `status` must fail the load (Swift enum decoding) rather than fall
         * back to a Kotlin default.
         */
        private val strictJson = Json(inboxJson) { coerceInputValues = false }

        private fun sorted(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> JsonObject(element.toSortedMap().mapValues { sorted(it.value) })
            is JsonArray -> JsonArray(element.map(::sorted))
            else -> element
        }

        private fun String.prefixGraphemes(count: Int): String {
            val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
            iterator.setText(this)
            var end = 0
            repeat(count) {
                val next = iterator.next()
                if (next == BreakIterator.DONE) return this
                end = next
            }
            return substring(0, end)
        }
    }
}
