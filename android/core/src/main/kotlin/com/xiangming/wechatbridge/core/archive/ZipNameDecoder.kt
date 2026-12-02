package com.xiangming.wechatbridge.core.archive

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Decodes ZIP entry names without ever substituting `?` for bad bytes: a
 * lossy name would no longer match the media paths `聊天记录.txt` refers to.
 *
 * WeChat writes UTF-8 names but leaves general-purpose flag bit 11 clear, so
 * the flag cannot be trusted either way. Order:
 * 1. strict UTF-8;
 * 2. strict GBK, only when bit 11 is clear (an archiver that sets the flag
 *    promised UTF-8, so falling back would hide corruption);
 * 3. otherwise `null`, and the caller rejects the whole archive.
 */
object ZipNameDecoder {
    enum class Encoding { UTF8, GBK }

    data class Decoded(val name: String, val encoding: Encoding)

    private val GBK: Charset? = runCatching { Charset.forName("GBK") }.getOrNull()

    fun decode(raw: ByteArray, utf8Flag: Boolean): Decoded? {
        strict(Charsets.UTF_8, raw)?.let { return Decoded(it, Encoding.UTF8) }
        if (utf8Flag) return null
        val gbk = GBK ?: return null
        return strict(gbk, raw)?.let { Decoded(it, Encoding.GBK) }
    }

    /** Strict decoding of an entry body (used for `.txt` when names were GBK). */
    fun decodeText(raw: ByteArray, encoding: Encoding): String? = when (encoding) {
        Encoding.UTF8 -> strict(Charsets.UTF_8, raw)
        Encoding.GBK -> strict(Charsets.UTF_8, raw) ?: GBK?.let { strict(it, raw) }
    }

    private fun strict(charset: Charset, raw: ByteArray): String? = try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(raw))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }
}
