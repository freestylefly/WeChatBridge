package com.xiangming.wechatbridge.bubble

import android.content.ClipData
import android.content.ClipDescription
import android.net.Uri
import com.xiangming.wechatbridge.core.deliver.DeliveryPlanner
import com.xiangming.wechatbridge.core.inbox.ReadyItem
import com.xiangming.wechatbridge.core.summary.RelayFiles
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.core.summary.ShareOrigin
import com.xiangming.wechatbridge.data.RelayEntry
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.UUID

/** A file a drag can carry: where it is now, the name it goes out under, its MIME type. */
data class DragFile(val file: File, val name: String, val mimeType: String)

/**
 * What a staged batch can drag out besides text: its images (loose files,
 * or unpacked from a chat ZIP) and, for a native WeChat chat export, the
 * original ZIP. Other attachments (PDF, video, a plain ZIP…) are not here.
 */
data class BatchMedia(val images: List<DragFile>, val archive: DragFile?) {
    companion object {
        val EMPTY = BatchMedia(emptyList(), null)
    }
}

/** The images one drag takes: the first [files] of [total]. */
data class ImageSelection(val files: List<DragFile>, val total: Int) {
    val truncated: Boolean get() = total > files.size
}

object BubbleMedia {
    /** Most images one drag carries; the rest are left out with a toast. */
    const val MAX_IMAGES = 9

    const val ZIP_MIME = "application/zip"

    /** Directory-name prefix under `cacheDir/deliveries/` for drag copies (cleaned with the other deliveries). */
    const val DIRECTORY_PREFIX = "bubble-drag-"

    private fun isZip(name: String) = name.lowercase(Locale.ROOT).endsWith(".zip")

    /**
     * The native chat export of a chat batch: the summary's archive item, or
     * the first ZIP. Null for anything else (a ZIP in a files batch stays an
     * attachment).
     */
    fun chatArchive(entry: RelayEntry): ReadyItem? {
        val summary = entry.summary ?: return null
        if (summary.kind != RelaySummary.Kind.CHAT) return null
        val items = entry.batch.items
        val item = summary.archiveItemId?.let { id -> items.firstOrNull { it.id == id } }
            ?: items.firstOrNull { isZip(it.file.name) || isZip(it.displayName) }
            ?: return null
        return item.takeIf { isZip(it.file.name) || isZip(it.displayName) }
    }

    /** The name a loose image goes out under, with an image extension; null when it is no image. */
    fun imageName(displayName: String, fileName: String): String? {
        val shown = displayName.substringAfterLast('/').trim()
        if (shown.isNotEmpty() && DeliveryPlanner.isImage(shown)) return shown
        if (!DeliveryPlanner.isImage(fileName)) return null
        val ext = fileName.substringAfterLast('.')
        val base = shown.substringBeforeLast('.').ifEmpty { fileName.substringBeforeLast('.') }.ifEmpty { "image" }
        return "$base.$ext"
    }

    /** WeChat's suggested name, kept readable, always ending in `.zip`. */
    fun archiveName(displayName: String): String {
        val shown = displayName.substringAfterLast('/').trim().ifEmpty { "聊天记录.zip" }
        return if (isZip(shown)) shown else "$shown.zip"
    }

    /** Images of [names] (archive entry paths; folders skipped) in [directory], in order. */
    fun imagesIn(directory: File, names: List<String>, skip: String? = null): List<DragFile> =
        names.filter { it != skip && !it.endsWith("/") }.mapNotNull { path ->
            val leaf = path.substringAfterLast('/')
            if (!DeliveryPlanner.isImage(leaf)) null else DragFile(File(directory, path), leaf, DeliveryPlanner.mimeType(leaf))
        }

    /**
     * Looks [entry] over (blocking file IO). The chat ZIP is unpacked with
     * [extract] — by default [RelayFiles.extract], the cached copy the
     * summary and the detail page already use.
     */
    fun scan(
        entry: RelayEntry,
        extract: (File, UUID) -> RelayFiles.Extracted = RelayFiles::extract,
    ): BatchMedia {
        val archiveItem = chatArchive(entry)
        val images = mutableListOf<DragFile>()
        for (item in entry.batch.items) {
            if (item.id == archiveItem?.id) {
                val unpacked = runCatching { extract(item.file, entry.batch.id) }.getOrNull() ?: continue
                images += imagesIn(unpacked.directory, unpacked.names)
                continue
            }
            if (item.contentType == ShareOrigin.NOTE_CONTENT_TYPE) continue
            val name = imageName(item.displayName, item.file.name) ?: continue
            images += DragFile(item.file, name, DeliveryPlanner.mimeType(name))
        }
        val archive = archiveItem?.takeIf { it.file.isFile }?.let {
            DragFile(it.file, archiveName(it.displayName), ZIP_MIME)
        }
        return BatchMedia(images.filter { it.file.isFile }, archive)
    }

    /** At most [limit], in order. */
    fun select(images: List<DragFile>, limit: Int = MAX_IMAGES): ImageSelection =
        ImageSelection(images.take(limit), images.size)

    /**
     * Copies [files] into [directory] (under `cacheDir/deliveries/`, which the
     * FileProvider serves): inbox originals never leave the app. Names are
     * made unique (`a.png`, `a (2).png`) and keep their extensions.
     */
    fun stage(files: List<DragFile>, directory: File): List<DragFile> {
        if (!directory.isDirectory && !directory.mkdirs()) throw java.io.IOException("cannot create $directory")
        val used = HashSet<String>()
        return files.map { source ->
            val name = DeliveryPlanner.uniqueName(source.name.replace('/', '_'), used)
            val destination = File(directory, name)
            Files.copy(source.file.toPath(), destination.toPath())
            source.copy(file = destination, name = name)
        }
    }
}

/** What goes into a drag's ClipData: one item per URI, the distinct MIME types in order. */
data class ClipPlan(val mimeTypes: List<String>, val itemCount: Int)

object DragClip {
    fun plan(mimeTypes: List<String>): ClipPlan = ClipPlan(mimeTypes.distinct(), mimeTypes.size)

    /**
     * URIs only, no text: an input box would paste a URI it finds next to
     * text. Null when there is nothing to carry.
     */
    fun build(label: String, items: List<Pair<Uri, String>>): ClipData? {
        if (items.isEmpty()) return null
        val plan = plan(items.map { it.second })
        val clip = ClipData(ClipDescription(label, plan.mimeTypes.toTypedArray()), ClipData.Item(items.first().first))
        items.drop(1).forEach { clip.addItem(ClipData.Item(it.first)) }
        return clip
    }
}
