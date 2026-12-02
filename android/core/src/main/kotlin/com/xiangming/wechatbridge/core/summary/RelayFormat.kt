package com.xiangming.wechatbridge.core.summary

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Dates and date ranges formatted for relay cards.
 */
object RelayFormat {
    private val dayFormatter = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.SIMPLIFIED_CHINESE)
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.SIMPLIFIED_CHINESE)

    /**
     * `10月20日 09:00–09:07`; both ends dated when the range crosses a day.
     */
    fun range(start: Instant?, end: Instant?, zoneId: ZoneId = ZoneId.systemDefault()): String? {
        if (start == null) return null
        val startZdt = start.atZone(zoneId)
        if (end == null || end == start) {
            return dayFormatter.format(startZdt)
        }
        val endZdt = end.atZone(zoneId)
        val sameDay = startZdt.toLocalDate() == endZdt.toLocalDate()
        val tail = if (sameDay) timeFormatter.format(endZdt) else dayFormatter.format(endZdt)
        return "${dayFormatter.format(startZdt)}–$tail"
    }

    /**
     * `10月24日 00:19`.
     */
    fun day(date: Instant, zoneId: ZoneId = ZoneId.systemDefault()): String {
        return dayFormatter.format(date.atZone(zoneId))
    }
}
