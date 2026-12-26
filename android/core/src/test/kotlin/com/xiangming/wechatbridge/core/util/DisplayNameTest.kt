package com.xiangming.wechatbridge.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DisplayNameTest {
    @Test
    fun keepsAnOrdinaryChineseName() {
        assertEquals("聊天记录 2026.zip", DisplayName.sanitize("聊天记录 2026.zip"))
    }

    @Test
    fun takesOnlyTheLastPathComponent() {
        assertEquals("passwd", DisplayName.sanitize("../../etc/passwd"))
        assertEquals("聊天.zip", DisplayName.sanitize("/tmp/聊天.zip"))
    }

    @Test
    fun replacesColonWhichFinderRendersAsASeparator() {
        assertEquals("2026-09-05.zip", DisplayName.sanitize("2026:09:05.zip"))
    }

    @Test
    fun stripsControlCharacters() {
        assertEquals("chat log.zip", DisplayName.sanitize("chat\nlog.zip"))
    }

    @Test
    fun fallsBackForNamesThatAreNotUsableFilenames() {
        for (raw in listOf("", " ", ".", "..", null)) {
            val sanitized = DisplayName.sanitize(raw)
            assertTrue(sanitized.startsWith(DisplayName.FALLBACK_BASE_NAME), "unexpected: $sanitized")
        }
    }

    @Test
    fun doesNotProduceAHiddenFile() {
        assertFalse(DisplayName.sanitize(".zshrc").startsWith("."))
    }

    @Test
    fun addsTheFallbackExtensionOnlyWhenThereIsNone() {
        assertEquals("聊天记录.zip", DisplayName.sanitize("聊天记录", fallbackExtension = "zip"))
        assertEquals("聊天记录.txt", DisplayName.sanitize("聊天记录.txt", fallbackExtension = "zip"))
    }

    @Test
    fun truncationKeepsTheExtension() {
        val long = "记".repeat(300) + ".zip"
        val sanitized = DisplayName.sanitize(long)
        assertTrue(sanitized.endsWith(".zip"))
        assertTrue(sanitized.toByteArray(Charsets.UTF_8).size <= 200)
        // 文件名必须仍是文件名：APFS / ext4 拒绝超过 255 字节的名字，扩展名是文件能被打开的关键。
        assertTrue(sanitized.startsWith("记"))
    }

    @Test
    fun subfolderPathKeepsEveryLevelOfTheHierarchy() {
        // 这个方法存在的理由：sanitize 会把值折叠成最后一级，悄悄丢掉前面的层级。
        assertEquals("参考/微信流", DisplayName.subfolderPath("参考/微信流"))
        // 空层级被折叠。
        assertEquals("a/b", DisplayName.subfolderPath("a//b"))
        assertEquals("a/b", DisplayName.subfolderPath("/a/b/"))
        // 每一级各自净化。
        assertEquals("a-b/c", DisplayName.subfolderPath("a:b/c"))
        // 没有可用输入就没有文件夹。
        assertEquals("", DisplayName.subfolderPath(""))
        assertEquals("", DisplayName.subfolderPath(null))
        // 单层行为与之前完全一致。
        assertEquals("微信流", DisplayName.subfolderPath("微信流"))
    }

    // ---- Kotlin 侧补充 ----

    @Test
    fun trailingSlashAndBareSlashAreHandledLikeNSString() {
        assertEquals("b", DisplayName.sanitize("a/b/"))
        assertEquals("-", DisplayName.sanitize("/"))
    }

    @Test
    fun trimsSurroundingWhitespaceAndNul() {
        assertEquals("a.zip", DisplayName.sanitize("  a.zip \t"))
        assertEquals("a-b.zip", DisplayName.sanitize("a\u0000b.zip"))
    }

    @Test
    fun hiddenNameGetsTheFallbackPrefixAndKeepsItsExtension() {
        assertEquals("共享文件.zshrc", DisplayName.sanitize(".zshrc"))
        assertEquals("共享文件.zip", DisplayName.sanitize("", fallbackExtension = "zip"))
    }

    @Test
    fun truncationNeverSplitsAGraphemeCluster() {
        // 家庭 emoji 是 7 个 UTF-16 码元 / 25 字节的单个字素簇。
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
        val sanitized = DisplayName.sanitize(family.repeat(20) + ".zip")
        assertTrue(sanitized.endsWith(".zip"))
        assertTrue(sanitized.toByteArray(Charsets.UTF_8).size <= 200)
        assertEquals(0, (sanitized.removeSuffix(".zip").length) % family.length)
    }

    @Test
    fun extensionlessLongNameIsTruncatedWithinTheLimit() {
        val sanitized = DisplayName.sanitize("a".repeat(500))
        assertEquals(200, sanitized.toByteArray(Charsets.UTF_8).size)
    }
}
