package com.xiangming.wechatbridge.receive

import android.content.ClipData
import android.content.ClipDescription
import android.content.ContentResolver
import android.content.Context

/**
 * Turns what another app dragged into our window (multi-window / small
 * window) into the same [ShareItem]s a system share would give, so a drop
 * makes exactly the batch a share makes: `content://` / `file://` items are
 * files, a dragged web link or text goes through [ShareOrigins] (the
 * `share-origin.json` note, `public.url`).
 *
 * One drop is one batch, whatever it holds.
 */
object DropClips {
    /** MIME families a drop may carry for us to take it at all (ClipDescription is all we see before the drop). */
    private val ACCEPTED_PREFIXES = listOf("text/", "image/", "video/", "audio/", "application/")

    /**
     * Decided before the drop, from the description alone: anything with a
     * file, text or link type. An `intent`-only clip (a launcher shortcut) is refused.
     */
    fun accepts(mimeTypes: Collection<String>): Boolean = mimeTypes.any { raw ->
        val type = raw.lowercase()
        type != ClipDescription.MIMETYPE_TEXT_INTENT && ACCEPTED_PREFIXES.any { type.startsWith(it) }
    }

    fun items(context: Context, clip: ClipData): List<ShareItem> {
        val resolver = context.contentResolver
        val description = clip.description
        // The description's type speaks for one item only when the clip holds one and the type is concrete.
        val singleType = description?.takeIf { clip.itemCount == 1 && it.mimeTypeCount == 1 }
            ?.getMimeType(0)
            ?.takeIf { MimeTypes.isConcrete(it) && !it.startsWith("text/") }
        val streams = mutableListOf<ShareItem>()
        val texts = mutableListOf<ShareItem.Text>()
        val seenUris = mutableSetOf<String>()
        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i)
            val uri = item.uri
            val scheme = uri?.scheme?.lowercase()
            when {
                uri != null && (scheme == ContentResolver.SCHEME_CONTENT || scheme == ContentResolver.SCHEME_FILE) -> {
                    if (seenUris.add(uri.toString()) && ShareIntents.isAcceptable(context, uri)) {
                        streams += ContentStreamItem(resolver, uri, singleType)
                    }
                }
                // A link dragged out of a browser often arrives as a `text/uri-list` item.
                uri != null && ShareOrigins.isWeb(uri.toString()) -> texts += ShareItem.Text(uri.toString())
                else -> textOf(item)?.let { texts += ShareItem.Text(it) }
            }
        }
        return streams + texts
    }

    private fun textOf(item: ClipData.Item): String? {
        // An HTML item always carries its plain text too (ClipData requires it); that is what a share would send.
        return item.text?.toString()?.takeIf { it.isNotBlank() }
    }
}
