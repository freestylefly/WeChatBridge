package com.xiangming.wechatbridge.receive

import com.xiangming.wechatbridge.core.inbox.BatchManifest
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.core.inbox.InboxReader
import com.xiangming.wechatbridge.core.inbox.LoadStrategy
import com.xiangming.wechatbridge.core.inbox.ShareAction
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.core.summary.ShareOrigin
import com.xiangming.wechatbridge.core.summary.ShareSource
import com.xiangming.wechatbridge.core.util.ImportDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class UriImporterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var inbox: Inbox
    private lateinit var importer: UriImporter

    @Before
    fun setUp() {
        inbox = Inbox(File(temp.root, "inbox"))
        importer = UriImporter(inbox, buildVersion = "1", zone = ZoneId.of("Asia/Shanghai"))
    }

    // MARK: the four acceptance inputs (android-plan §5.3 A1.10)

    @Test
    fun singleZipIsCommittedWithItsNameAndChatSummary() {
        val outcome = importer.importBlocking(listOf(fixtureItem("group-a.zip", name = "聊天记录.zip")), collect = false)

        val saved = outcome as ImportOutcome.Saved
        assertEquals(listOf("聊天记录.zip"), saved.items.map { it.displayName })
        assertEquals(fixture("group-a.zip").length(), saved.items.single().byteCount)
        assertEquals(LoadStrategy.FILE_REPRESENTATION, saved.items.single().loadStrategy)
        assertEquals("application/zip", saved.items.single().contentType)
        assertTrue(saved.directory.parentFile == inbox.ready)
        assertTrue(File(saved.directory, saved.items.single().relativePath).isFile)
        assertNoStaging()

        val archive = saved.archives.single()
        assertTrue(archive.isWeChatFormat)
        assertTrue(archive.messageCount!! > 0)
        assertEquals(archive.messageCount, saved.records.size)

        val manifest = BatchManifest.decode(File(saved.directory, "manifest.json").readBytes())
        assertEquals(saved.batchId, manifest.batchId)
        assertEquals(ShareAction.COLLECT, manifest.action)
        assertFalse(CollectMarker.isMarked(saved.directory))

        val state = ReceiptUiState.from(outcome, collect = false) as ReceiptUiState.Saved
        assertEquals(archive.messageCount, state.messageCount)
        assertTrue(state.isWeChatFormat)
        assertFalse(state.hasNonWeChatArchive)
        assertNotNull(state.first)
        assertNotNull(state.last)
        assertTrue(!state.first!!.date.isAfter(state.last!!.date))
    }

    @Test
    fun threeZipsLandInOneBatchInOrder() {
        val names = listOf("group-a.zip", "group-a-later.zip", "interleave.zip")
        val outcome = importer.importBlocking(names.map { fixtureItem(it, name = it) }, collect = false)

        val saved = outcome as ImportOutcome.Saved
        assertEquals(names, saved.items.map { it.displayName })
        assertEquals(listOf(0, 1, 2), saved.items.map { it.attachmentIndex })
        assertEquals(1, inbox.ready.listFiles()!!.size)
        assertEquals(3, saved.archives.size)
        val state = ReceiptUiState.from(outcome, collect = false) as ReceiptUiState.Saved
        assertEquals(saved.archives.sumOf { it.messageCount ?: 0 }, state.messageCount)
        assertEquals(saved.records.sortedBy { it.date }, saved.records)
    }

    @Test
    fun emptyFileRefusesTheWholeShare() {
        val outcome = importer.importBlocking(
            listOf(fixtureItem("group-a.zip", name = "a.zip"), FakeStream(ByteArray(0), name = "空.zip", mimeType = "application/zip")),
            collect = false,
        )

        assertEquals(ReceiveFailure.EmptyFile("空.zip"), (outcome as ImportOutcome.Failed).failure)
        assertNoReady()
        assertNoStaging()
        val record = diagnostics().single()
        assertFalse(record.succeeded)
        assertEquals(2, record.attachments.size)
        assertEquals("empty file", record.attachments.last().failure)
    }

    @Test
    fun plainTextIsSavedAsATxtItem() {
        val outcome = importer.importBlocking(listOf(ShareItem.Text("第一行标题\n第二行内容", subject = null)), collect = false)

        val saved = outcome as ImportOutcome.Saved
        val item = saved.items.single()
        assertEquals("第一行标题.txt", item.displayName)
        assertEquals(ShareOrigin.NOTE_CONTENT_TYPE, item.contentType)
        assertEquals("第一行标题\n第二行内容\n", File(saved.directory, item.relativePath).readText())
        assertEquals(ShareOrigin(text = "第一行标题\n第二行内容"), ShareOrigin.read(saved.directory))
        assertTrue(saved.archives.isEmpty())
        val state = ReceiptUiState.from(outcome, collect = false) as ReceiptUiState.Saved
        assertNull(state.messageCount)
        assertFalse(state.isWeChatFormat)
    }

    // MARK: names

    @Test
    fun textSubjectBecomesTitleAndName() {
        val saved = importer.importBlocking(listOf(ShareItem.Text("正文", subject = "主题/一")), collect = false) as ImportOutcome.Saved
        val item = saved.items.single()
        assertEquals("主题-一.txt", item.displayName)
        assertEquals("主题/一\n\n正文\n", File(saved.directory, item.relativePath).readText())
    }

    // MARK: links (iOS ShareOrigin / share-origin.json)

    @Test
    fun linkInTextBecomesALinkCardFromItsApp() {
        val saved = importer.importBlocking(
            listOf(ShareItem.Text("标题\nhttps://x.com/someone/status/123")),
            collect = false,
        ) as ImportOutcome.Saved
        val origin = ShareOrigin.read(saved.directory)!!
        assertEquals("https://x.com/someone/status/123", origin.url)
        assertNull(origin.title)
        assertEquals("标题\nhttps://x.com/someone/status/123", origin.text)
        val item = saved.items.single()
        assertEquals("标题.txt", item.displayName)
        assertEquals(ShareOrigin.NOTE_CONTENT_TYPE, item.contentType)
        assertEquals("https://x.com/someone/status/123\n\n标题\nhttps://x.com/someone/status/123\n", File(saved.directory, item.relativePath).readText())

        val summary = RelaySummary.make(InboxReader(inbox).loadBatches().single())
        assertEquals(RelaySummary.Kind.LINK, summary.kind)
        assertEquals("X", summary.source)
        assertEquals("标题", summary.title)
        assertEquals("https://x.com/someone/status/123", summary.url)
        assertEquals(0, summary.mediaCount)
    }

    @Test
    fun browserLinkWithSubjectIsTheUrlAndTitle() {
        // Chrome: EXTRA_TEXT is the page link, EXTRA_SUBJECT the page title.
        val saved = importer.importBlocking(
            listOf(ShareItem.Text("https://www.bilibili.com/video/BV1", subject = "一个视频")),
            collect = false,
        ) as ImportOutcome.Saved
        assertEquals(ShareOrigin(url = "https://www.bilibili.com/video/BV1", title = "一个视频"), ShareOrigin.read(saved.directory))
        assertEquals("一个视频.txt", saved.items.single().displayName)
        assertEquals("一个视频\nhttps://www.bilibili.com/video/BV1\n", File(saved.directory, saved.items.single().relativePath).readText())
        val summary = RelaySummary.make(InboxReader(inbox).loadBatches().single())
        assertEquals(RelaySummary.Kind.LINK, summary.kind)
        assertEquals("哔哩哔哩", summary.source)
    }

    @Test
    fun plainTextWithoutLinkIsSourcedAsText() {
        importer.importBlocking(listOf(ShareItem.Text("只是一段话")), collect = false) as ImportOutcome.Saved
        val summary = RelaySummary.make(InboxReader(inbox).loadBatches().single())
        assertEquals(RelaySummary.Kind.LINK, summary.kind)
        assertNull(summary.url)
        assertEquals(ShareSource.TEXT, summary.source)
    }

    @Test
    fun shareOriginMakeFollowsIos() {
        // Text that is only the link adds nothing.
        assertEquals(ShareOrigin(url = "https://a.com/x"), ShareOrigins.make("https://a.com/x", null, listOf(" https://a.com/x ")))
        // A title repeated as the text is dropped; duplicates once.
        assertEquals(
            ShareOrigin(title = "推文", text = "别的"),
            ShareOrigins.make(null, " 推文 ", listOf("推文", "别的", "别的")),
        )
        // A link buried in a blurb becomes the link.
        assertEquals(
            "https://v.douyin.com/abc/",
            ShareOrigins.make(null, null, listOf("复制打开抖音 https://v.douyin.com/abc/ 看看"))!!.url,
        )
        assertNull(ShareOrigins.make(null, "  ", listOf(" ", "")))
        assertFalse(ShareOrigins.isWeb("ftp://a.com"))
        assertTrue(ShareOrigins.isWeb("HTTPS://a.com"))
    }

    @Test
    fun blankTextIsAnEmptyShare() {
        val outcome = importer.importBlocking(listOf(ShareItem.Text("  \n ")), collect = false)
        assertEquals(ReceiveFailure.EmptyShare, (outcome as ImportOutcome.Failed).failure)
        assertNoReady()
    }

    @Test
    fun namelessOctetStreamZipIsRecognisedByItsBytes() {
        val saved = importer.importBlocking(
            listOf(FakeStream(fixture("group-a.zip").readBytes(), name = null, mimeType = "application/octet-stream")),
            collect = false,
        ) as ImportOutcome.Saved
        assertEquals("共享文件.zip", saved.items.single().displayName)
        assertTrue(saved.archives.single().isWeChatFormat)
        val diagnostic = diagnostics().single().attachments.single()
        assertFalse(diagnostic.hasSuggestedName)
        assertEquals(listOf("application/octet-stream"), diagnostic.registeredTypeIdentifiers)
    }

    @Test
    fun nameWithoutExtensionGetsOneFromMime() {
        val saved = importer.importBlocking(
            listOf(FakeStream("x".toByteArray(), name = "报告", mimeType = "application/pdf")),
            collect = false,
        ) as ImportOutcome.Saved
        assertEquals("报告.pdf", saved.items.single().displayName)
    }

    @Test
    fun unsafeNamesAreSanitisedAndDuplicatesCoexist() {
        val saved = importer.importBlocking(
            listOf(
                FakeStream("a".toByteArray(), name = "../../etc/聊天记录.zip", mimeType = "application/zip"),
                FakeStream("b".toByteArray(), name = "聊天记录.zip", mimeType = "application/zip"),
            ),
            collect = false,
        ) as ImportOutcome.Saved
        assertEquals(listOf("聊天记录.zip", "聊天记录.zip"), saved.items.map { it.displayName })
        assertEquals(2, saved.items.map { it.relativePath }.toSet().size)
        // Not a ZIP after all: kept, flagged as not WeChat.
        assertTrue(saved.archives.none { it.isWeChatFormat })
        assertTrue((ReceiptUiState.from(saved, false) as ReceiptUiState.Saved).hasNonWeChatArchive)
    }

    @Test
    fun nonWeChatZipIsKeptButMarked() {
        val saved = importer.importBlocking(listOf(fixtureItem("not-wechat.zip", name = "资料.zip")), collect = false) as ImportOutcome.Saved
        val check = saved.archives.single()
        assertFalse(check.isWeChatFormat)
        assertNull(check.messageCount)
        assertTrue(File(saved.directory, saved.items.single().relativePath).isFile)
    }

    @Test
    fun fileUrlStrategyIsRecorded() {
        val saved = importer.importBlocking(
            listOf(FakeStream("hi".toByteArray(), name = "a.txt", mimeType = "text/plain", loadStrategy = LoadStrategy.FILE_URL)),
            collect = false,
        ) as ImportOutcome.Saved
        assertEquals(LoadStrategy.FILE_URL, saved.items.single().loadStrategy)
        assertEquals("fileURL", diagnostics().single().attachments.single().loadStrategy)
    }

    // MARK: limits and failures

    @Test
    fun emptyShareIsRefused() {
        assertEquals(ReceiveFailure.EmptyShare, (importer.importBlocking(emptyList(), false) as ImportOutcome.Failed).failure)
        assertNoReady()
        assertFalse(diagnostics().single().succeeded)
    }

    @Test
    fun moreThan32ItemsIsRefusedWhole() {
        val items = (0..UriImporter.MAX_ITEMS).map { FakeStream("x".toByteArray(), name = "$it.txt", mimeType = "text/plain") }
        val outcome = importer.importBlocking(items, collect = false)
        assertEquals(ReceiveFailure.TooManyItems(33), (outcome as ImportOutcome.Failed).failure)
        assertTrue(items.none { it.opened })
        assertNoReady()
    }

    @Test
    fun exactly32ItemsAreAccepted() {
        val items = (0 until UriImporter.MAX_ITEMS).map { FakeStream("x".toByteArray(), name = "$it.txt", mimeType = "text/plain") }
        val saved = importer.importBlocking(items, collect = false) as ImportOutcome.Saved
        assertEquals(32, saved.items.size)
    }

    @Test
    fun unopenableUriRefusesTheShare() {
        val outcome = importer.importBlocking(
            listOf(fixtureItem("group-a.zip", name = "a.zip"), FakeStream(null, name = "b.zip", mimeType = "application/zip")),
            collect = false,
        )
        assertEquals(ReceiveFailure.Unreadable, (outcome as ImportOutcome.Failed).failure)
        assertNoReady()
        assertNoStaging()
        val failure = diagnostics().single().attachments.last().failure!!
        // Redacted: the exception class, never its message (which may hold a path or chat title).
        assertEquals("open: FileNotFoundException", failure)
    }

    @Test
    fun readErrorMidCopyLeavesNothingBehind() {
        val broken = object : ShareItem.Stream {
            override val mimeType = "application/zip"
            override val loadStrategy = LoadStrategy.FILE_REPRESENTATION
            override fun displayName() = "秘密群聊.zip"
            override fun open(): InputStream = object : InputStream() {
                var sent = 0
                override fun read(): Int = if (sent++ < 10_000) 1 else throw IOException("/secret/path")
            }
        }
        val outcome = importer.importBlocking(listOf(broken), collect = false)
        assertEquals(ReceiveFailure.Unreadable, (outcome as ImportOutcome.Failed).failure)
        assertNoReady()
        assertNoStaging()
        val json = inbox.diagnostics.listFiles()!!.single().readText()
        assertFalse(json.contains("秘密群聊"))
        assertFalse(json.contains("secret"))
    }

    @Test
    fun cancellationMidCopyDiscardsStaging() {
        var calls = 0
        val big = GeneratedStream(8L * UriImporter.BUFFER_SIZE)
        try {
            importer.importBlocking(listOf(big), collect = false) {
                if (++calls > 3) throw CancellationException("back pressed")
            }
            fail("expected cancellation")
        } catch (_: CancellationException) {
        }
        assertNoReady()
        assertNoStaging()
    }

    @Test
    fun cancellingTheCoroutineDiscardsStaging() = runBlocking {
        val started = CountDownLatch(1)
        val endless = object : ShareItem.Stream {
            override val mimeType = "application/zip"
            override val loadStrategy = LoadStrategy.FILE_REPRESENTATION
            override fun displayName() = "big.zip"
            override fun open(): InputStream = object : InputStream() {
                override fun read(): Int = 1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    started.countDown()
                    Thread.sleep(1)
                    b.fill(1, off, off + len)
                    return len
                }
            }
        }
        val job = async(Dispatchers.Default) { importer.import(listOf(endless), collect = false) }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        job.cancel()
        withTimeout(5_000) { runCatching { job.await() } }
        assertNoReady()
        assertNoStaging()
    }

    @Test
    fun largeStreamIsCopiedInChunks() {
        val size = 40L * 1024 * 1024
        val stream = GeneratedStream(size)
        val saved = importer.importBlocking(listOf(stream), collect = false) as ImportOutcome.Saved
        assertEquals(size, saved.items.single().byteCount)
        assertEquals(size, File(saved.directory, saved.items.single().relativePath).length())
        // Never asked for more than one buffer at a time.
        assertTrue(stream.largestRead <= UriImporter.BUFFER_SIZE)
    }

    // MARK: collect entry, diagnostics, reader interop

    @Test
    fun collectEntryMarksTheBatchInsideTheCommit() {
        val outcome = importer.importBlocking(listOf(fixtureItem("group-a.zip", name = "a.zip")), collect = true)
        val saved = outcome as ImportOutcome.Saved
        assertTrue(CollectMarker.isMarked(saved.directory))
        assertTrue((ReceiptUiState.from(outcome, collect = true) as ReceiptUiState.Saved).collect)
    }

    @Test
    fun successWritesBatchAndRingDiagnostics() {
        val saved = importer.importBlocking(listOf(fixtureItem("group-a.zip", name = "a.zip")), collect = false) as ImportOutcome.Saved
        val inBatch = ImportDiagnostics.decode(File(saved.directory, "diagnostics.json").readText())!!
        assertTrue(inBatch.succeeded)
        assertEquals("collect", inBatch.action)
        assertEquals("1", inBatch.extensionVersion)
        assertEquals(saved.batchId, inBatch.batchID)
        val ring = diagnostics().single()
        assertEquals(saved.batchId, ring.batchID)
        assertTrue(inbox.diagnostics.listFiles()!!.single().name.startsWith("ok-"))
    }

    @Test
    fun committedBatchIsReadableByInboxReader() {
        val saved = importer.importBlocking(listOf(fixtureItem("group-a.zip", name = "聊天记录.zip")), collect = false) as ImportOutcome.Saved
        val batch = InboxReader(inbox).loadBatches().single()
        assertEquals(saved.batchId, batch.id)
        assertEquals("聊天记录.zip", batch.items.single().displayName)
        assertTrue(batch.isFirstSeen)
    }

    // MARK: pure helpers

    @Test
    fun mimeExtensions() {
        assertEquals("zip", MimeTypes.extension("application/zip"))
        assertEquals("zip", MimeTypes.extension("application/x-zip-compressed"))
        assertEquals("txt", MimeTypes.extension("text/plain; charset=utf-8"))
        assertNull(MimeTypes.extension("application/octet-stream"))
        assertNull(MimeTypes.extension("*/*"))
        assertNull(MimeTypes.extension("image/*"))
        assertEquals("abc", MimeTypes.extension("application/x-abc") { "abc" })
        assertFalse(MimeTypes.isConcrete("*/*"))
        assertTrue(MimeTypes.isConcrete("image/png"))
        assertEquals("zip", MimeTypes.sniff(byteArrayOf(0x50, 0x4B, 3, 4), 4))
        assertNull(MimeTypes.sniff(byteArrayOf(0x50, 0x4B), 2))
    }

    @Test
    fun mergeKeepsOrderAndDropsDuplicates() {
        assertEquals(listOf("a", "b", "c"), ShareIntents.merge(listOf("a", "b"), listOf("b", "c", "a")))
    }

    @Test
    fun failureStateCarriesTheReason() {
        val state = ReceiptUiState.from(ImportOutcome.Failed(ReceiveFailure.Unreadable), collect = true)
        assertEquals(ReceiptUiState.NotSaved(ReceiveFailure.Unreadable, collect = true), state)
    }

    // MARK: helpers

    private fun assertNoReady() {
        assertTrue(inbox.ready.listFiles().orEmpty().isEmpty())
    }

    private fun assertNoStaging() {
        assertTrue(inbox.staging.listFiles().orEmpty().isEmpty())
    }

    private fun diagnostics(): List<ImportDiagnostics> =
        inbox.diagnostics.listFiles().orEmpty().map { ImportDiagnostics.decode(it.readText())!! }

    private fun fixtureItem(fixtureName: String, name: String?) =
        FakeStream(fixture(fixtureName).readBytes(), name = name, mimeType = "application/zip")

    private class FakeStream(
        private val bytes: ByteArray?,
        private val name: String?,
        override val mimeType: String?,
        override val loadStrategy: LoadStrategy = LoadStrategy.FILE_REPRESENTATION,
    ) : ShareItem.Stream {
        var opened = false
        override fun displayName(): String? = name
        override fun open(): InputStream {
            opened = true
            return ByteArrayInputStream(bytes ?: throw java.io.FileNotFoundException("/private/path/$name"))
        }
    }

    /** Produces [size] bytes without holding them, and records the largest read request. */
    private class GeneratedStream(private val size: Long) : ShareItem.Stream {
        override val mimeType = "video/mp4"
        override val loadStrategy = LoadStrategy.FILE_REPRESENTATION
        var largestRead = 0
        override fun displayName() = "big.mp4"
        override fun open(): InputStream = object : InputStream() {
            var remaining = size
            override fun read(): Int = if (remaining-- > 0) 7 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                largestRead = maxOf(largestRead, len)
                val n = minOf(len.toLong(), remaining).toInt()
                remaining -= n
                return n
            }
        }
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
