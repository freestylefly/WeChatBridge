package com.xiangming.wechatbridge.bubble

import android.content.ClipDescription
import android.net.Uri
import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.inbox.ReadyBatch
import com.xiangming.wechatbridge.core.inbox.ReadyItem
import com.xiangming.wechatbridge.core.inbox.ShareAction
import com.xiangming.wechatbridge.core.summary.RelayFiles
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.core.summary.ShareOrigin
import com.xiangming.wechatbridge.data.RelayEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BubbleMediaTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun fixture(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "ios/Tests/Fixtures/$name")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("fixture $name not found")
    }

    /** Inbox-style item: the file on disk is `items/<id>/file`, the name lives in displayName. */
    private fun item(batchId: UUID, displayName: String, content: ByteArray = displayName.toByteArray(), type: String? = null, source: File? = null): ReadyItem {
        val id = UUID.randomUUID()
        val file = File(temp.root, "items/$id/file").apply { parentFile!!.mkdirs() }
        if (source != null) source.copyTo(file) else file.writeBytes(content)
        return ReadyItem(id, batchId, displayName, file, file.length(), type, Instant.EPOCH, ShareAction.CLAUDE)
    }

    private fun entry(kind: RelaySummary.Kind?, archiveItem: Boolean = false, items: (UUID) -> List<ReadyItem>): RelayEntry {
        val id = UUID.randomUUID()
        val list = items(id)
        val batch = ReadyBatch(id, temp.root, Instant.EPOCH, ShareAction.CLAUDE, list, outcome = null, isFirstSeen = false)
        val summary = kind?.let { RelaySummary(title = "t", kind = it, archiveItemId = if (archiveItem) list.first().id else null) }
        return RelayEntry(batch, summary, isCollecting = false)
    }

    private val extractor: (File, UUID) -> RelayFiles.Extracted = { file, id ->
        val dir = File(temp.root, "relay/$id").apply { mkdirs() }
        RelayFiles.Extracted(dir, WeChatArchive.extract(file, dir))
    }

    // region Names and MIME

    @Test
    fun imageNameUsesDisplayNameAndKeepsExtension() {
        assertEquals("截图.png", BubbleMedia.imageName("截图.png", "file"))
        assertEquals("IMG.JPG", BubbleMedia.imageName("IMG.JPG", "file"))
        // No extension on the shown name: take the stored file's.
        assertEquals("照片.jpg", BubbleMedia.imageName("照片", "x.jpg"))
        assertNull(BubbleMedia.imageName("报告.pdf", "file"))
        assertNull(BubbleMedia.imageName("聊天记录.zip", "file"))
        assertNull(BubbleMedia.imageName("视频.mp4", "file"))
    }

    @Test
    fun archiveNameAlwaysEndsInZip() {
        assertEquals("群聊_的聊天记录.zip", BubbleMedia.archiveName("群聊_的聊天记录.zip"))
        assertEquals("A.ZIP", BubbleMedia.archiveName("A.ZIP"))
        assertEquals("聊天记录.zip", BubbleMedia.archiveName("聊天记录"))
        assertEquals("聊天记录.zip", BubbleMedia.archiveName(""))
    }

    @Test
    fun selectCapsAtNine() {
        val files = (1..12).map { DragFile(File("$it.png"), "$it.png", "image/png") }
        val selection = BubbleMedia.select(files)
        assertEquals(9, selection.files.size)
        assertEquals(12, selection.total)
        assertTrue(selection.truncated)
        assertEquals("1.png", selection.files.first().name)
        assertFalse(BubbleMedia.select(files.take(9)).truncated)
        assertTrue(BubbleMedia.select(emptyList()).files.isEmpty())
    }

    // endregion

    // region Scanning batches

    @Test
    fun looseFilesKeepOnlyImagesWithMime() {
        val e = entry(RelaySummary.Kind.FILES) { id ->
            listOf(
                item(id, "a.jpg"),
                item(id, "b.PNG"),
                item(id, "c.pdf"),
                item(id, "d.zip", source = fixture("files-only.zip")),
                item(id, "e.webp"),
                item(id, "link.txt", type = ShareOrigin.NOTE_CONTENT_TYPE),
            )
        }
        val media = BubbleMedia.scan(e, extractor)
        assertEquals(listOf("a.jpg", "b.PNG", "e.webp"), media.images.map { it.name })
        assertEquals(listOf("image/jpeg", "image/png", "image/webp"), media.images.map { it.mimeType })
        // A ZIP in a files batch is an attachment, not a chat export.
        assertNull(media.archive)
    }

    @Test
    fun chatZipImagesAreUnpackedAndArchiveOffered() {
        val e = entry(RelaySummary.Kind.CHAT, archiveItem = true) { id ->
            listOf(item(id, "群聊_的聊天记录.zip", source = fixture("group-a.zip"), type = "application/zip"))
        }
        val media = BubbleMedia.scan(e, extractor)
        // group-a.zip holds a png, an mp4 and a pdf: only the png counts.
        assertEquals(1, media.images.size)
        assertTrue(media.images[0].name.endsWith(".png"))
        assertEquals("image/png", media.images[0].mimeType)
        assertTrue(media.images[0].file.isFile)
        val archive = media.archive!!
        assertEquals("群聊_的聊天记录.zip", archive.name)
        assertEquals(BubbleMedia.ZIP_MIME, archive.mimeType)
        assertEquals(e.batch.items[0].file, archive.file)
    }

    @Test
    fun chatWithoutSummaryArchiveIdFindsTheZip() {
        val e = entry(RelaySummary.Kind.CHAT) { id -> listOf(item(id, "记录.zip", source = fixture("group-a.zip"))) }
        assertEquals("记录.zip", BubbleMedia.chatArchive(e)!!.displayName)
        assertNull(BubbleMedia.chatArchive(entry(null) { id -> listOf(item(id, "记录.zip", source = fixture("group-a.zip"))) }))
    }

    @Test
    fun brokenArchiveGivesNoImages() {
        val e = entry(RelaySummary.Kind.CHAT, archiveItem = true) { id -> listOf(item(id, "坏.zip", content = byteArrayOf(1, 2, 3))) }
        assertTrue(BubbleMedia.scan(e, extractor).images.isEmpty())
    }

    @Test
    fun stageCopiesWithUniqueNames() {
        val src = temp.newFolder("src")
        val a = File(src, "1").apply { writeText("a") }
        val b = File(src, "2").apply { writeText("b") }
        val out = File(temp.root, "deliveries/bubble-drag-x")
        val staged = BubbleMedia.stage(listOf(DragFile(a, "图.png", "image/png"), DragFile(b, "图.png", "image/png")), out)
        assertEquals(listOf("图.png", "图 (2).png"), staged.map { it.name })
        assertTrue(staged.all { it.file.parentFile == out && it.file.isFile })
        assertEquals("b", staged[1].file.readText())
        // Originals untouched.
        assertTrue(a.isFile && b.isFile)
    }

    // endregion

    // region ClipData

    @Test
    fun clipPlanCountsItemsAndDistinctTypes() {
        assertEquals(ClipPlan(listOf("image/jpeg", "image/png"), 3), DragClip.plan(listOf("image/jpeg", "image/png", "image/jpeg")))
        assertEquals(ClipPlan(listOf("application/zip"), 1), DragClip.plan(listOf("application/zip")))
        assertEquals(ClipPlan(emptyList(), 0), DragClip.plan(emptyList()))
    }

    @Test
    fun clipHoldsOneUriItemEachAndNoText() {
        val uris = listOf(
            Uri.parse("content://x.share/deliveries/a.jpg") to "image/jpeg",
            Uri.parse("content://x.share/deliveries/b.png") to "image/png",
            Uri.parse("content://x.share/deliveries/c.jpg") to "image/jpeg",
        )
        val clip = DragClip.build("WeChatBridge", uris)!!
        assertEquals(3, clip.itemCount)
        assertEquals(uris.map { it.first }, (0 until clip.itemCount).map { clip.getItemAt(it).uri })
        assertTrue((0 until clip.itemCount).all { clip.getItemAt(it).text == null })
        val description: ClipDescription = clip.description
        assertArrayEquals(arrayOf("image/jpeg", "image/png"), (0 until description.mimeTypeCount).map { description.getMimeType(it) }.toTypedArray())
        assertFalse(description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN))
        assertNull(DragClip.build("WeChatBridge", emptyList()))
    }

    @Test
    fun archiveClipIsASingleZipItem() {
        val clip = DragClip.build("WeChatBridge", listOf(Uri.parse("content://x.share/deliveries/a.zip") to BubbleMedia.ZIP_MIME))!!
        assertEquals(1, clip.itemCount)
        assertEquals(1, clip.description.mimeTypeCount)
        assertEquals(BubbleMedia.ZIP_MIME, clip.description.getMimeType(0))
    }

    // endregion
}
