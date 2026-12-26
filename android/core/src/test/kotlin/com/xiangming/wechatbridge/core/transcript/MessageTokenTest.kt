package com.xiangming.wechatbridge.core.transcript

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.net.URI

class MessageTokenTest {

    // MARK: - Swift Ported Tests (MessageTokenTests.swift)

    @Test
    fun testPlainTextStaysOneToken() {
        assertEquals(
            listOf(MessageToken.Text("第一行\n第二行")),
            MessageToken.tokenize("第一行\n第二行"),
        )
    }

    @Test
    fun testMediaPlaceholders() {
        assertEquals(
            listOf(MessageToken.Image("微信图片_1.jpg")),
            MessageToken.tokenize("[图片] 微信图片_1.jpg"),
        )
        assertEquals(
            listOf(MessageToken.Video("录屏 1.mp4")),
            MessageToken.tokenize("[视频] 录屏 1.mp4"),
        )
        assertEquals(
            listOf(MessageToken.File("需求文档.pdf")),
            MessageToken.tokenize("[文件] 需求文档.pdf"),
        )
    }

    @Test
    fun testLinkTakesLastURLAndTitleWithSpaces() {
        val url = URI("https://mp.weixin.qq.com/s/abc123")
        assertEquals(
            listOf(MessageToken.Link(title = "发布 清单 模板", url = url)),
            MessageToken.tokenize("[链接] 发布 清单 模板 https://mp.weixin.qq.com/s/abc123"),
        )
    }

    @Test
    fun testChannels() {
        val url = URI("https://weixin.qq.com/sph/xyz789")
        assertEquals(
            listOf(MessageToken.Channels(title = "产品演示", url = url)),
            MessageToken.tokenize("[视频号] 产品演示 https://weixin.qq.com/sph/xyz789"),
        )
    }

    @Test
    fun testLinkWithoutURLStaysText() {
        assertEquals(
            listOf(MessageToken.Text("[链接] 没有地址")),
            MessageToken.tokenize("[链接] 没有地址"),
        )
    }

    @Test
    fun testUnknownBracketsAndEmojiStayText() {
        assertEquals(
            listOf(MessageToken.Text("[破涕为笑]")),
            MessageToken.tokenize("[破涕为笑]"),
        )
        assertEquals(
            listOf(MessageToken.Text("[语音] 3秒")),
            MessageToken.tokenize("[语音] 3秒"),
        )
        assertEquals(
            listOf(MessageToken.Text("[图片]")),
            MessageToken.tokenize("[图片]"),
        )
    }

    @Test
    fun testMixedLinesKeepOrder() {
        val tokens = MessageToken.tokenize("看这个\n[图片] a.png\n再说")
        assertEquals(
            listOf(
                MessageToken.Text("看这个"),
                MessageToken.Image("a.png"),
                MessageToken.Text("再说"),
            ),
            tokens,
        )
    }

    // MARK: - Additional Kotlin Unit Tests

    @Test
    fun testLinkWithoutTitleUsesHost() {
        val url = URI("https://mp.weixin.qq.com/s/abc123")
        assertEquals(
            listOf(MessageToken.Link(title = "mp.weixin.qq.com", url = url)),
            MessageToken.tokenize("[链接] https://mp.weixin.qq.com/s/abc123"),
        )
    }

    @Test
    fun testChannelsWithoutTitleUsesHost() {
        val url = URI("https://weixin.qq.com/sph/xyz789")
        assertEquals(
            listOf(MessageToken.Channels(title = "weixin.qq.com", url = url)),
            MessageToken.tokenize("[视频号] https://weixin.qq.com/sph/xyz789"),
        )
    }

    @Test
    fun testChannelsWithoutURLStaysText() {
        assertEquals(
            listOf(MessageToken.Text("[视频号] 没有地址")),
            MessageToken.tokenize("[视频号] 没有地址"),
        )
    }

    @Test
    fun testEmptyAndBlankRestStaysText() {
        assertEquals(
            listOf(MessageToken.Text("[图片]   ")),
            MessageToken.tokenize("[图片]   "),
        )
        assertEquals(
            listOf(MessageToken.Text("[视频]   ")),
            MessageToken.tokenize("[视频]   "),
        )
        assertEquals(
            listOf(MessageToken.Text("[文件]   ")),
            MessageToken.tokenize("[文件]   "),
        )
    }

    @Test
    fun testMultipleConsecutiveMediaTokens() {
        val body = "[图片] 1.jpg\n[视频] 2.mp4\n[文件] 3.pdf"
        assertEquals(
            listOf(
                MessageToken.Image("1.jpg"),
                MessageToken.Video("2.mp4"),
                MessageToken.File("3.pdf"),
            ),
            MessageToken.tokenize(body),
        )
    }

    @Test
    fun testConvenienceConstructors() {
        val link = MessageToken.Link("标题", "https://example.com/test")
        assertEquals("https://example.com/test", link.urlString)
        assertEquals(URI("https://example.com/test"), link.url)

        val channels = MessageToken.Channels("标题", "https://weixin.qq.com/sph/123")
        assertEquals("https://weixin.qq.com/sph/123", channels.urlString)
        assertEquals(URI("https://weixin.qq.com/sph/123"), channels.url)
    }
}
