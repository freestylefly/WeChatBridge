package com.xiangming.wechatbridge.core.summary

import kotlinx.serialization.Serializable
import java.io.File

/**
 * A link or text shared into the bridge (stored as share-origin.json).
 */
@Serializable
data class ShareOrigin(
    val url: String? = null,
    val title: String? = null,
    val text: String? = null,
) {
    val isEmpty: Boolean get() = url == null && text.isNullOrEmpty()

    val heading: String
        get() {
            val trimmedTitle = title?.trim()
            if (!trimmedTitle.isNullOrEmpty()) return trimmedTitle.take(60)
            val firstLine = text?.lineSequence()?.firstOrNull()?.trim()
            if (!firstLine.isNullOrEmpty()) return firstLine.take(40)
            return url?.let { ShareSource.displayHost(it) } ?: "分享的文字"
        }

    val note: String
        get() {
            val lines = mutableListOf<String>()
            if (!title.isNullOrEmpty()) lines.add(title)
            if (!url.isNullOrEmpty()) lines.add(url)
            if (!text.isNullOrEmpty()) {
                if (lines.isNotEmpty()) lines.add("")
                lines.add(text)
            }
            return lines.joinToString("\n") + "\n"
        }

    fun write(directory: File) {
        val file = File(directory, FILE_NAME)
        file.parentFile?.mkdirs()
        file.writeText(summaryJson.encodeToString(serializer(), this), Charsets.UTF_8)
    }

    companion object {
        const val FILE_NAME = "share-origin.json"
        const val NOTE_CONTENT_TYPE = "public.url"

        fun read(directory: File): ShareOrigin? {
            val file = File(directory, FILE_NAME)
            if (!file.exists()) return null
            return try {
                summaryJson.decodeFromString(serializer(), file.readText(Charsets.UTF_8))
            } catch (_: Exception) {
                null
            }
        }
    }
}
