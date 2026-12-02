package com.xiangming.wechatbridge.receive

import com.xiangming.wechatbridge.core.WeChatReadException
import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.inbox.BatchManifest
import com.xiangming.wechatbridge.core.inbox.BatchStaging
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.core.inbox.LoadStrategy
import com.xiangming.wechatbridge.core.inbox.ManifestItem
import com.xiangming.wechatbridge.core.inbox.ShareAction
import com.xiangming.wechatbridge.core.summary.ShareOrigin
import com.xiangming.wechatbridge.core.transcript.TranscriptRecord
import com.xiangming.wechatbridge.core.util.AttachmentDiagnostic
import com.xiangming.wechatbridge.core.util.DiagnosticsLog
import com.xiangming.wechatbridge.core.util.DisplayName
import com.xiangming.wechatbridge.core.util.ImportDiagnostics
import com.xiangming.wechatbridge.core.util.NameSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

/** One ZIP in a saved batch, as read after the commit. */
data class ArchiveCheck(
    val displayName: String,
    /** [WeChatArchive.messageCount]; null when the archive has no recognisable WeChat TXT or failed to verify. */
    val messageCount: Int?,
    /** Non-TXT files inside the archive (images, videos, documents). Null when unreadable. */
    val attachmentCount: Int?,
) {
    val isWeChatFormat: Boolean get() = messageCount != null
}

/** What [UriImporter] did with one share. */
sealed interface ImportOutcome {
    data class Saved(
        val batchId: UUID,
        val directory: File,
        val items: List<ManifestItem>,
        val archives: List<ArchiveCheck>,
        /** Every parsed record across the batch's WeChat archives, oldest first. */
        val records: List<TranscriptRecord>,
        val collect: Boolean,
    ) : ImportOutcome

    data class Failed(val failure: ReceiveFailure) : ImportOutcome
}

/**
 * Copies a share into `inbox/staging/<id>/` and publishes it to `ready/` in
 * one atomic rename (port of `AttachmentImporter` + the import half of the iOS
 * `ShareViewController`).
 *
 * - Streams are copied in [BUFFER_SIZE] chunks, never read whole.
 * - All items or none: any failure (including cancellation) discards staging.
 * - Every share, kept or refused, leaves a redacted record in `inbox/diagnostics/`.
 *
 * The copy must finish while the receiving Activity is alive: the sender's
 * URI grant does not outlive it (android-plan §2.1).
 */
class UriImporter(
    private val inbox: Inbox,
    /** Recorded as `extensionVersion`; a field report that does not name its build is useless. */
    private val buildVersion: String? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** Device MIME table (`MimeTypeMap`) as a last resort; injected so tests stay JVM-only. */
    private val extensionLookup: (String) -> String? = { null },
) {
    /** Runs on [Dispatchers.IO]; cancelling the caller discards the staging batch. */
    suspend fun import(items: List<ShareItem>, collect: Boolean): ImportOutcome {
        val context = coroutineContext
        return withContext(Dispatchers.IO) {
            importBlocking(items, collect) { context.ensureActive() }
        }
    }

    /**
     * Blocking form of [import]. [checkCancellation] is called between chunks
     * and should throw to stop; the exception is rethrown after cleanup.
     */
    fun importBlocking(
        items: List<ShareItem>,
        collect: Boolean,
        checkCancellation: () -> Unit = {},
    ): ImportOutcome {
        val createdAt = clock.instant()
        val diagnostics = mutableListOf<AttachmentDiagnostic>()

        fun record(batchId: UUID, succeeded: Boolean) {
            DiagnosticsLog.record(
                ImportDiagnostics(
                    action = ACTION.rawValue,
                    attachments = diagnostics.toList(),
                    batchID = batchId,
                    createdAt = createdAt,
                    extensionVersion = buildVersion,
                    inputItemCount = items.size,
                    succeeded = succeeded,
                ),
                inbox.diagnostics.toPath(),
            )
        }

        fun refuse(failure: ReceiveFailure, batchId: UUID = UUID.randomUUID()): ImportOutcome {
            record(batchId, succeeded = false)
            return ImportOutcome.Failed(failure)
        }

        if (items.isEmpty()) return refuse(ReceiveFailure.EmptyShare)
        if (items.size > MAX_ITEMS) return refuse(ReceiveFailure.TooManyItems(items.size))
        // Links and text are read as values and merged into one note, as on iOS; everything else is a file.
        val streams = items.withIndex().filter { it.value is ShareItem.Stream }
        val origin = ShareOrigins.from(items.filterIsInstance<ShareItem.Text>())
        if (streams.isEmpty() && origin == null) {
            diagnostics += noteDiagnostic(items.size, null, "empty text")
            return refuse(ReceiveFailure.EmptyShare)
        }

        val staging = try {
            BatchStaging.create(inbox)
        } catch (_: IOException) {
            return refuse(ReceiveFailure.StorageFailed)
        }

        val manifestItems = mutableListOf<ManifestItem>()
        val committed: File
        try {
            for ((index, item) in streams) {
                checkCancellation()
                val result = copyStream(item as ShareItem.Stream, index, staging, checkCancellation)
                diagnostics += result.diagnostic
                val failure = result.failure
                if (failure != null) {
                    staging.discard()
                    return refuse(failure, staging.batchId)
                }
                manifestItems += result.item!!
            }
            if (origin != null) {
                val result = writeNote(origin, items.size, staging)
                diagnostics += result.diagnostic
                manifestItems += result.item!!
            }
            checkCancellation()

            val manifest = BatchManifest(
                batchId = staging.batchId,
                createdAt = createdAt,
                items = manifestItems,
                action = ACTION,
            )
            val payload = ImportDiagnostics(
                action = ACTION.rawValue,
                attachments = diagnostics.toList(),
                batchID = staging.batchId,
                createdAt = createdAt,
                extensionVersion = buildVersion,
                inputItemCount = items.size,
                succeeded = true,
            ).encoded()?.toByteArray(StandardCharsets.UTF_8)
            if (collect) CollectMarker.mark(staging.directory)
            // What RelaySummary reads for the LINK card and the source app (iOS writes it here too).
            origin?.write(staging.directory)
            committed = staging.commit(manifest, payload, intent = null, inbox = inbox)
        } catch (error: Throwable) {
            staging.discard()
            if (error is IOException) return refuse(ReceiveFailure.StorageFailed, staging.batchId)
            // Cancellation (or anything unexpected): nothing was published; let the caller see it.
            record(staging.batchId, succeeded = false)
            throw error
        }
        record(staging.batchId, succeeded = true)
        runCatching { inbox.pruneStaging(now = clock.instant()) }

        // The files are durable; what follows only describes them and can never unsave them,
        // so it is neither cancellable nor allowed to throw.
        val archives = mutableListOf<ArchiveCheck>()
        val records = mutableListOf<TranscriptRecord>()
        for (manifestItem in manifestItems) {
            if (!manifestItem.displayName.endsWith(".zip", ignoreCase = true)) continue
            val file = File(committed, manifestItem.relativePath)
            val check = runCatching { checkArchive(manifestItem.displayName, file) }
                .getOrElse { ArchiveCheck(manifestItem.displayName, null, null) }
            archives += check
            if (check.isWeChatFormat) records += runCatching { readRecords(file) }.getOrDefault(emptyList())
        }
        return ImportOutcome.Saved(
            batchId = staging.batchId,
            directory = committed,
            items = manifestItems.toList(),
            archives = archives,
            records = records.sortedBy { it.date },
            collect = collect,
        )
    }

    private class ItemResult(
        val item: ManifestItem?,
        val diagnostic: AttachmentDiagnostic,
        val failure: ReceiveFailure?,
    )

    private fun copyStream(
        source: ShareItem.Stream,
        index: Int,
        staging: BatchStaging,
        checkCancellation: () -> Unit,
    ): ItemResult {
        val mime = source.mimeType
        val suggested = runCatching { source.displayName() }.getOrNull()?.takeIf { it.isNotBlank() }
        val suggestedExtension = suggested?.substringAfterLast('.', "")?.takeIf { it.isNotEmpty() && it != suggested }
        val nameSource = when {
            suggested != null -> NameSource.SUGGESTED
            source.loadStrategy == LoadStrategy.FILE_URL -> NameSource.FILE_URL
            else -> NameSource.TEMPORARY_FILE
        }

        fun diagnostic(byteCount: Long?, failure: String?) = AttachmentDiagnostic(
            itemIndex = 0,
            attachmentIndex = index,
            registeredTypeIdentifiers = listOfNotNull(mime),
            hasSuggestedName = suggested != null,
            suggestedNameExtension = suggestedExtension,
            nameSource = nameSource,
            selectedTypeIdentifier = mime,
            loadStrategy = source.loadStrategy.rawValue(),
            byteCount = byteCount,
            failure = failure,
        )

        val input: InputStream = try {
            source.open()
        } catch (error: Exception) {
            // Only the class name: messages from providers can carry paths and chat titles.
            return ItemResult(null, diagnostic(null, "open: ${error.javaClass.simpleName}"), ReceiveFailure.Unreadable)
        }

        input.use { stream ->
            val buffer = ByteArray(BUFFER_SIZE)
            val headerLength = readUpTo(stream, buffer, HEADER_SIZE)
            val fallbackExtension = MimeTypes.extension(mime, extensionLookup) ?: MimeTypes.sniff(buffer, headerLength)
            val displayName = DisplayName.sanitize(suggested, fallbackExtension)
            val itemId = UUID.randomUUID()
            val destination = staging.destination(itemId, displayName)
            var total = 0L
            try {
                Files.newOutputStream(destination.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { out ->
                    if (headerLength > 0) {
                        out.write(buffer, 0, headerLength)
                        total += headerLength
                    }
                    while (true) {
                        checkCancellation()
                        val count = stream.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                        total += count
                    }
                    out.flush()
                }
            } catch (error: IOException) {
                // A read failure from the sender's side is theirs; ours would surface on write.
                return ItemResult(null, diagnostic(total, "copy: ${error.javaClass.simpleName}"), ReceiveFailure.Unreadable)
            }

            if (total == 0L) {
                return ItemResult(null, diagnostic(0, "empty file"), ReceiveFailure.EmptyFile(displayName))
            }
            val item = ManifestItem(
                id = itemId,
                displayName = displayName,
                relativePath = staging.relativePath(itemId, displayName),
                contentType = mime,
                byteCount = total,
                itemIndex = 0,
                attachmentIndex = index,
                loadStrategy = source.loadStrategy,
            )
            return ItemResult(item, diagnostic(total, null), null)
        }
    }

    /** iOS `writeNote`: the TXT that carries the link to wherever the batch is delivered. */
    private fun writeNote(origin: ShareOrigin, index: Int, staging: BatchStaging): ItemResult {
        val body = origin.note.toByteArray(StandardCharsets.UTF_8)
        val name = ShareOrigins.noteFileName(origin)
        val id = UUID.randomUUID()
        Files.write(staging.destination(id, name).toPath(), body, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        val item = ManifestItem(
            id = id,
            displayName = name,
            relativePath = staging.relativePath(id, name),
            contentType = NOTE_CONTENT_TYPE,
            byteCount = body.size.toLong(),
            itemIndex = 0,
            attachmentIndex = index,
            loadStrategy = LoadStrategy.FILE_REPRESENTATION,
        )
        return ItemResult(item, noteDiagnostic(index, body.size.toLong(), null), null)
    }

    private fun noteDiagnostic(index: Int, byteCount: Long?, failure: String?) = AttachmentDiagnostic(
        itemIndex = 0,
        attachmentIndex = index,
        registeredTypeIdentifiers = listOf(NOTE_CONTENT_TYPE),
        hasSuggestedName = false,
        selectedTypeIdentifier = NOTE_CONTENT_TYPE,
        byteCount = byteCount,
        failure = failure,
    )

    private fun checkArchive(displayName: String, file: File): ArchiveCheck {
        val count = try {
            WeChatArchive.messageCount(file, zone)
        } catch (_: WeChatReadException) {
            null
        } catch (_: IOException) {
            null
        }
        return ArchiveCheck(displayName, count, if (count != null) attachmentCount(file) else null)
    }

    private fun readRecords(file: File): List<TranscriptRecord> = try {
        WeChatArchive.transcript(file, zone)?.records.orEmpty()
    } catch (_: WeChatReadException) {
        emptyList()
    } catch (_: IOException) {
        emptyList()
    }

    companion object {
        /** Same ceiling as the iOS share extension (`NSExtensionActivationSupportsFileWithMaxCount`). */
        const val MAX_ITEMS = 32

        const val BUFFER_SIZE = 64 * 1024
        private const val HEADER_SIZE = 4

        /** Every save is recorded as `collect`, as on iOS; the collect entry adds [CollectMarker]. */
        val ACTION = ShareAction.COLLECT

        /** iOS `ShareOrigin.noteContentType` (`public.url`): what RelaySummary and delivery look for. */
        const val NOTE_CONTENT_TYPE = ShareOrigin.NOTE_CONTENT_TYPE

        private fun readUpTo(stream: InputStream, buffer: ByteArray, length: Int): Int {
            var read = 0
            while (read < length) {
                val count = stream.read(buffer, read, length - read)
                if (count < 0) break
                read += count
            }
            return read
        }

        /** Non-directory, non-TXT entries. ISO-8859-1 never fails to decode a GBK name, and only the suffix matters. */
        private fun attachmentCount(file: File): Int? = try {
            ZipFile(file, StandardCharsets.ISO_8859_1).use { zip ->
                zip.entries().asSequence().count { !it.isDirectory && !it.name.lowercase().endsWith(".txt") }
            }
        } catch (_: IOException) {
            null
        }

        private fun LoadStrategy.rawValue(): String = when (this) {
            LoadStrategy.FILE_REPRESENTATION -> "fileRepresentation"
            LoadStrategy.FILE_URL -> "fileURL"
        }
    }
}
