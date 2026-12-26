package com.xiangming.wechatbridge.receive

/**
 * MIME → filename extension, for a shared file whose provider gave no name
 * (or a name without an extension). A small fixed table first so the result
 * does not depend on the device's `MimeTypeMap`; [platformLookup] fills in the rest.
 */
object MimeTypes {
    private val table = mapOf(
        "application/zip" to "zip",
        "application/x-zip-compressed" to "zip",
        "application/x-zip" to "zip",
        "text/plain" to "txt",
        "application/pdf" to "pdf",
        "image/jpeg" to "jpg",
        "image/png" to "png",
        "image/gif" to "gif",
        "image/webp" to "webp",
        "image/heic" to "heic",
        "image/heif" to "heif",
        "video/mp4" to "mp4",
        "video/quicktime" to "mov",
        "video/3gpp" to "3gp",
        "audio/mpeg" to "mp3",
        "audio/mp4" to "m4a",
        "application/msword" to "doc",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
        "text/markdown" to "md",
        "text/csv" to "csv",
        "application/json" to "json",
    )

    /** `application/octet-stream`, wildcards and unknown types give null: the bytes decide (see [sniff]). */
    fun extension(mimeType: String?, platformLookup: (String) -> String? = { null }): String? {
        val type = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return null
        if (type.isEmpty() || '*' in type || type == "application/octet-stream") return null
        return table[type] ?: platformLookup(type)?.takeIf { it.isNotEmpty() }
    }

    /** A wildcard type (image-any, any-any) from an intent says nothing about one item. */
    fun isConcrete(mimeType: String?): Boolean =
        !mimeType.isNullOrBlank() && '*' !in mimeType

    /**
     * An extension recognised from the first bytes, for a nameless
     * `application/octet-stream` (what WeChat often sends). Only ZIP matters:
     * it is what decides whether the batch is read as a chat export.
     */
    fun sniff(header: ByteArray, length: Int): String? {
        if (length >= 4 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte() &&
            header[2] == 3.toByte() && header[3] == 4.toByte()
        ) {
            return "zip"
        }
        return null
    }
}
