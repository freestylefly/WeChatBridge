package com.xiangming.wechatbridge.bubble

import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.DeliveryPlanner
import com.xiangming.wechatbridge.core.deliver.DeliveryRequest
import com.xiangming.wechatbridge.core.inbox.ReadyBatch
import com.xiangming.wechatbridge.core.inbox.ReadyItem
import com.xiangming.wechatbridge.core.inbox.ShareAction
import com.xiangming.wechatbridge.core.scene.SceneSettings
import com.xiangming.wechatbridge.core.scene.WeChatScene
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.core.summary.ShareOrigin
import com.xiangming.wechatbridge.core.transcript.TranscriptMerge
import com.xiangming.wechatbridge.data.RelayEntry
import com.xiangming.wechatbridge.data.SceneStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class BubbleDragTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val base = Instant.parse("2026-11-25T08:00:00Z")
    private lateinit var scenes: SceneStore
    private val workDirs = mutableListOf<File>()

    @Before
    fun setUp() {
        scenes = SceneStore(temp.newFolder("files"))
    }

    // region Helpers

    private fun fixture(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "ios/Tests/Fixtures/$name")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("fixture $name not found above ${File("").absolutePath}")
    }

    private fun entry(
        files: List<Pair<File, String?>>,
        kind: RelaySummary.Kind?,
        minutes: Long = 0,
        chatName: String? = null,
    ): RelayEntry {
        val id = UUID.randomUUID()
        val created = base.plusSeconds(minutes * 60)
        val items = files.map { (file, type) ->
            ReadyItem(UUID.randomUUID(), id, file.name, file, file.length(), type, created, ShareAction.CLAUDE)
        }
        val batch = ReadyBatch(
            id = id,
            directory = temp.root,
            createdAt = created,
            action = ShareAction.CLAUDE,
            items = items,
            outcome = null,
            chatName = chatName,
            isFirstSeen = false,
        )
        return RelayEntry(batch, kind?.let { RelaySummary(title = "群聊", kind = it) }, isCollecting = false)
    }

    private fun chat(name: String, minutes: Long = 0) =
        entry(listOf(fixture(name) to "application/zip"), RelaySummary.Kind.CHAT, minutes)

    private fun note(text: String, minutes: Long = 0): RelayEntry {
        val file = File(temp.newFolder(), "链接.txt").apply { writeText(text) }
        return entry(listOf(file to ShareOrigin.NOTE_CONTENT_TYPE), RelaySummary.Kind.LINK, minutes)
    }

    private fun defaultScene(instruction: String = "请按要点总结。"): WeChatScene {
        val scene = WeChatScene(name = "测试场景", instruction = instruction, outputSpec = "", enabled = true)
        scenes.setSettings(SceneSettings(listOf(scene), defaultSceneID = scene.id))
        return scene
    }

    private fun build(vararg entries: RelayEntry): DragText =
        BubbleDragText.build(entries.toList(), scenes, { temp.newFolder().also { workDirs += it } }, zone)

    private fun ready(vararg entries: RelayEntry): String =
        (build(*entries) as? DragText.Ready)?.text ?: error("expected text")

    private fun body(name: String): String = WeChatArchive.transcript(fixture(name), zone)!!.body

    // endregion

    // region Text

    @Test
    fun chatBatchIsScenePromptThenTranscript() {
        defaultScene()
        val text = ready(chat("group-a.zip"))
        val parts = text.split("\n\n", limit = 2)
        assertTrue(parts[0], parts[0].contains("请按要点总结。"))
        // The delivery panel's EXTRA_TEXT: prompt, blank line, the inline body.
        assertTrue(text.endsWith(body("group-a.zip")))
        assertTrue(text.startsWith(parts[0]))
    }

    @Test
    fun chatWithoutAnySceneIsJustTheTranscript() {
        scenes.setSettings(SceneSettings(emptyList(), defaultSceneID = null))
        assertEquals(body("group-a.zip"), ready(chat("group-a.zip")))
    }

    @Test
    fun linkNoteGoesAsItIsWithoutPrompt() {
        defaultScene()
        val original = "看看这篇\nhttps://example.com/a"
        assertEquals(original, ready(note(original)))
    }

    @Test
    fun mergeInterleavesChatsByTimeWithOnePrompt() {
        defaultScene()
        val older = chat("group-a.zip", minutes = 0)
        val newer = chat("group-a-later.zip", minutes = 5)
        val ordered = BubbleDragText.mergeOrder(listOf(newer, older))
        assertEquals(listOf(older, newer), ordered)
        val text = ready(*ordered.toTypedArray())
        // Exactly what delivery would put inline for the same batches (merged by time, images renamed).
        val planned = DeliveryPlanner.plan(
            DeliveryRequest(ordered.map { it.batch }, BubbleDragText.TEXT_ONLY, prompt = null, format = DeliveryFormat.INLINE_TEXT, zone = zone),
            temp.newFolder(),
        ).inlineText!!
        assertTrue(text.endsWith("\n\n" + planned))
        // Interleaved, not one after the other.
        assertTrue(planned != body("group-a.zip").trim() + "\n\n" + body("group-a-later.zip").trim())
        assertTrue(planned.contains(TranscriptMerge.merge(listOf(body("group-a.zip")), zone).lines().first()))
        assertEquals(1, Regex("请按要点总结。").findAll(text).count())
    }

    @Test
    fun mergeSkipsTextlessBatches() {
        scenes.setSettings(SceneSettings(emptyList(), defaultSceneID = null))
        val files = entry(listOf(fixture("files-only.zip") to "application/zip"), RelaySummary.Kind.FILES, minutes = 1)
        assertEquals(body("group-a.zip"), ready(chat("group-a.zip"), files))
    }

    @Test
    fun attachmentsOnlyHasNoText() {
        val files = entry(listOf(fixture("files-only.zip") to "application/zip"), RelaySummary.Kind.FILES)
        assertTrue(BubbleDragText.isTextless(files))
        assertEquals(DragText.NoText, build(files))
        assertEquals(DragText.NoText, build())
    }

    @Test
    fun unsummarizedAttachmentsAreFoundByThePlanner() {
        val files = entry(listOf(fixture("files-only.zip") to "application/zip"), kind = null)
        assertFalse(BubbleDragText.isTextless(files))
        assertEquals(DragText.NoText, build(files))
    }

    @Test
    fun textOverTheInlineLimitIsTooLarge() {
        assertEquals(DragText.TooLarge, build(note("字".repeat(DeliveryPlanner.INLINE_TEXT_LIMIT))))
    }

    @Test
    fun workDirectoriesAreRemoved() {
        defaultScene()
        build(chat("group-a.zip"))
        assertTrue(workDirs.isNotEmpty())
        assertTrue(workDirs.none { it.exists() })
    }

    @Test
    fun textlessJudgement() {
        val pdf = File(temp.newFolder(), "a.pdf").apply { writeText("x") }
        assertTrue(BubbleDragText.isTextless(entry(listOf(pdf to "application/pdf"), RelaySummary.Kind.FILES)))
        assertTrue(BubbleDragText.isTextless(entry(emptyList(), kind = null)))
        // A shared link with files is still a link.
        val link = File(temp.newFolder(), "链接.txt").apply { writeText("https://example.com") }
        assertFalse(BubbleDragText.isTextless(entry(listOf(pdf to "application/pdf", link to ShareOrigin.NOTE_CONTENT_TYPE), RelaySummary.Kind.FILES)))
        assertFalse(BubbleDragText.isTextless(entry(listOf(pdf to "application/pdf"), RelaySummary.Kind.CHAT)))
        val textless = entry(listOf(pdf to "application/pdf"), RelaySummary.Kind.FILES)
        assertTrue(BubbleDragText.allTextless(listOf(textless, textless)))
        assertFalse(BubbleDragText.allTextless(listOf(textless, entry(listOf(link to ShareOrigin.NOTE_CONTENT_TYPE), RelaySummary.Kind.LINK))))
    }

    @Test
    fun joinMatchesTheDeliveryPanel() {
        assertEquals("提示\n\n正文", BubbleDragText.join("  提示\n", "正文"))
        assertEquals("正文", BubbleDragText.join(null, "正文"))
        assertEquals("正文", BubbleDragText.join("   ", "正文"))
    }

    // endregion

    // region Window flags

    @Test
    fun dragMakesThePanelLetDropsThrough() {
        val rest = FLAG_LAYOUT_IN_SCREEN
        val dragging = DragWindowFlags.flags(rest, dragging = true, focusableAtRest = true)
        assertEquals(rest or FLAG_NOT_TOUCHABLE or FLAG_NOT_FOCUSABLE, dragging)
        assertEquals(rest, DragWindowFlags.flags(dragging, dragging = false, focusableAtRest = true))
    }

    @Test
    fun theBallStaysUnfocusableAfterADrag() {
        val rest = FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN
        val dragging = DragWindowFlags.flags(rest, dragging = true, focusableAtRest = false)
        assertEquals(rest or FLAG_NOT_TOUCHABLE, dragging)
        assertEquals(rest, DragWindowFlags.flags(dragging, dragging = false, focusableAtRest = false))
        // Idempotent either way.
        assertEquals(dragging, DragWindowFlags.flags(dragging, dragging = true, focusableAtRest = false))
        assertEquals(rest, DragWindowFlags.flags(rest, dragging = false, focusableAtRest = false))
    }

    // endregion
}
