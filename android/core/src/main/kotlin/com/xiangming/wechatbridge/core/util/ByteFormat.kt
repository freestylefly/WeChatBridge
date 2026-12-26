package com.xiangming.wechatbridge.core.util

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * 与 macOS `ByteCountFormatter`（`.file` 风格、`allowsNonnumericFormatting = false`）一致的字节数格式化。
 *
 * 规则（已在 macOS 上用 3300 多个数值（含各档边界与随机值）逐一核对）：
 * - 十进制 1000 进位；< 1000 显示 「N bytes」（1 为 「1 byte」）。
 * - KB 取 0 位小数，MB 取 1 位，GB 及以上取 2 位；half-up 舍入（先换算成 double 再取其最短十进制表示，与 ICU 一致），去掉末尾 0。
 * - 舍入后达到 1000 就进位到下一个单位（999,500 字节 → 「1 MB」）。
 * - 负数按 0 处理。
 *
 * 「byte/bytes」这个词随语言变化，由 [bytesLabel] 提供；KB/MB/… 是通用符号。
 */
object ByteFormat {
    private val UNITS = listOf("KB", "MB", "GB", "TB", "PB", "EB")

    fun string(
        byteCount: Long,
        locale: Locale = Locale.getDefault(),
        bytesLabel: (Long) -> String = ::defaultBytesLabel,
    ): String {
        val bytes = maxOf(0L, byteCount)
        if (bytes < 1000) return "$bytes ${bytesLabel(bytes)}"

        // macOS（ICU）先把字节数换算成 double，再按其最短十进制表示做 half-up 舍入——
        // 所以 9,994,999,999,999,999 字节（9.995 PB 的 double）会显示成 「10 PB」。
        var unit = 1
        while (true) {
            val digits = when (unit) {
                1 -> 0
                2 -> 1
                else -> 2
            }
            val scaled = bytes.toDouble() / Math.pow(1000.0, unit.toDouble())
            val rounded = BigDecimal(scaled.toString()).setScale(digits, RoundingMode.HALF_UP)
            if (rounded >= BigDecimal(1000) && unit < UNITS.size) {
                unit++
                continue
            }
            val format = DecimalFormat("0", DecimalFormatSymbols.getInstance(locale)).apply {
                maximumFractionDigits = digits
                minimumFractionDigits = 0
                roundingMode = RoundingMode.HALF_UP
                isGroupingUsed = false
            }
            return "${format.format(rounded)} ${UNITS[unit - 1]}"
        }
    }

    private fun defaultBytesLabel(count: Long): String = if (count == 1L) "byte" else "bytes"
}
