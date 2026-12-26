package com.xiangming.wechatbridge.receive

import com.xiangming.wechatbridge.core.inbox.LoadStrategy
import java.io.IOException
import java.io.InputStream

/**
 * One thing a share handed us, already lifted out of the [android.content.Intent].
 *
 * Kept free of `android.*` types so [UriImporter] runs in plain JVM unit tests;
 * the Android-backed [Stream] lives in [ContentStreamItem].
 */
sealed interface ShareItem {
    /** A file-like stream (`content://` from the sender, or a `file://` from an older app). */
    interface Stream : ShareItem {
        /** Best MIME type we know: the provider's own, else the intent's when it is concrete. */
        val mimeType: String?

        /** `content` reads through a provider; `file` was handed as a path. */
        val loadStrategy: LoadStrategy

        /** The provider's `OpenableColumns.DISPLAY_NAME` (or a `file://` path's last segment). */
        fun displayName(): String?

        /** Opens the bytes. Called at most once, inside the receiving Activity's lifetime. */
        @Throws(IOException::class)
        fun open(): InputStream
    }

    /** `EXTRA_TEXT` with no stream: saved as one `.txt` item. */
    data class Text(val text: String, val subject: String? = null) : ShareItem
}

/** Why a share was not saved. `:app` maps each case to a string (strings_receive.xml). */
sealed interface ReceiveFailure {
    /** Nothing usable in the intent (no stream, no text). */
    data object EmptyShare : ReceiveFailure

    /** More than [UriImporter.MAX_ITEMS] items; the whole share is refused, never truncated. */
    data class TooManyItems(val count: Int) : ReceiveFailure

    /** WeChat never exports an empty file; one arriving means the export failed upstream. */
    data class EmptyFile(val displayName: String) : ReceiveFailure

    /** The sender's URI could not be opened (no grant, revoked, or not a file we may read). */
    data object Unreadable : ReceiveFailure

    /** Our own storage failed (disk full, I/O error while copying or committing). */
    data object StorageFailed : ReceiveFailure
}
