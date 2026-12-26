package com.xiangming.wechatbridge.core.deliver

import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.inbox.ReadyBatch
import com.xiangming.wechatbridge.core.inbox.ReadyItem
import com.xiangming.wechatbridge.core.inbox.ShareAction
import com.xiangming.wechatbridge.core.summary.FixtureBatches
import com.xiangming.wechatbridge.core.summary.ShareOrigin
import com.xiangming.wechatbridge.core.transcript.TranscriptRecord
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.UUID

/** Port of ios/Tests/DeliveryPlannerTests.swift, plus the Android-only routes. */
class DeliveryPlannerTest {
    private lateinit var fixtures: FixtureBatches
    private lateinit var deliveries: File

    @BeforeEach
    fun setUp() {
        fixtures = FixtureBatches()
        deliveries = Files.createTempDirectory("deliveries-").toFile()
    }

    @AfterEach
    fun tearDown() {
        fixtures.tearDown()
        deliveries.deleteRecursively()
    }

    private fun target(
        format: DeliveryFormat,
        max: Int? = null,
        acceptsImages: Boolean = false,
        separatesTextAndImages: Boolean = false,
    ) = TargetProfile(
        id = "t",
        displayNameKey = null,
        label = "测试",
        kind = TargetKind.APP,
        formats = listOf(format),
        formatEvidence = Evidence.UNTESTED,
        maxAttachments = max,
        separatesTextAndImages = separatesTextAndImages,
        accepts = if (acceptsImages) {
            mapOf(SendAction.SEND_MULTIPLE to mapOf(MimeKind.IMAGE to Reception(true, Evidence.DECLARED)))
        } else {
            emptyMap()
        },
    )

    private fun plan(batches: List<ReadyBatch>, target: TargetProfile, prompt: String? = "提示"): DeliveryPackage =
        DeliveryPlanner.plan(DeliveryRequest(batches, target, prompt), File(deliveries, UUID.randomUUID().toString()))

    private fun names(pkg: DeliveryPackage) = pkg.shares.map { group -> group.map { it.name } }

    private fun transcriptBody(batch: ReadyBatch) = WeChatArchive.transcript(batch.items[0].file)!!.body

    /** A shared link's note, the way the receiver stores it. */
    private fun noteBatch(text: String, name: String = "分享.txt"): ReadyBatch {
        val id = UUID.randomUUID()
        val directory = File(fixtures.root, id.toString())
        val file = File(directory, "files/$name")
        file.parentFile.mkdirs()
        file.writeText(text, Charsets.UTF_8)
        val item = ReadyItem(
            id = UUID.randomUUID(), batchId = id, displayName = name, file = file, byteCount = file.length(),
            contentType = ShareOrigin.NOTE_CONTENT_TYPE, createdAt = Instant.now(), action = ShareAction.COLLECT,
        )
        return ReadyBatch(id, directory, Instant.now(), ShareAction.COLLECT, listOf(item), null, isFirstSeen = false)
    }

    // Swift: testArchiveCopiesOriginalsWithUniqueNames
    @Test
    fun archiveCopiesOriginalsWithUniqueNames() {
        val a = fixtures.batch("group-a.zip")
        val b = fixtures.batch("group-a.zip")
        val pkg = plan(listOf(a, b), target(DeliveryFormat.ARCHIVE))
        val files = pkg.shares.first()
        assertEquals(listOf("group-a.zip", "group-a (2).zip"), files.map { it.name })
        assertTrue(files.all { it.file.path.startsWith(pkg.workDirectory.path) })
        assertArrayEquals(a.items[0].file.readBytes(), files[0].file.readBytes())
        assertEquals(emptyList<String>(), pkg.omitted)
        assertEquals("提示", pkg.prompt)
        assertEquals("application/zip", pkg.mimeType(files))
    }

    // Swift: testSingleBatchSendsOriginalTranscriptBytesFirstThenImages
    @Test
    fun singleBatchSendsOriginalTranscriptBytesFirstThenImages() {
        val batch = fixtures.batch("group-a.zip")
        val pkg = plan(listOf(batch), target(DeliveryFormat.TRANSCRIPT_AND_IMAGES))
        val files = pkg.shares.first()
        assertEquals(listOf("聊天记录.txt", "微信图片_20261020_1.png"), files.map { it.name })
        assertEquals(transcriptBody(batch), files[0].file.readText(Charsets.UTF_8))
        assertEquals(setOf("录屏_1.mp4", "需求文档.pdf"), pkg.omitted.toSet())
        assertFalse(files[0].file.readText(Charsets.UTF_8).contains("提示"))
        assertEquals(listOf("text/plain", "image/png"), files.map { it.mimeType })
        assertEquals("*/*", pkg.mimeType(files))
        assertFalse(File(pkg.workDirectory, "src").exists())
    }

    // Swift: testShareCarriesOnlyTheTranscript
    @Test
    fun shareCarriesOnlyTheTranscript() {
        val planned = plan(listOf(fixtures.batch("group-a.zip")), target(DeliveryFormat.TRANSCRIPT_AND_IMAGES))
        val pkg = planned.transcriptOnly()
        assertEquals(listOf(listOf("聊天记录.txt")), names(pkg))
        assertEquals(setOf("微信图片_20261020_1.png", "录屏_1.mp4", "需求文档.pdf"), pkg.omitted.toSet())
        assertTrue(TargetProfile.builtIn.first { it.id == "qwen" }.dropsSharedText)
    }

    // Android: the TXT-only route builds the same thing directly, without copying images.
    @Test
    fun transcriptOnlyRouteLeavesImagesOut() {
        val pkg = plan(listOf(fixtures.batch("group-a.zip")), target(DeliveryFormat.TRANSCRIPT_ONLY))
        assertEquals(listOf(listOf("聊天记录.txt")), names(pkg))
        assertEquals(setOf("微信图片_20261020_1.png", "录屏_1.mp4", "需求文档.pdf"), pkg.omitted.toSet())
        assertEquals(listOf("聊天记录.txt"), File(pkg.workDirectory, "out").list()!!.toList())
        assertEquals(DeliveryFormat.TRANSCRIPT_ONLY, pkg.format)
    }

    // Swift: testMergeRenamesConflictingImageAndRewritesReference
    @Test
    fun mergeRenamesConflictingImageAndRewritesReference() {
        val pkg = plan(
            listOf(fixtures.batch("group-a.zip"), fixtures.batch("group-a-later.zip")),
            target(DeliveryFormat.TRANSCRIPT_AND_IMAGES),
        )
        val files = pkg.shares.first()
        assertEquals(listOf("聊天记录.txt", "微信图片_20261020_1.png", "微信图片_20261020_1 (2).png"), files.map { it.name })
        val records = TranscriptRecord.parse(files[0].file.readText(Charsets.UTF_8))
        assertEquals(11, records.size)
        assertEquals("[图片] 微信图片_20261020_1.png", records[1].text)
        assertEquals("[图片] 微信图片_20261020_1 (2).png", records[9].text)
    }

    // Swift: testIdenticalImagesAreNotDuplicated
    @Test
    fun identicalImagesAreNotDuplicated() {
        val pkg = plan(
            listOf(fixtures.batch("group-a.zip"), fixtures.batch("group-a.zip")),
            target(DeliveryFormat.TRANSCRIPT_AND_IMAGES),
        )
        assertEquals(listOf("聊天记录.txt", "微信图片_20261020_1.png"), pkg.shares.flatten().map { it.name })
        assertEquals(8, TranscriptRecord.parse(pkg.shares[0][0].file.readText(Charsets.UTF_8)).size)
    }

    // Swift: testMaxAttachmentsSplitsWithTranscriptFirst
    @Test
    fun maxAttachmentsSplitsWithTranscriptFirst() {
        val pkg = plan(
            listOf(fixtures.batch("group-a.zip"), fixtures.batch("group-a-later.zip")),
            target(DeliveryFormat.TRANSCRIPT_AND_IMAGES, max = 2),
        )
        assertEquals(
            listOf(listOf("聊天记录.txt", "微信图片_20261020_1.png"), listOf("微信图片_20261020_1 (2).png")),
            names(pkg),
        )
    }

    // Android: maxAttachments = 1 → one file per group, transcript in the first.
    @Test
    fun maxAttachmentsOneSendsOneFilePerGroupTranscriptFirst() {
        val pkg = plan(
            listOf(fixtures.batch("group-a.zip"), fixtures.batch("group-a-later.zip")),
            target(DeliveryFormat.TRANSCRIPT_AND_IMAGES, max = 1),
        )
        assertEquals(
            listOf(listOf("聊天记录.txt"), listOf("微信图片_20261020_1.png"), listOf("微信图片_20261020_1 (2).png")),
            names(pkg),
        )
        assertEquals("text/plain", pkg.mimeType(pkg.shares[0]))
        assertEquals("image/png", pkg.mimeType(pkg.shares[1]))
        assertEquals(3, pkg.fileCount)
    }

    // Swift: testArchiveWithoutTextCannotBeUnpacked
    @Test
    fun archiveWithoutTextCannotBeUnpacked() {
        val work = File(deliveries, "failed")
        val error = assertThrows<DeliveryPlanException> {
            DeliveryPlanner.plan(
                DeliveryRequest(listOf(fixtures.batch("files-only.zip")), target(DeliveryFormat.TRANSCRIPT_AND_IMAGES), "提示"),
                work,
            )
        }
        assertEquals(DeliveryPlanException.Reason.NO_ARCHIVE, error.reason)
        assertFalse(work.exists())
        val pkg = plan(listOf(fixtures.batch("files-only.zip")), target(DeliveryFormat.ARCHIVE))
        assertEquals(1, pkg.fileCount)
    }

    // Swift: testPlainTextGoesOutUnderItsOwnName
    @Test
    fun plainTextGoesOutUnderItsOwnName() {
        val batch = fixtures.batch("text-note.zip")
        val pkg = plan(listOf(batch), target(DeliveryFormat.TRANSCRIPT_AND_IMAGES))
        val files = pkg.shares.first()
        assertEquals(listOf("资料合集.txt"), files.map { it.name })
        assertEquals(transcriptBody(batch), files[0].file.readText(Charsets.UTF_8))
    }

    // Swift: testPlainTextMergesWithChatInPickedOrder
    @Test
    fun plainTextMergesWithChatInPickedOrder() {
        val pkg = plan(
            listOf(fixtures.batch("group-a.zip"), fixtures.batch("text-note.zip")),
            target(DeliveryFormat.TRANSCRIPT_AND_IMAGES),
        )
        val files = pkg.shares.first()
        assertEquals("聊天记录.txt", files[0].name)
        val text = files[0].file.readText(Charsets.UTF_8)
        val chat = text.indexOf("早上好")
        val note = text.indexOf("资料合集")
        assertTrue(chat >= 0 && note >= 0)
        assertTrue(chat < note)
    }

    // Swift: testWritersHaveNoSharePlan
    @Test
    fun writersHaveNoSharePlan() {
        for (format in listOf(DeliveryFormat.KNOWLEDGE_NOTE, DeliveryFormat.FOLDER)) {
            val error = assertThrows<DeliveryPlanException> { plan(listOf(fixtures.batch("group-a.zip")), target(format)) }
            assertEquals(DeliveryPlanException.Reason.UNSUPPORTED_FORMAT, error.reason)
        }
    }

    // Swift: testUniqueName
    @Test
    fun uniqueName() {
        val used = mutableSetOf("a.png", "a (2).png", "b")
        assertEquals("a (3).png", DeliveryPlanner.uniqueName("a.png", used))
        assertEquals("b (2)", DeliveryPlanner.uniqueName("b", used))
        assertEquals("c.png", DeliveryPlanner.uniqueName("c.png", used))
    }

    // Android: shared links go as their note, under their own name.
    @Test
    fun sharedNoteGoesUnderItsOwnName() {
        val pkg = plan(listOf(noteBatch("标题\nhttps://example.com\n")), target(DeliveryFormat.TRANSCRIPT_AND_IMAGES))
        assertEquals(listOf(listOf("分享.txt")), names(pkg))
        assertEquals("标题\nhttps://example.com\n", pkg.shares[0][0].file.readText(Charsets.UTF_8))
    }

    // Android: inline text goes as EXTRA_TEXT; images ride along only where the target takes them.
    @Test
    fun inlineTextCarriesTheTranscript() {
        val batch = fixtures.batch("group-a.zip")
        val withImages = plan(listOf(batch), target(DeliveryFormat.INLINE_TEXT, acceptsImages = true))
        assertEquals(transcriptBody(batch), withImages.inlineText)
        assertFalse(withImages.inlineFellBackToFile)
        assertEquals(listOf(listOf("微信图片_20261020_1.png")), names(withImages))
        assertEquals(setOf("录屏_1.mp4", "需求文档.pdf"), withImages.omitted.toSet())

        val textOnly = plan(listOf(fixtures.batch("group-a.zip")), target(DeliveryFormat.INLINE_TEXT))
        assertNotNull(textOnly.inlineText)
        assertEquals(emptyList<List<DeliveryFile>>(), textOnly.shares)
        assertEquals(setOf("微信图片_20261020_1.png", "录屏_1.mp4", "需求文档.pdf"), textOnly.omitted.toSet())
    }

    // Android: inline text over 100 KB falls back to a file.
    @Test
    fun inlineTextOverLimitFallsBackToFile() {
        val big = "很长的一段话。".repeat(DeliveryPlanner.INLINE_TEXT_LIMIT / 21 + 10)
        assertTrue(big.toByteArray(Charsets.UTF_8).size > DeliveryPlanner.INLINE_TEXT_LIMIT)
        val pkg = plan(listOf(noteBatch(big)), target(DeliveryFormat.INLINE_TEXT))
        assertNull(pkg.inlineText)
        assertTrue(pkg.inlineFellBackToFile)
        assertEquals(listOf(listOf("分享.txt")), names(pkg))
        assertEquals(big, pkg.shares[0][0].file.readText(Charsets.UTF_8))

        val small = plan(listOf(noteBatch("短")), target(DeliveryFormat.INLINE_TEXT))
        assertEquals("短", small.inlineText)
        assertFalse(small.inlineFellBackToFile)
    }

    @Test
    fun workDirectoryMustBeEmpty() {
        val work = File(deliveries, "busy").apply { mkdirs() }
        File(work, "x").writeText("x")
        assertThrows<java.io.IOException> {
            DeliveryPlanner.plan(DeliveryRequest(listOf(fixtures.batch("group-a.zip")), target(DeliveryFormat.ARCHIVE), null), work)
        }
    }

    @Test
    fun imagesAndMimeTypes() {
        assertTrue(DeliveryPlanner.isImage("微信图片_1.PNG"))
        assertTrue(DeliveryPlanner.isImage("a/b.heic"))
        assertFalse(DeliveryPlanner.isImage("录屏_1.mp4"))
        assertFalse(DeliveryPlanner.isImage("png"))
        assertEquals("image/jpeg", DeliveryPlanner.mimeType("x.JPG"))
        assertEquals("application/octet-stream", DeliveryPlanner.mimeType("x.docx"))
        assertEquals("image/*", DeliveryPackage.commonMimeType(listOf("image/png", "image/jpeg")))
        assertEquals("*/*", DeliveryPackage.commonMimeType(listOf("text/plain", "image/jpeg")))
    }

    @Test
    fun separatesTextAndImagesPutsTranscriptAndImagesInPureMimeRounds() {
        val pkg = plan(
            listOf(fixtures.batch("group-a.zip"), fixtures.batch("group-a-later.zip")),
            target(DeliveryFormat.TRANSCRIPT_AND_IMAGES, separatesTextAndImages = true),
        )
        assertEquals(
            listOf(
                listOf("聊天记录.txt"),
                listOf("微信图片_20261020_1.png", "微信图片_20261020_1 (2).png"),
            ),
            names(pkg),
        )
        assertEquals("text/plain", pkg.mimeType(pkg.shares[0]))
        assertEquals("image/png", pkg.mimeType(pkg.shares[1]))
        assertTrue(BuiltInTargets.byId("qwen")!!.separatesTextAndImages)
        assertTrue(BuiltInTargets.byId("yuque")!!.separatesTextAndImages)
        assertFalse(BuiltInTargets.byId("doubao")!!.separatesTextAndImages)
    }

    @Test
    fun standaloneImageBatchMergesWithChatArchive() {
        val id = UUID.randomUUID()
        val directory = File(fixtures.root, id.toString())
        val imageFile = File(directory, "files/extra_photo.png").apply {
            parentFile.mkdirs()
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        }
        val imageBatch = ReadyBatch(
            id = id,
            directory = directory,
            createdAt = Instant.now(),
            action = ShareAction.COLLECT,
            items = listOf(
                ReadyItem(
                    id = UUID.randomUUID(),
                    batchId = id,
                    displayName = "extra_photo.png",
                    file = imageFile,
                    byteCount = imageFile.length(),
                    contentType = "image/png",
                    createdAt = Instant.now(),
                    action = ShareAction.COLLECT,
                ),
            ),
            chatName = null,
            outcome = null,
            isFirstSeen = false,
        )
        val pkg = plan(
            listOf(fixtures.batch("group-a.zip"), imageBatch),
            target(DeliveryFormat.TRANSCRIPT_AND_IMAGES, separatesTextAndImages = true),
        )
        assertEquals(
            listOf(
                listOf("聊天记录.txt"),
                listOf("微信图片_20261020_1.png", "extra_photo.png"),
            ),
            names(pkg),
        )
        assertFalse("extra_photo.png" in pkg.omitted)
    }
}
