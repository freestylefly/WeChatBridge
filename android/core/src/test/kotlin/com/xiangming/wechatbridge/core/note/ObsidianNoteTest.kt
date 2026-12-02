package com.xiangming.wechatbridge.core.note

import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.transcript.TranscriptRecord
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Instant
import java.time.ZoneOffset

class ObsidianNoteTest {
    private val utc = ZoneOffset.UTC
    private val epoch = Instant.ofEpochSecond(0)

    private fun transcript(body: String) =
        WeChatArchive.Transcript("聊天记录.txt", body, TranscriptRecord.parse(body, utc))

    // ---- Ported from macos/Tests/WeChatBridgeCoreTests/ObsidianNoteTests.swift ----

    @Test
    fun rendersFrontmatterAndTranscriptLinks() {
        val transcript = transcript("·甲\n2026年9月20日 09:10\n第一条\n\n·乙\n2026年9月20日 09:11\n第二条")
        assertEquals("项目群 (8)的聊天", ObsidianNote.title("项目群 (8)", transcript, "Zip归档.zip"))
        val note = ObsidianNote.render(
            title = "项目群 (8)的聊天",
            chatName = "项目群 (8)",
            sceneName = "项目周会",
            createdAt = epoch,
            transcript = transcript,
            archiveName = "项目群.zip",
            zone = utc,
        )
        assertTrue(note.contains("title: \"项目群 (8)的聊天\""))
        assertTrue(note.contains("chat: \"项目群 (8)\""))
        assertTrue(note.contains("scene: \"项目周会\""))
        assertTrue(note.contains("archive: \"附件/项目群.zip\""))
        assertTrue(note.contains("[[附件/项目群.zip]]"))
        assertTrue(note.contains("**甲**"))
        assertTrue(note.contains("第一条"))
    }

    @Test
    fun embedsAttachmentAtItsMessage() {
        val transcript = transcript("·甲\n2026年9月20日 09:10\n[图片] 微信图片_202609202355_1.jpg")
        val note = ObsidianNote.render(
            title = "项目群的聊天",
            chatName = "项目群",
            sceneName = null,
            createdAt = epoch,
            transcript = transcript,
            archiveName = "项目群.zip",
            attachments = mapOf("微信图片_202609202355_1.jpg" to "微信图片_202609202355_1.jpg"),
            zone = utc,
        )
        assertTrue(note.contains("[图片] 微信图片_202609202355_1.jpg\n\n![[附件/微信图片_202609202355_1.jpg]]"))
    }

    @Test
    fun longerAttachmentNameWinsWithoutAlsoMatchingASubstring() {
        val transcript = transcript("·甲\n2026年9月20日 09:10\n[图片] 微信图片_202609202355_11.jpg")
        val note = ObsidianNote.render(
            title = "项目群的聊天",
            chatName = "项目群",
            sceneName = null,
            createdAt = epoch,
            transcript = transcript,
            archiveName = "项目群.zip",
            attachments = mapOf(
                "微信图片_202609202355_1.jpg" to "微信图片_202609202355_1.jpg",
                "微信图片_202609202355_11.jpg" to "微信图片_202609202355_11.jpg",
            ),
            zone = utc,
        )
        assertTrue(note.contains("![[附件/微信图片_202609202355_11.jpg]]"))
        assertFalse(note.contains("![[附件/微信图片_202609202355_1.jpg]]"))
    }

    @Test
    fun ocrTitleWinsOverTranscriptParticipants() {
        // Android passes the chat name in instead of OCR; it wins the same way.
        val transcript = transcript("·甲\n2026年9月20日 09:10\n第一条")
        assertEquals("AI先行者联盟的聊天", ObsidianNote.title("AI先行者联盟", transcript, "微信聊天记录.zip"))
    }

    @Test
    fun quotesYamlSpecialCharacters() {
        assertEquals("Zip归档", ObsidianNote.title(null, null, "Zip归档.zip"))
        val note = ObsidianNote.render(
            title = "a \"quoted\" title",
            chatName = null,
            sceneName = null,
            createdAt = epoch,
            transcript = null,
            archiveName = "chat.zip",
        )
        assertTrue(note.contains("title: \"a \\\"quoted\\\" title\""))
        assertTrue(note.contains("未能从原始归档中解析聊天文本"))
    }

    @Test
    fun mergeKeepsOneNoteAndAppendsOnlyNewMessages() {
        val first = transcript("·甲\n2026年9月20日 09:10\n在吗\n")
        val second = transcript("·甲\n2026年9月20日 09:10\n在吗\n\n·甲\n2026年9月20日 09:10\n看到了吗\n")
        val third = transcript("·甲\n2026年9月20日 09:10\n在吗\n\n·甲\n2026年9月20日 09:10\n看到了吗\n\n·乙\n2026年9月20日 09:11\n看到了\n")
        val original = ObsidianNote.render(
            title = "群的聊天", chatName = null, sceneName = null, createdAt = epoch,
            transcript = first, archiveName = "a.zip", zone = utc,
        )
        val twice = assertInstanceOf<ObsidianNote.MergeOutcome.Merged>(
            ObsidianNote.merge(
                existingMarkdown = original, transcript = second, archiveName = "b.zip",
                chatName = "群", sceneName = "项目周会", mergedAt = Instant.ofEpochSecond(60), zone = utc,
            ),
            "应连续续写同一篇笔记",
        ).markdown
        val thrice = assertInstanceOf<ObsidianNote.MergeOutcome.Merged>(
            ObsidianNote.merge(
                existingMarkdown = twice, transcript = third, archiveName = "c.zip",
                chatName = "群", sceneName = "项目周会", mergedAt = Instant.ofEpochSecond(120), zone = utc,
            ),
            "应连续续写同一篇笔记",
        ).markdown

        assertEquals(1, thrice.split("在吗").size - 1)
        assertEquals(1, thrice.split("看到了吗").size - 1)
        assertTrue(thrice.contains("\n---\n# 群的聊天"))
        assertTrue(thrice.contains("messages: 3"))
        assertTrue(thrice.contains("chat: \"群\""))
        assertTrue(thrice.contains("scene: \"项目周会\""))
        assertTrue(thrice.contains("[[附件/c.zip]]"))
    }

    @Test
    fun mergeLeavesUnrelatedAndUnchangedNotesAlone() {
        val transcript = transcript("·甲\n2026年9月20日 09:10\n第一条\n")
        val generated = ObsidianNote.render(
            title = "群的聊天", chatName = "群", sceneName = null, createdAt = epoch,
            transcript = transcript, archiveName = "a.zip", zone = utc,
        )
        assertEquals(
            ObsidianNote.MergeOutcome.NothingNew,
            ObsidianNote.merge(
                existingMarkdown = generated, transcript = transcript, archiveName = "b.zip",
                chatName = "群", sceneName = null, mergedAt = Instant.now(), zone = utc,
            ),
        )
        assertEquals(
            ObsidianNote.MergeOutcome.NotApplicable,
            ObsidianNote.merge(
                existingMarkdown = "---\ntitle: \"群的聊天\"\n---\n# 用户笔记\n", transcript = transcript,
                archiveName = "b.zip", chatName = "群", sceneName = null, mergedAt = Instant.now(), zone = utc,
            ),
        )
    }

    // ---- Kotlin-side cases ----

    @Test
    fun titleFallsBackToParticipantsThenArchiveName() {
        val one = transcript("·甲\n2026年9月20日 09:10\n一\n\n·甲\n2026年9月20日 09:11\n二")
        val two = transcript("·甲\n2026年9月20日 09:10\n一\n\n·乙\n2026年9月20日 09:11\n二")
        val three = transcript("·甲\n2026年9月20日 09:10\n一\n\n·乙\n2026年9月20日 09:11\n二\n\n·丙\n2026年9月20日 09:12\n三")
        assertEquals("甲的聊天", ObsidianNote.title(null, one, "a.zip"))
        assertEquals("甲与乙的聊天", ObsidianNote.title("  ", two, "a.zip"))
        assertEquals("甲等3人的聊天", ObsidianNote.title(null, three, "a.zip"))
        assertEquals("项目群的聊天", ObsidianNote.title(" 项目群的聊天 ", three, "a.zip"))
        assertEquals(".zip", ObsidianNote.title(null, null, ".zip"))
    }

    @Test
    fun mergeHandlesBomCrlfAndNonWeChatFrontMatter() {
        val transcript = transcript("·甲\n2026年9月20日 09:10\n第一条\n\n·甲\n2026年9月20日 09:12\n第二条")
        val generated = ObsidianNote.render(
            title = "群的聊天", chatName = "群", sceneName = null, createdAt = epoch,
            transcript = transcript("·甲\n2026年9月20日 09:10\n第一条"), archiveName = "a.zip", zone = utc,
        )
        val windows = "﻿" + generated.replace("\n", "\r\n")
        val merged = assertInstanceOf<ObsidianNote.MergeOutcome.Merged>(
            ObsidianNote.merge(windows, transcript, archiveName = "b.zip", chatName = "群", sceneName = null, mergedAt = epoch, zone = utc),
        ).markdown
        assertEquals(1, merged.split("第一条").size - 1)
        assertTrue(merged.contains("messages: 2"))
        assertFalse(merged.contains("\r"))
        // No records → nothing to merge from.
        assertEquals(
            ObsidianNote.MergeOutcome.NotApplicable,
            ObsidianNote.merge(generated, WeChatArchive.Transcript("x.txt", "hi", null), archiveName = "b.zip", chatName = null, sceneName = null, mergedAt = epoch),
        )
        // Front matter without the closing fence.
        assertEquals(
            ObsidianNote.MergeOutcome.NotApplicable,
            ObsidianNote.merge("---\nsource: WeChat\n", transcript, archiveName = "b.zip", chatName = null, sceneName = null, mergedAt = epoch),
        )
    }

    @Test
    fun attachmentLinksEscapeWikiSyntaxAndEmbedOnlyMedia() {
        assertEquals("![[附件/a\\[1\\]\\#\\^\\|.PNG]]", ObsidianNote.attachmentLink("a[1]#^|.PNG"))
        assertEquals("![[附件/需求.pdf]]", ObsidianNote.attachmentLink("需求.pdf"))
        assertEquals("![[附件/语音.amr]]", ObsidianNote.attachmentLink("语音.amr"))
        assertEquals("[[附件/文档.docx]]", ObsidianNote.attachmentLink("文档.docx"))
        assertEquals("[[附件/语音.silk]]", ObsidianNote.attachmentLink("语音.silk"))
        assertEquals("[[附件/无扩展名]]", ObsidianNote.attachmentLink("无扩展名"))
    }

    // ---- Golden files: Swift's own output (see golden/GenerateGolden.swift.txt) ----

    private val created = Instant.ofEpochSecond(1_795_000_000)

    private fun archive(name: String, dir: File, rename: Map<String, String> = emptyMap()): Pair<WeChatArchive.Transcript?, Map<String, String>> {
        val file = fixture(name)
        val transcript = WeChatArchive.transcript(file, utc)
        val staging = File(dir, name).apply { mkdirs() }
        val media = WeChatArchive.extract(file, staging).filter { it != transcript?.path }
            .associate { val leaf = it.substringAfterLast('/'); leaf to (rename[leaf] ?: leaf) }
        return transcript to media
    }

    @Test
    fun rendersByteForByteAsSwift(@TempDir dir: File) {
        val (transcript, media) = archive("group-a.zip", dir)
        val title = ObsidianNote.title(null, transcript, "group-a.zip")
        assertEquals(
            golden("group-a.render.md"),
            ObsidianNote.render(title, null, "项目周会", created, transcript, "group-a.zip", media, utc),
        )
        assertEquals(
            golden("group-a.named.render.md"),
            ObsidianNote.render("项目群的聊天", "项目群", null, created, transcript, "group-a.zip", media, utc),
        )
        for (name in listOf("text-note.zip", "interleave.zip", "not-wechat.zip", "files-only.zip")) {
            val (t, m) = archive(name, dir)
            val stem = name.removeSuffix(".zip")
            assertEquals(
                golden("$stem.render.md"),
                ObsidianNote.render(ObsidianNote.title(null, t, name), null, null, created, t, name, m, utc),
                name,
            )
        }
    }

    @Test
    fun mergesByteForByteAsSwift(@TempDir dir: File) {
        val (later, media) = archive("group-a-later.zip", dir, mapOf("微信图片_20261020_1.png" to "微信图片_20261020_1 (2).png"))
        val merged = assertInstanceOf<ObsidianNote.MergeOutcome.Merged>(
            ObsidianNote.merge(
                existingMarkdown = golden("group-a.render.md"),
                transcript = later!!,
                attachments = media,
                archiveName = "group-a-later.zip",
                chatName = "项目群",
                sceneName = "项目周会",
                mergedAt = created.plusSeconds(3600),
                zone = utc,
            ),
        )
        assertEquals(golden("group-a.merged-later.md"), merged.markdown)
    }

    companion object {
        fun fixture(name: String): File = findUp("ios/Tests/Fixtures/$name")

        fun golden(name: String): String = findUp("core/src/test/kotlin/com/xiangming/wechatbridge/core/note/golden/$name").readText()

        private fun findUp(relative: String): File {
            var dir: File? = File("").absoluteFile
            while (dir != null) {
                for (prefix in listOf("", "android/")) {
                    val candidate = File(dir, prefix + relative)
                    if (candidate.isFile) return candidate
                }
                dir = dir.parentFile
            }
            error("$relative not found above ${File("").absolutePath}")
        }
    }
}
