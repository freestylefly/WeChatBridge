package com.xiangming.wechatbridge.core.transcript

import com.xiangming.wechatbridge.core.WeChatReadException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle

/**
 * One message from WeChat's native `聊天记录.txt`. Port of
 * `WeChatTranscriptRecord` (macos/Sources/WeChatBridgeCore/WeChatForward.swift).
 *
 * The format is a sequence of blocks:
 * ```
 * ·<sender>
 * yyyy年M月d日 HH:mm
 * <body, possibly multiline>
 * ```
 */
data class TranscriptRecord(
    val sender: String,
    val date: Instant,
    val text: String,
) {
    companion object {
        private val HEADER = Regex("""(?m)^·([^\n]+)\n(\d{4}年\d{1,2}月\d{1,2}日 \d{2}:\d{2})\n""")
        private val FORMAT: DateTimeFormatter = DateTimeFormatter
            .ofPattern("uuuu年M月d日 HH:mm")
            .withResolverStyle(ResolverStyle.STRICT)

        /**
         * Parses a whole transcript. Throws [WeChatReadException] when the body
         * does not start with a record header or a timestamp is impossible —
         * the same fail-closed contract as Swift, so callers can treat a
         * future WeChat format as "plain text" instead of guessing.
         */
        @Throws(WeChatReadException::class)
        fun parse(body: String, zone: ZoneId = ZoneId.systemDefault()): List<TranscriptRecord> {
            val text = body.replace("\r\n", "\n").trim('﻿')
            val matches = HEADER.findAll(text).toList()
            if (matches.firstOrNull()?.range?.first != 0) throw WeChatReadException.invalid("no leading record header")
            return matches.mapIndexed { index, match ->
                val stamp = match.groupValues[2]
                val date = try {
                    LocalDateTime.parse(stamp, FORMAT).atZone(zone).toInstant()
                } catch (e: DateTimeParseException) {
                    throw WeChatReadException.invalid("bad timestamp", e)
                }
                val start = match.range.last + 1
                val end = if (index + 1 < matches.size) matches[index + 1].range.first else text.length
                TranscriptRecord(
                    sender = match.groupValues[1],
                    date = date,
                    text = text.substring(start, end).trimWhitespaceAndNewlines(),
                )
            }
        }

        /** Parses, returning null instead of throwing (Swift's `try?`). */
        fun parseOrNull(body: String, zone: ZoneId = ZoneId.systemDefault()): List<TranscriptRecord>? =
            try { parse(body, zone) } catch (_: WeChatReadException) { null }
    }
}

/**
 * Matches Foundation's `.whitespacesAndNewlines`, which (unlike Kotlin's
 * [String.trim]) also covers no-break spaces such as U+00A0 and U+3000.
 */
internal fun String.trimWhitespaceAndNewlines(): String =
    trim { Character.isWhitespace(it) || Character.isSpaceChar(it) || it == '\u0085' }
