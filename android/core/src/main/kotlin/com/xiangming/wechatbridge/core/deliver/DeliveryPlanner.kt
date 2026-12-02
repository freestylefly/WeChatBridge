package com.xiangming.wechatbridge.core.deliver

import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.summary.ShareOrigin
import com.xiangming.wechatbridge.core.transcript.TranscriptMerge
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.time.ZoneId
import java.util.Locale

/**
 * Turns batches into the files the share Intents hand over. Port of
 * `ios/App/Deliver/DeliveryPlanner.swift`, plus the two Android routes
 * (TXT only, inline text). Pure file work: [java.io.File] and MIME strings,
 * no `Uri`, so every rule is covered by unit tests.
 */
object DeliveryPlanner {
    const val TRANSCRIPT_NAME = "聊天记录.txt"

    /**
     * Largest inline text (prompt included, UTF-8 bytes) that goes as
     * `EXTRA_TEXT`; above it the transcript goes as a file, so the Intent
     * stays clear of the Binder transaction limit (plan §3.5).
     */
    const val INLINE_TEXT_LIMIT = 100 * 1024

    /**
     * Builds the package in [workDirectory], which the caller owns (:app
     * passes `cacheDir/deliveries/<id>/`). It must be absent or empty; on
     * failure it is removed again.
     */
    fun plan(request: DeliveryRequest, workDirectory: File): DeliveryPackage {
        if (!request.format.usesIntent) throw DeliveryPlanException(DeliveryPlanException.Reason.UNSUPPORTED_FORMAT)
        if (workDirectory.exists() && !workDirectory.list().isNullOrEmpty()) {
            throw IOException("work directory not empty: $workDirectory")
        }
        if (!workDirectory.isDirectory && !workDirectory.mkdirs()) throw IOException("cannot create $workDirectory")
        try {
            return when (request.format) {
                DeliveryFormat.ARCHIVE -> archive(request, workDirectory)
                else -> text(request, workDirectory)
            }
        } catch (e: Throwable) {
            workDirectory.deleteRecursively()
            throw e
        }
    }

    // Archive

    /** Copies, never the originals in the inbox: a receiving app may touch what it is handed. */
    private fun archive(request: DeliveryRequest, work: File): DeliveryPackage {
        val used = HashSet<String>()
        val files = request.batches.flatMap { it.items }.map { item ->
            val destination = File(work, uniqueName(item.displayName, used))
            Files.copy(item.file.toPath(), destination.toPath())
            DeliveryFile(destination, mimeType(destination.name))
        }
        return DeliveryPackage(
            workDirectory = work,
            format = DeliveryFormat.ARCHIVE,
            shares = group(files, request.target.maxAttachments),
            prompt = request.prompt,
            omitted = emptyList(),
        )
    }

    // Transcript routes

    private class Source(
        val body: String,
        /** False for a text in another layout, which cannot be merged by time. */
        val isChat: Boolean,
        val transcriptPath: String,
        val directory: File,
        val names: List<String>,
    )

    private fun text(request: DeliveryRequest, work: File): DeliveryPackage {
        val format = request.format
        val sources = mutableListOf<Source>()
        val standaloneImages = mutableListOf<Pair<String, File>>()
        val omitted = mutableListOf<String>()
        for (batch in request.batches) {
            var found = false
            var foundImage = false
            for (item in batch.items) {
                val transcript = if (item.file.extension.lowercase(Locale.ROOT) == "zip" && item.file.isFile) {
                    WeChatArchive.transcript(item.file, request.zone)
                } else {
                    null
                }
                val note = if (transcript == null && item.contentType == ShareOrigin.NOTE_CONTENT_TYPE) readUtf8(item.file) else null
                when {
                    transcript != null -> {
                        val directory = File(work, "src/${batch.id}/${item.id}")
                        if (!directory.mkdirs()) throw IOException("cannot create $directory")
                        val names = WeChatArchive.extract(item.file, directory)
                        sources += Source(transcript.body, transcript.records != null, transcript.path, directory, names)
                        found = true
                    }
                    note != null -> {
                        // A shared link goes as its note, under its own name.
                        val name = item.file.name
                        sources += Source(note, false, name, item.file.absoluteFile.parentFile, listOf(name))
                        found = true
                    }
                    item.file.isFile && isImage(item.displayName) -> {
                        // Standalone image shared alongside a chat batch (or merged into the same collection).
                        standaloneImages += item.displayName.substringAfterLast('/') to item.file
                        foundImage = true
                    }
                    else -> omitted += item.displayName
                }
            }
            if (!found && !foundImage) throw DeliveryPlanException(DeliveryPlanException.Reason.NO_ARCHIVE)
        }
        if (sources.isEmpty()) throw DeliveryPlanException(DeliveryPlanException.Reason.NO_ARCHIVE)

        val output = File(work, "out")
        if (!output.mkdirs()) throw IOException("cannot create $output")

        // Images first, so a renamed duplicate is known before the merged
        // transcript is written and can point at its new name.
        val takeImages = when (format) {
            DeliveryFormat.TRANSCRIPT_AND_IMAGES -> true
            DeliveryFormat.INLINE_TEXT -> request.target.acceptsImages
            else -> false
        }
        val used = hashSetOf(TRANSCRIPT_NAME)
        val byName = HashMap<String, File>()
        val images = mutableListOf<DeliveryFile>()
        val leftImages = mutableListOf<String>()
        val renames = mutableListOf<Map<String, String>>()
        fun addImage(leaf: String, file: File): String? {
            val existing = byName[leaf]
            if (existing != null && contentsEqual(existing, file)) return null
            val finalName = uniqueName(leaf, used)
            if (byName[leaf] == null) byName[leaf] = file
            if (takeImages) {
                val destination = File(output, finalName)
                Files.copy(file.toPath(), destination.toPath())
                images += DeliveryFile(destination, mimeType(finalName))
            } else {
                leftImages += finalName
            }
            return finalName
        }
        for (source in sources) {
            val renamed = HashMap<String, String>()
            for (name in source.names) {
                if (name == source.transcriptPath || name.endsWith("/")) continue
                val file = File(source.directory, name)
                val leaf = name.substringAfterLast('/')
                if (!isImage(leaf)) {
                    omitted += leaf
                    continue
                }
                val finalName = addImage(leaf, file) ?: continue
                if (finalName != leaf) renamed[leaf] = finalName
            }
            renames += renamed
        }
        for ((leaf, file) in standaloneImages) {
            addImage(leaf, file)
        }

        // A text that is not a chat record keeps its own name.
        val textName = if (sources.any { it.isChat }) TRANSCRIPT_NAME else sources[0].transcriptPath.substringAfterLast('/')
        val merged: String? = if (sources.size == 1) null else merge(sources, renames, request.zone)

        var inlineText: String? = null
        var fellBack = false
        if (format == DeliveryFormat.INLINE_TEXT) {
            val body = merged ?: sources[0].body
            val size = body.toByteArray(Charsets.UTF_8).size + (request.prompt?.toByteArray(Charsets.UTF_8)?.size ?: 0)
            if (size <= INLINE_TEXT_LIMIT) inlineText = body else fellBack = true
        }

        var transcriptDeliveryFile: DeliveryFile? = null
        if (inlineText == null) {
            val transcriptFile = File(output, textName)
            if (merged == null) {
                // Byte for byte: a single export goes out exactly as WeChat wrote it.
                Files.copy(File(sources[0].directory, sources[0].transcriptPath).toPath(), transcriptFile.toPath())
            } else {
                transcriptFile.writeText(merged, Charsets.UTF_8)
            }
            transcriptDeliveryFile = DeliveryFile(transcriptFile, mimeType(textName))
        }

        val shares = if (transcriptDeliveryFile != null && images.isNotEmpty() && request.target.separatesTextAndImages) {
            // Keep transcript (`text/plain`) and images (pure `image/*`) in separate
            // share rounds so targets that drop images on mixed `*/*` receive both.
            listOf(listOf(transcriptDeliveryFile)) + group(images, request.target.maxAttachments)
        } else {
            val files = buildList {
                if (transcriptDeliveryFile != null) add(transcriptDeliveryFile)
                addAll(images)
            }
            group(files, request.target.maxAttachments)
        }

        File(work, "src").deleteRecursively()
        return DeliveryPackage(
            workDirectory = work,
            format = format,
            shares = shares,
            prompt = request.prompt,
            omitted = leftImages + omitted,
            inlineText = inlineText,
            inlineFellBackToFile = fellBack,
        )
    }

    private fun merge(sources: List<Source>, renames: List<Map<String, String>>, zone: ZoneId): String {
        val bodies = sources.zip(renames).map { (source, renamed) ->
            renamed.entries.fold(source.body) { body, (old, new) -> body.replace("[图片] $old", "[图片] $new") }
        }
        // Only chat records carry times to interleave by; anything else
        // goes out in the order it was picked.
        return if (sources.all { it.isChat }) {
            TranscriptMerge.merge(bodies, zone)
        } else {
            bodies.joinToString("\n\n") { it.trim() }
        }
    }

    // Helpers

    /** Strict UTF-8, like Swift's `String(contentsOf:encoding: .utf8)`; null when unreadable. */
    private fun readUtf8(file: File): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(file.readBytes()))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun contentsEqual(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        a.inputStream().buffered().use { x ->
            b.inputStream().buffered().use { y ->
                while (true) {
                    val c = x.read()
                    if (c != y.read()) return false
                    if (c == -1) return true
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        return false
    }

    private fun extension(name: String): String =
        name.substringAfterLast('/').let { if ('.' in it) it.substringAfterLast('.') else "" }.lowercase(Locale.ROOT)

    /**
     * Whether [name] is an image by extension: the extensions macOS's UTType
     * says conform to `public.image`. Case-insensitive.
     */
    fun isImage(name: String): Boolean = extension(name) in IMAGE_EXTENSIONS

    /** The MIME type a file of this name is shared as. */
    fun mimeType(name: String): String {
        val ext = extension(name)
        MIME_TYPES[ext]?.let { return it }
        return if (ext in IMAGE_EXTENSIONS) "image/$ext" else "application/octet-stream"
    }

    /** `name.jpg`, then `name (2).jpg`, `name (3).jpg`… [used] gets the result. */
    fun uniqueName(name: String, used: MutableSet<String>): String {
        val dot = name.lastIndexOf('.')
        // Like NSString: no extension for a leading dot or a trailing one.
        val hasExt = dot > 0 && dot < name.length - 1
        val base = if (hasExt) name.substring(0, dot) else name
        val ext = if (hasExt) name.substring(dot + 1) else ""
        var candidate = name
        var index = 2
        while (candidate in used) {
            candidate = if (ext.isEmpty()) "$base ($index)" else "$base ($index).$ext"
            index++
        }
        used += candidate
        return candidate
    }

    /** Splits into groups of at most [max]. The transcript (first item) only goes in the first group either way. */
    fun <T> group(items: List<T>, max: Int?): List<List<T>> {
        if (max == null || max <= 0 || items.size <= max) return if (items.isEmpty()) emptyList() else listOf(items)
        return items.chunked(max)
    }

    private val IMAGE_EXTENSIONS: Set<String> = (
        "jpg jpeg jpe jfif png apng gif heic heics heif hif webp bmp dib tif tiff ico icns cur svg svgz " +
            "dng cr2 cr3 crw nef nrw arw srf sr2 orf raf rw2 rwl pef srw 3fr erf dcr mrw mos iiq fff raw " +
            "avif avci jxl psd psb tga exr hdr pict pct pic jp2 j2k jpf jpx pbm pgm ppm xbm sgi qtif ktx astc pvr"
        ).split(' ').filter { it.isNotEmpty() }.toSet()

    private val MIME_TYPES: Map<String, String> = mapOf(
        "zip" to "application/zip",
        "txt" to "text/plain",
        "md" to "text/markdown",
        "markdown" to "text/markdown",
        "pdf" to "application/pdf",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "jpe" to "image/jpeg",
        "jfif" to "image/jpeg",
        "png" to "image/png",
        "apng" to "image/apng",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "heic" to "image/heic",
        "heics" to "image/heic-sequence",
        "heif" to "image/heif",
        "hif" to "image/heif",
        "bmp" to "image/bmp",
        "dib" to "image/bmp",
        "tif" to "image/tiff",
        "tiff" to "image/tiff",
        "svg" to "image/svg+xml",
        "svgz" to "image/svg+xml",
        "ico" to "image/x-icon",
        "avif" to "image/avif",
        "jxl" to "image/jxl",
        "mp4" to "video/mp4",
    )
}
