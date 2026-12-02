package com.xiangming.wechatbridge.core.deliver

import com.xiangming.wechatbridge.core.inbox.ReadyBatch
import java.io.File
import java.time.ZoneId

/** What to plan: one batch, or several for a merged delivery. */
data class DeliveryRequest(
    val batches: List<ReadyBatch>,
    val target: TargetProfile,
    val prompt: String?,
    /** The route to build; usually the [FormatSelection] choice. Defaults to the target's own. */
    val format: DeliveryFormat = target.format,
    /** Zone the transcript times are read and merged in. */
    val zone: ZoneId = ZoneId.systemDefault(),
)

/** One file to hand over, with the MIME type :app gives its content URI. */
data class DeliveryFile(val file: File, val mimeType: String) {
    val name: String get() = file.name
}

/**
 * The files one delivery hands over, already grouped. Pure data: :app turns
 * each group into one share Intent (FileProvider URIs, ClipData, grants).
 */
data class DeliveryPackage(
    /** The directory the caller passed; everything in [shares] lives below it. */
    val workDirectory: File,
    /** The route that was built. */
    val format: DeliveryFormat,
    /**
     * One share Intent per group; the transcript, when it goes as a file, is
     * always first in the first. Empty for inline text without images.
     */
    val shares: List<List<DeliveryFile>>,
    val prompt: String?,
    /** File names this route leaves out (videos, documents…), for the preview. */
    val omitted: List<String>,
    /**
     * [DeliveryFormat.INLINE_TEXT] only: the transcript for `EXTRA_TEXT`,
     * sent with the first group (or alone when there are no images). Null on
     * every other route, and when the text was too large and went as a file.
     */
    val inlineText: String? = null,
    /** [DeliveryFormat.INLINE_TEXT] asked for, but the text exceeded [DeliveryPlanner.INLINE_TEXT_LIMIT]. */
    val inlineFellBackToFile: Boolean = false,
) {
    val fileCount: Int get() = shares.sumOf { it.size }

    /** The `type` for the Intent that sends [group] (plan §3.5). */
    fun mimeType(group: List<DeliveryFile>): String = commonMimeType(group.map { it.mimeType })

    /**
     * Just the transcript (the Swift `transcriptOnly()`): everything else it
     * would have carried moves to [omitted]. Unchanged for the ZIP route,
     * which has no transcript of its own.
     */
    fun transcriptOnly(): DeliveryPackage {
        if (format == DeliveryFormat.ARCHIVE) return this
        if (inlineText != null) {
            return copy(shares = emptyList(), omitted = shares.flatten().map { it.name } + omitted)
        }
        val transcript = shares.firstOrNull()?.firstOrNull() ?: return this
        val rest = shares.flatten().drop(1).map { it.name }
        return copy(shares = listOf(listOf(transcript)), omitted = rest + omitted)
    }

    companion object {
        /** One type → itself; all images → `image/<asterisk>`; anything else mixed → `<asterisk>/<asterisk>`. */
        fun commonMimeType(types: List<String>): String = when {
            types.isEmpty() -> "*/*"
            types.distinct().size == 1 -> types.first()
            types.all { it.startsWith("image/") } -> "image/*"
            else -> "*/*"
        }
    }
}

/** Why a plan could not be made. :app maps [reason] to its own wording. */
class DeliveryPlanException(val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    enum class Reason {
        /** A batch has no readable text; the caller can offer the original files instead. */
        NO_ARCHIVE,

        /** The format is not sent through a share Intent (Obsidian, folder). */
        UNSUPPORTED_FORMAT,
    }
}
