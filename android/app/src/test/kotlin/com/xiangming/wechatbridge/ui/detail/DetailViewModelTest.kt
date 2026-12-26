package com.xiangming.wechatbridge.ui.detail

import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.core.inbox.LoadStrategy
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.core.summary.ShareOrigin
import com.xiangming.wechatbridge.data.RelayStore
import com.xiangming.wechatbridge.receive.ImportOutcome
import com.xiangming.wechatbridge.receive.ShareItem
import com.xiangming.wechatbridge.receive.UriImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.time.ZoneId
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DetailViewModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var inbox: Inbox
    private val shanghai = ZoneId.of("Asia/Shanghai")

    // 不碰真实图片解码：固定回一个尺寸，测试只关心图片挂在哪条消息下。
    // 时区用系统默认：解析聊天时间和显示分组本来就是同一个时区。
    private val loader = DetailLoader(imageBounds = { 400 to 300 })

    @Before
    fun setUp() {
        inbox = Inbox(File(temp.root, "files/inbox"))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // MARK: 聊天记录（group-a.zip）

    @Test
    fun groupAMessageCountMatchesFixture() = runTest {
        val expected = WeChatArchive.transcript(fixture("group-a.zip"), shanghai)!!.records!!.size
        val chat = loadChat(importZip(fixture("group-a.zip")))
        assertEquals(expected, chat.messageCount)
        assertEquals(8, chat.messageCount)
        assertEquals(expected, chat.items.filterIsInstance<ChatItem.Message>().size)
    }

    @Test
    fun imageSitsUnderItsOwnMessage() = runTest {
        val chat = loadChat(importZip(fixture("group-a.zip")))
        val messages = chat.items.filterIsInstance<ChatItem.Message>()

        val withImage = messages.filter { m -> m.tokens.any { it is BubbleToken.Image } }
        assertEquals(listOf(1), withImage.map { it.index })
        val message = withImage.single()
        assertEquals("乙", message.sender)
        val image = message.tokens.single() as BubbleToken.Image
        assertEquals("微信图片_20261020_1.png", image.name)
        val file = image.file!!
        assertTrue(file.isFile)
        assertEquals(0x89.toByte(), file.readBytes()[0])
        assertEquals(400, image.widthPx)
        assertEquals(300, image.heightPx)
    }

    @Test
    fun otherPlaceholdersBecomeTheirOwnCards() = runTest {
        val chat = loadChat(importZip(fixture("group-a.zip")))
        val messages = chat.items.filterIsInstance<ChatItem.Message>()

        assertEquals(listOf<BubbleToken>(BubbleToken.Text("早上好，今天讨论发布计划")), messages[0].tokens)
        assertEquals(
            BubbleToken.Link("发布清单模板", "https://mp.weixin.qq.com/s/abc123", "mp.weixin.qq.com"),
            messages[2].tokens.single(),
        )
        assertEquals(
            BubbleToken.Channels("产品演示", "https://weixin.qq.com/sph/xyz789"),
            messages[3].tokens.single(),
        )
        val video = messages[4].tokens.single() as BubbleToken.Video
        assertEquals("录屏_1.mp4", video.name)
        assertTrue(video.file!!.isFile)
        val attachment = messages[5].tokens.single() as BubbleToken.Attachment
        assertEquals("需求文档.pdf", attachment.name)
        assertEquals("%PDF-1.4\n%%EOF\n", attachment.file!!.readText())
        assertEquals(listOf<BubbleToken>(BubbleToken.Text("第一行\n第二行")), messages[6].tokens)
    }

    @Test
    fun unknownPlaceholderIsShownAsWritten() = runTest {
        val chat = loadChat(importZip(fixture("group-a.zip")))
        val last = chat.items.filterIsInstance<ChatItem.Message>().last()
        assertEquals(listOf<BubbleToken>(BubbleToken.Text("[破涕为笑]")), last.tokens)
    }

    @Test
    fun dateDividerOpensTheDayAndSenderRepeatsOnlyWhenItChanges() = runTest {
        val chat = loadChat(importZip(fixture("group-a.zip")))
        assertTrue(chat.items.first() is ChatItem.DateDivider)
        assertEquals(1, chat.items.count { it is ChatItem.DateDivider })
        val messages = chat.items.filterIsInstance<ChatItem.Message>()
        // 甲 乙 丙 甲 乙 丙 甲 乙：相邻发送者都不同，每条都显示名字。
        assertTrue(messages.all { it.showsSender })
        assertEquals("09:00", messages[0].time.toString())
        assertEquals(chat.items.map { it.key }.toSet().size, chat.items.size)
    }

    @Test
    fun consecutiveMessagesFromOneSenderShareTheirHeader() = runTest {
        val body = buildString {
            append("·甲\n2026年10月20日 09:00\n一\n\n·甲\n2026年10月20日 09:01\n二\n\n")
            append("·甲\n2026年10月21日 09:02\n三\n")
        }
        val chat = loadChat(importZip(zipBytes("聊天记录.txt" to body.toByteArray())))
        val shown = chat.items.filterIsInstance<ChatItem.Message>().map { it.showsSender }
        // 同一天同一发送者：第二条不重复；换了一天要重新显示。
        assertEquals(listOf(true, false, true), shown)
        assertEquals(2, chat.items.count { it is ChatItem.DateDivider })
    }

    @Test
    fun thousandMessagesAreFlatItemsWithUniqueKeys() = runTest {
        val body = buildString {
            for (i in 0 until 1000) {
                val minute = i % 60
                val hour = 8 + (i / 60) % 10
                append("·${if (i % 2 == 0) "甲" else "乙"}\n2026年10月20日 %02d:%02d\n第 %d 条\n\n".format(hour, minute, i))
            }
        }
        val chat = loadChat(importZip(zipBytes("聊天记录.txt" to body.toByteArray())))
        assertEquals(1000, chat.messageCount)
        assertEquals(chat.items.size, chat.items.map { it.key }.toSet().size)
    }

    // MARK: 其它形态

    @Test
    fun nonChatTextArchiveShowsFullText() = runTest {
        val expected = WeChatArchive.transcript(fixture("not-wechat.zip"))!!.body
        val content = loadContent(importZip(fixture("not-wechat.zip")))
        assertEquals(DetailContent.PlainText(expected), content)
    }

    @Test
    fun filesOnlyBatchListsItsFiles() = runTest {
        val content = loadContent(importZip(fixture("files-only.zip")))
        content as DetailContent.Files
        assertEquals(1, content.files.size)
        assertEquals("聊天记录.zip", content.files.single().name)
        assertNull(content.error)
    }

    @Test
    fun sharedLinkShowsUrlAndFullText() = runTest {
        val importer = UriImporter(inbox, buildVersion = "1", zone = shanghai)
        val saved = importer.importBlocking(
            listOf(ShareItem.Text("https://example.com/a?b=1\n这是一段分享时附带的完整文字\n第二行", subject = "示例标题")),
            collect = false,
        ) as ImportOutcome.Saved
        // UriImporter 和 iOS 分享扩展一样写 share-origin.json，批次因此是链接批次。
        val entry = entry(saved.batchId)
        assertEquals(RelaySummary.Kind.LINK, entry.summary!!.kind)

        val content = loader.load(entry) as DetailContent.Link
        assertEquals("https://example.com/a?b=1", content.url)
        assertTrue(content.text!!.contains("这是一段分享时附带的完整文字"))
        assertTrue(content.text.contains("第二行"))
        assertEquals("示例标题", content.title)
        // 便签是 public.url，照 iOS RelayDetailView 不算附件。
        assertEquals(0, content.files.size)
    }

    @Test
    fun sharedTextNoteShowsFullText() = runTest {
        val importer = UriImporter(inbox, buildVersion = "1", zone = shanghai)
        val saved = importer.importBlocking(
            listOf(ShareItem.Text("第一行标题\n第二行 https://example.com")),
            collect = false,
        ) as ImportOutcome.Saved
        // 正文里带 http(s) 链接，按 iOS ShareOrigin.make 记为链接批次，全文仍在。
        val content = loader.load(entry(saved.batchId)) as DetailContent.Link
        assertEquals("https://example.com", content.url)
        val shown = listOfNotNull(content.title, content.text).joinToString("\n")
        assertTrue(shown.contains("第一行标题"))
        assertTrue(shown.contains("第二行"))
    }

    // MARK: ViewModel

    @Test
    fun viewModelLoadsTheBatchOnceAndPublishesItsTitle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val id = importZip(fixture("group-a.zip"))
        val store = store()
        store.reload()
        advanceUntilIdle()

        val viewModel = DetailViewModel(id.toString(), store.entries, loader, ioDispatcher = dispatcher)
        assertTrue(viewModel.state.value.content is DetailContent.Loading)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(store.entry(id)!!.summary!!.title, state.title)
        val chat = state.content as DetailContent.Chat
        assertEquals(8, chat.messageCount)

        // 摘要等后续刷新不会让详情重新加载。
        store.reload()
        advanceUntilIdle()
        assertTrue(viewModel.state.value.content === chat)
    }

    @Test
    fun missingBatchShowsDeletedAfterAGraceDelay() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val store = store()
        store.reload()
        advanceUntilIdle()

        val viewModel = DetailViewModel(UUID.randomUUID().toString(), store.entries, loader, ioDispatcher = dispatcher)
        advanceTimeBy(DetailViewModel.MISSING_GRACE_MILLIS - 1)
        assertTrue(viewModel.state.value.content is DetailContent.Loading)
        advanceUntilIdle()
        assertEquals(DetailContent.Missing, viewModel.state.value.content)
    }

    @Test
    fun malformedBatchIdIsMissingNotACrash() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val store = store()
        store.reload()
        val viewModel = DetailViewModel("not-a-uuid", store.entries, loader, ioDispatcher = dispatcher)
        advanceUntilIdle()
        assertEquals(DetailContent.Missing, viewModel.state.value.content)
    }

    // MARK: 链接与尺寸

    @Test
    fun onlyHttpAndHttpsLinksAreOpenable() {
        assertTrue(DetailLinks.isOpenableUrl("https://example.com/a"))
        assertTrue(DetailLinks.isOpenableUrl("http://example.com"))
        assertTrue(DetailLinks.isOpenableUrl("HTTPS://example.com"))
        assertFalse(DetailLinks.isOpenableUrl("javascript:alert(1)"))
        assertFalse(DetailLinks.isOpenableUrl("file:///etc/passwd"))
        assertFalse(DetailLinks.isOpenableUrl("intent://scan/#Intent;scheme=zxing;end"))
        assertFalse(DetailLinks.isOpenableUrl("content://com.example/x"))
        assertFalse(DetailLinks.isOpenableUrl("weixin://dl/chat"))
        assertFalse(DetailLinks.isOpenableUrl("https://"))
        assertFalse(DetailLinks.isOpenableUrl("example.com"))
        assertFalse(DetailLinks.isOpenableUrl(""))
    }

    @Test
    fun linkRangesFindOnlyHttpLinksInText() {
        val text = "看 https://a.com/x?y=1，和 http://b.org。还有 weixin://x"
        val found = DetailLinks.linkRanges(text).map { text.substring(it.first, it.last + 1) }
        assertEquals(listOf("https://a.com/x?y=1", "http://b.org"), found)
    }

    @Test
    fun displaySizeFitsTheBoxAndNeverUpscales() {
        // density 1：像素即 dp。
        assertEquals(64f to 64f, displaySizeDp(0, 0, 1f))
        assertEquals(100f to 100f, displaySizeDp(100, 100, 1f))
        val (w, h) = displaySizeDp(1100, 1300, 1f)
        assertEquals(220f, w, 0.01f)
        assertEquals(260f, h, 0.01f)
        // 高密度屏：320px 宽在 2× 下是 160dp。
        assertEquals(160f, displaySizeDp(320, 160, 2f).first, 0.01f)
        // 细长图至少保留 64dp 的可点击底。
        assertTrue(displaySizeDp(1000, 10, 1f).second >= 64f)
    }

    // MARK: helpers

    private fun TestScope.store(): RelayStore = RelayStore(
        inbox = inbox,
        relayFilesRoot = File(temp.root, "cache/Relay"),
        deliveriesDirectory = File(temp.root, "cache/deliveries"),
        scope = this,
        ioDispatcher = StandardTestDispatcher(testScheduler),
    )

    private fun importZip(file: File): UUID = importZip(file.readBytes())

    private fun importZip(bytes: ByteArray): UUID {
        val importer = UriImporter(inbox, buildVersion = "1", zone = shanghai)
        val outcome = importer.importBlocking(listOf(ZipStream(bytes)), collect = false) as ImportOutcome.Saved
        return outcome.batchId
    }

    private suspend fun TestScope.entry(id: UUID): com.xiangming.wechatbridge.data.RelayEntry {
        val store = store()
        store.reload()
        advanceUntilIdle()
        return store.entry(id)!!
    }

    private suspend fun TestScope.loadContent(id: UUID): DetailContent = loader.load(entry(id))

    private suspend fun TestScope.loadChat(id: UUID): DetailContent.Chat = loadContent(id) as DetailContent.Chat

    private fun zipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out, Charsets.UTF_8).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private class ZipStream(private val bytes: ByteArray) : ShareItem.Stream {
        override val mimeType: String = "application/zip"
        override val loadStrategy: LoadStrategy = LoadStrategy.FILE_REPRESENTATION
        override fun displayName(): String = "聊天记录.zip"
        override fun open(): InputStream = ByteArrayInputStream(bytes)
    }

    private fun fixture(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "ios/Tests/Fixtures/$name")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("fixture $name not found above ${File("").absolutePath}")
    }
}
