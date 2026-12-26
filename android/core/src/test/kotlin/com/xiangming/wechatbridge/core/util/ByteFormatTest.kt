package com.xiangming.wechatbridge.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Locale

class ByteFormatTest {
    /** 在 macOS 上用 `ByteCountFormatter(.file, allowsNonnumericFormatting = false)` 实测得到的输出。 */
    private val golden: List<Pair<Long, String>> = listOf(
        0L to "0 bytes",
        1L to "1 byte",
        2L to "2 bytes",
        16L to "16 bytes",
        999L to "999 bytes",
        1000L to "1 KB",
        1001L to "1 KB",
        1049L to "1 KB",
        1050L to "1 KB",
        1449L to "1 KB",
        1450L to "1 KB",
        1499L to "1 KB",
        1500L to "2 KB",
        1501L to "2 KB",
        1999L to "2 KB",
        2500L to "3 KB",
        9999L to "10 KB",
        10000L to "10 KB",
        12345L to "12 KB",
        99499L to "99 KB",
        99500L to "100 KB",
        99999L to "100 KB",
        100000L to "100 KB",
        999499L to "999 KB",
        999500L to "1 MB",
        999999L to "1 MB",
        1000000L to "1 MB",
        1049999L to "1 MB",
        1050000L to "1.1 MB",
        1250000L to "1.3 MB",
        1350000L to "1.4 MB",
        1500000L to "1.5 MB",
        12345678L to "12.3 MB",
        99949999L to "99.9 MB",
        99950000L to "100 MB",
        100000000L to "100 MB",
        999999999L to "1 GB",
        1000000000L to "1 GB",
        1005000000L to "1.01 GB",
        1015000000L to "1.02 GB",
        1250000000L to "1.25 GB",
        1500000000L to "1.5 GB",
        1999999999L to "2 GB",
        12345678901L to "12.35 GB",
        99999999999L to "100 GB",
        100000000000L to "100 GB",
        999999999999L to "1 TB",
        1000000000000L to "1 TB",
        1234567890123L to "1.23 TB",
        1000000000000000L to "1 PB",
        1500000000000000L to "1.5 PB",
        1000000000000000000L to "1 EB",
        Long.MAX_VALUE to "9.22 EB",
        0L to "0 bytes",
    )

    @Test
    fun matchesByteCountFormatterOnCommonValues() {
        for ((bytes, expected) in golden) {
            assertEquals(expected, ByteFormat.string(bytes, Locale.US), "bytes=$bytes")
        }
    }

    @Test
    fun roundsLikeICUThroughDouble() {
        // 精确十进制是 9.994999… PB，但 macOS 先转 double（9.995）再舍入，得到 「10 PB」。
        assertEquals("10 PB", ByteFormat.string(9_994_999_999_999_999, Locale.US))
        assertEquals("1.3 MB", ByteFormat.string(1_250_000, Locale.US))
        assertEquals("1.2 MB", ByteFormat.string(1_249_999, Locale.US))
    }

    @Test
    fun negativeCountsAreTreatedAsZero() {
        assertEquals("0 bytes", ByteFormat.string(-5, Locale.US))
        assertEquals("0 bytes", ByteFormat.string(Long.MIN_VALUE, Locale.US))
    }

    @Test
    fun decimalSeparatorFollowsTheLocale() {
        assertEquals("1,5 MB", ByteFormat.string(1_500_000, Locale.GERMANY))
        assertEquals("1.5 MB", ByteFormat.string(1_500_000, Locale.US))
    }

    @Test
    fun bytesWordCanBeLocalised() {
        assertEquals("16 字节", ByteFormat.string(16, Locale.CHINA) { "字节" })
        assertEquals("16 KB", ByteFormat.string(16_000, Locale.CHINA) { "字节" })
    }
}
