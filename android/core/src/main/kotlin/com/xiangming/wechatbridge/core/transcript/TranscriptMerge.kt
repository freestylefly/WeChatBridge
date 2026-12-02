package com.xiangming.wechatbridge.core.transcript

import com.xiangming.wechatbridge.core.WeChatReadException
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Writes transcripts back in WeChat's own export format, so a merged
 * `聊天记录.txt` reads exactly like one WeChat produced — and parses with the
 * same [TranscriptRecord.parse] as the originals. Port of
 * `TranscriptMerge.swift` (ios/App/Deliver/TranscriptMerge.swift).
 */
object TranscriptMerge {
    private val FORMATTER: DateTimeFormatter = DateTimeFormatter
        .ofPattern("uuuu年M月d日 HH:mm", Locale.US)

    /**
     * Renders a list of [TranscriptRecord] into WeChat's native export format.
     */
    fun render(
        records: List<TranscriptRecord>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (records.isEmpty()) return ""
        return records.joinToString("\n") { record ->
            val formattedDate = FORMATTER.format(record.date.atZone(zone))
            "·${record.sender}\n$formattedDate\n${record.text}\n"
        }
    }

    /**
     * Merges multiple transcript bodies into a single WeChat-formatted string.
     * Records are sorted by time, stable for equal minutes, and duplicates
     * across bodies are deduplicated.
     */
    @Throws(WeChatReadException::class)
    fun merge(
        bodies: List<String>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = render(mergedRecords(bodies, zone), zone)

    @Throws(WeChatReadException::class)
    fun merge(
        vararg bodies: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = merge(bodies.toList(), zone)

    /**
     * Parses and merges transcript records from multiple export bodies.
     * Time order, stable for equal minutes (WeChat stamps to the minute, so
     * ties are common and their original order is the only order there is).
     * A record appearing in two exports — overlapping forwards of the same
     * chat — is kept once.
     */
    @Throws(WeChatReadException::class)
    fun mergedRecords(
        bodies: List<String>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<TranscriptRecord> {
        val all = bodies.flatMap { TranscriptRecord.parse(it, zone) }
        val seen = HashSet<String>()
        val unique = all.filter { record ->
            seen.add("${record.sender}\u0001${record.date.epochSecond}\u0001${record.text}")
        }
        return unique.mapIndexed { index, record ->
            IndexedRecord(index, record)
        }.sortedWith(
            compareBy({ it.record.date }, { it.index })
        ).map { it.record }
    }

    @Throws(WeChatReadException::class)
    fun mergedRecords(
        vararg bodies: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<TranscriptRecord> = mergedRecords(bodies.toList(), zone)

    private data class IndexedRecord(
        val index: Int,
        val record: TranscriptRecord,
    )
}
