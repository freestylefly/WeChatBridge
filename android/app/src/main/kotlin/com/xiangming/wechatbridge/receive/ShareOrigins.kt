package com.xiangming.wechatbridge.receive

import com.xiangming.wechatbridge.core.summary.PlainLinks
import com.xiangming.wechatbridge.core.summary.ShareOrigin
import com.xiangming.wechatbridge.core.util.DisplayName
import java.net.URI

/**
 * The iOS share extension's text/link handling (`ShareOrigin.make`,
 * `isWeb`, `noteFileName` and `loadOrigin`), for Android's `EXTRA_TEXT` /
 * `EXTRA_SUBJECT`. Lives in `:app` because `:core`'s [ShareOrigin] only reads
 * and writes the file.
 */
object ShareOrigins {
    /**
     * iOS `loadOrigin`: an Android share has no URL provider, so a text that
     * is nothing but one web link plays that part (Chrome sends the page's
     * link as `EXTRA_TEXT` and its title as `EXTRA_SUBJECT`); every other
     * text is a text, and the subject is the host's title.
     */
    fun from(texts: List<ShareItem.Text>): ShareOrigin? {
        if (texts.isEmpty()) return null
        var url: String? = null
        val values = mutableListOf<String>()
        for (item in texts) {
            val trimmed = item.text.trim()
            if (url == null && isSingleWebLink(trimmed)) url = trimmed else values += item.text
        }
        val title = texts.firstNotNullOfOrNull { it.subject?.takeIf { s -> s.isNotBlank() } }
        return make(url, title, values)
    }

    /**
     * iOS `ShareOrigin.make`: text that is only the link adds nothing; a link
     * buried in the text (抖音's 「复制打开抖音」 blurb) becomes the link.
     */
    fun make(url: String?, title: String?, texts: List<String>): ShareOrigin? {
        var link = url
        val parts = mutableListOf<String>()
        for (raw in texts) {
            val text = raw.trim()
            if (text.isEmpty() || text == link || text in parts) continue
            parts += text
        }
        if (link == null) link = parts.firstNotNullOfOrNull(::firstWebUrl)
        val trimmedTitle = title?.trim()
        // A host that sends the tweet as both the title and the text.
        parts.removeAll { it == trimmedTitle }
        val origin = ShareOrigin(
            url = link,
            title = trimmedTitle?.takeIf { it.isNotEmpty() },
            text = if (parts.isEmpty()) null else parts.joinToString("\n\n"),
        )
        return if (origin.isEmpty) null else origin
    }

    /** iOS `ShareOrigin.noteFileName`. */
    fun noteFileName(origin: ShareOrigin): String =
        DisplayName.sanitize("${origin.heading.replace("/", "-")}.txt", "txt")

    fun isWeb(url: String): Boolean {
        val scheme = runCatching { URI(url).scheme }.getOrNull() ?: url.substringBefore("://", "")
        return scheme.lowercase() in setOf("http", "https")
    }

    private fun isSingleWebLink(text: String): Boolean =
        text.isNotEmpty() && text.none { it.isWhitespace() } && PlainLinks.extract(text).singleOrNull() == text && isWeb(text)

    /** NSDataDetector's role; [PlainLinks] only finds links that carry their scheme. */
    private fun firstWebUrl(text: String): String? = PlainLinks.extract(text).firstOrNull(::isWeb)
}
