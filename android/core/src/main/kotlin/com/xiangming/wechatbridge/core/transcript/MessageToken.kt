package com.xiangming.wechatbridge.core.transcript

import java.net.URI

/**
 * One line or group of lines of a message body, recognised by the placeholders
 * WeChat writes into `聊天记录.txt`. Anything unrecognised stays text: a placeholder
 * this code does not know yet must still be readable, never dropped.
 *
 * Port of `MessageToken` from `ios/App/Detail/MessageToken.swift`.
 */
sealed interface MessageToken {
    data class Text(val text: String) : MessageToken
    data class Image(val name: String) : MessageToken
    data class Video(val name: String) : MessageToken
    data class File(val name: String) : MessageToken
    data class Link(val title: String, val url: URI) : MessageToken {
        constructor(title: String, url: String) : this(title, URI(url))
        val urlString: String get() = url.toString()
    }
    data class Channels(val title: String, val url: URI) : MessageToken {
        constructor(title: String, url: String) : this(title, URI(url))
        val urlString: String get() = url.toString()
    }

    companion object {
        private val URL_REGEX = Regex("""https?://\S+""")

        /**
         * Tokenizes a message body into a list of [MessageToken]s.
         */
        fun tokenize(body: String): List<MessageToken> {
            val tokens = mutableListOf<MessageToken>()
            val pending = mutableListOf<String>()

            fun flush() {
                if (pending.isNotEmpty()) {
                    tokens.add(Text(pending.joinToString("\n")))
                    pending.clear()
                }
            }

            for (line in body.split("\n")) {
                val token = tokenFor(line)
                if (token != null) {
                    flush()
                    tokens.add(token)
                } else {
                    pending.add(line)
                }
            }
            flush()
            return tokens
        }

        private fun tokenFor(line: String): MessageToken? {
            val trimmed = line.trimWhitespace()
            rest(trimmed, "[图片]")?.let { return Image(it) }
            rest(trimmed, "[视频]")?.let { return Video(it) }
            rest(trimmed, "[文件]")?.let { return File(it) }
            rest(trimmed, "[链接]")?.let { r ->
                titleAndUrl(r)?.let { (title, url) -> return Link(title, url) }
            }
            rest(trimmed, "[视频号]")?.let { r ->
                titleAndUrl(r)?.let { (title, url) -> return Channels(title, url) }
            }
            return null
        }

        private fun rest(line: String, prefix: String): String? {
            val expectedPrefix = "$prefix "
            if (!line.startsWith(expectedPrefix)) return null
            val rest = line.substring(expectedPrefix.length).trimWhitespace()
            return rest.ifEmpty { null }
        }

        /**
         * The URL is the last whitespace-free run starting with http(s)://; the
         * title is whatever precedes it, which may itself contain spaces.
         */
        private fun titleAndUrl(text: String): Pair<String, URI>? {
            val match = URL_REGEX.findAll(text).lastOrNull() ?: return null
            val urlString = match.value
            val uri = try {
                val parsed = URI(urlString)
                if (parsed.scheme == null) null else parsed
            } catch (_: Exception) {
                null
            } ?: return null

            val rawTitle = text.substring(0, match.range.first).trimWhitespace()
            val host = uri.host?.takeIf { it.isNotEmpty() } ?: uri.toString()
            val title = if (rawTitle.isEmpty()) host else rawTitle
            return Pair(title, uri)
        }

        private fun String.trimWhitespace(): String =
            trim { Character.isWhitespace(it) || Character.isSpaceChar(it) }
    }
}
