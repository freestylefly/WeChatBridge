package com.xiangming.wechatbridge.core.note

import com.xiangming.wechatbridge.core.note.ObsidianNoteTest.Companion.fixture
import com.xiangming.wechatbridge.core.note.ObsidianNoteTest.Companion.golden
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64

class NoteDeliveryTest {
    /**
     * 聊天记录.txt with three messages (甲 twice, 乙 once), the last one naming
     * images/photo.png, plus that image.
     */
    private val storedZip = "UEsDBBQAAAgAAMBAJV0fGRySiQAAAIkAAAAQAAAA6IGK5aSp6K6w5b2VLnR4dMK355SyCjIwMjblubQ55pyINeaXpSAwODowNQrkvaDlpb0K56ys5LqM6KGMCgrCt+S5mQoyMDI25bm0OeaciDXml6UgMDg6MDUK5L2g5aW9CuesrOS6jOihjAoKwrfnlLIKMjAyNuW5tDnmnIg15pelIDA4OjA2CmltYWdlcy9waG90by5wbmcKUEsDBBQAAAAAAMBAJV2KfiaRIAAAACAAAAAQAAAAaW1hZ2VzL3Bob3RvLnBuZwABAgMEBQYHCAkKCwwNDg8QERITFBUWFxgZGhscHR4fUEsBAhQDFAAACAAAwEAlXR8ZHJKJAAAAiQAAABAAAAAAAAAAAAAAAIABAAAAAOiBiuWkqeiusOW9lS50eHRQSwECFAMUAAAAAADAQCVdin4mkSAAAAAgAAAAEAAAAAAAAAAAAAAAgAG3AAAAaW1hZ2VzL3Bob3RvLnBuZ1BLBQYAAAAAAgACAHwAAAAFAQAAAAA="

    @TempDir
    lateinit var root: File
    private lateinit var destination: File
    private val utc = ZoneOffset.UTC
    private val clock = Clock.fixed(Instant.ofEpochSecond(1_795_000_000), utc)

    @BeforeEach
    fun setUp() {
        destination = File(root, "Notes").apply { mkdirs() }
    }

    private fun source(): File = File(root, "聊天记录.zip").apply { writeBytes(Base64.getDecoder().decode(storedZip)) }

    private fun names(dir: File): List<String> = dir.list()!!.sorted()

    private fun deliver(
        sources: List<File>,
        folder: File = destination,
        subfolder: String = "",
        chatName: String? = "项目群",
        sceneName: String? = null,
        at: Clock = clock,
    ) = NoteDelivery.deliver(sources, FileTreeWriter(folder), subfolder, chatName, sceneName, clock = at, zone = utc, scratch = File(root, "scratch"))

    // ---- Ported from macos/Tests/KnowledgeDeliveryTests.swift ----

    @Test
    fun folderDeliveryWritesNoteAndAttachmentsIntoAWeChatFlowSubfolder() {
        val notes = deliver(listOf(source()))
        val flow = File(destination, "微信流")
        assertEquals(listOf("微信流/项目群的聊天.md"), notes)
        assertEquals(listOf("微信流"), names(destination))
        assertEquals(listOf("附件", "项目群的聊天.md"), names(flow))

        val markdown = File(flow, "项目群的聊天.md").readText()
        assertTrue(markdown.contains("# 项目群的聊天"))
        assertTrue(markdown.contains("甲"))
        assertTrue(markdown.contains("[[附件/聊天记录.zip]]"))
        assertTrue(markdown.contains("![[附件/photo.png]]"))
        assertEquals(listOf("photo.png", "聊天记录.zip"), names(File(flow, "附件")))
    }

    @Test
    fun folderDeliveryRejectsAMissingDestinationFolder() {
        val archive = source()
        val missing = File(root, "gone")
        val error = assertThrows(NoteDeliveryException::class.java) { deliver(listOf(archive), folder = missing, chatName = null) }
        assertEquals(NoteDeliveryException.Reason.INVALID_FOLDER, error.reason)
        assertFalse(missing.exists())
        assertEquals(emptyList<String>(), names(destination))
    }

    @Test
    fun folderDeliveryNumbersANoteItDidNotWrite() {
        val flow = File(destination, "微信流").apply { mkdirs() }
        val existing = File(flow, "项目群的聊天.md").apply { writeText("user's own note") }
        assertEquals(listOf("微信流/项目群的聊天 2.md"), deliver(listOf(source())))
        assertEquals("user's own note", existing.readText())
    }

    @Test
    fun folderDeliveryHonoursACustomSubfolder() {
        assertEquals(listOf("参考/微信流/项目群的聊天.md"), deliver(listOf(source()), subfolder = "参考/微信流"))
        assertEquals(listOf("参考"), names(destination))
        assertTrue(File(destination, "参考/微信流/附件/聊天记录.zip").isFile)
    }

    @Test
    fun obsidianDeliveryKeepsItsSubfolder() {
        // One entry point serves both: the vault is just the tree the user picked.
        val vault = File(root, "Vault").apply { mkdirs() }
        assertEquals(listOf("参考/微信流/项目群的聊天.md"), deliver(listOf(source()), folder = vault, subfolder = "参考/微信流"))
        assertEquals(listOf("参考"), names(vault))
        assertTrue(File(vault, "参考/微信流/附件/聊天记录.zip").isFile)
    }

    // ---- Ported from macos/Tests/WeChatBridgeAppTests/CollectionAppTests.swift (core part) ----

    @Test
    fun separatesChatsWithIdenticalParticipants() {
        // Same TXT participants, different chat names: two notes, never a merge.
        val a = File(root, "a.zip").apply { writeBytes(fixture("group-a.zip").readBytes()) }
        val b = File(root, "b.zip").apply { writeBytes(fixture("group-a.zip").readBytes()) }
        deliver(listOf(a), chatName = "研发群")
        deliver(listOf(b), chatName = "客户群")
        val flow = File(destination, "微信流")
        assertEquals(setOf("研发群的聊天.md", "客户群的聊天.md"), flow.list()!!.filter { it.endsWith(".md") }.toSet())
        for (name in listOf("研发群", "客户群")) {
            val text = File(flow, "${name}的聊天.md").readText()
            assertTrue(text.contains("chat: \"$name\""))
            assertTrue(text.contains("messages: 8"))
        }
    }

    @Test
    fun mergesBatchesFromTheSameSavedChat() {
        val notes = deliver(listOf(fixture("group-a.zip"), fixture("group-a-later.zip")), chatName = "产品讨论群")
        assertEquals(listOf("微信流/产品讨论群的聊天.md", "微信流/产品讨论群的聊天.md"), notes)
        val flow = File(destination, "微信流")
        assertEquals(listOf("产品讨论群的聊天.md"), flow.list()!!.filter { it.endsWith(".md") })
        val text = File(flow, "产品讨论群的聊天.md").readText()
        assertTrue(text.contains("messages: 11"))
        assertEquals(1, text.split("早上好，今天讨论发布计划").size - 1)
        assertTrue(text.contains("> 追加归档：[[附件/group-a-later.zip]]"))
    }

    // ---- Swift parity: the whole delivery, twice, against Swift's own output ----

    @Test
    fun deliveringTwiceMatchesSwiftByteForByte() {
        deliver(listOf(fixture("group-a.zip")), sceneName = "项目周会")
        val notes = deliver(listOf(fixture("group-a-later.zip")), sceneName = "项目周会", at = Clock.offset(clock, java.time.Duration.ofHours(1)))
        assertEquals(listOf("微信流/项目群的聊天.md"), notes)
        val flow = File(destination, "微信流")
        assertEquals(listOf("附件", "项目群的聊天.md"), names(flow))
        assertEquals(
            listOf("group-a-later.zip", "group-a.zip", "录屏_1.mp4", "微信图片_20261020_1 (2).png", "微信图片_20261020_1.png", "需求文档.pdf"),
            names(File(flow, "附件")),
        )
        // Swift stamped its run with Date(); compare with both clocks masked.
        fun mask(text: String) = text
            .replace(Regex("(?m)^exported: .*$"), "exported: *")
            .replace(Regex("（\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}）"), "（*）")
        val written = File(flow, "项目群的聊天.md").readText()
        assertEquals(mask(golden("group-a.delivered-twice.md")), mask(written))
        assertTrue(written.contains("exported: 2026-11-18 12:06"))
    }

    @Test
    fun deliveringTheSameArchiveAgainWritesNothingNewIntoTheNote() {
        deliver(listOf(fixture("group-a.zip")))
        val note = File(destination, "微信流/项目群的聊天.md")
        val before = note.readText()
        assertEquals(listOf("微信流/项目群的聊天.md"), deliver(listOf(fixture("group-a.zip")), at = Clock.offset(clock, java.time.Duration.ofDays(1))))
        assertEquals(before, note.readText())
        // The archive itself is still kept, numbered.
        assertTrue(File(destination, "微信流/附件/group-a (2).zip").isFile)
    }

    // ---- Counterparts of ios/Tests/FilesExportTests.swift for the note's 附件/ ----

    @Test
    fun attachmentsHoldMediaButNotTheTranscript() {
        deliver(listOf(fixture("group-a.zip")))
        assertEquals(
            listOf("group-a.zip", "录屏_1.mp4", "微信图片_20261020_1.png", "需求文档.pdf"),
            names(File(destination, "微信流/附件")),
        )
    }

    @Test
    fun textOnlyChatKeepsOnlyTheArchive() {
        val notes = deliver(listOf(fixture("text-note.zip")), chatName = null)
        assertEquals(listOf("微信流/text-note.md"), notes)
        assertEquals(listOf("text-note.zip"), names(File(destination, "微信流/附件")))
    }

    @Test
    fun failedDeliveryKeepsTheEarlierNote() {
        val copy = File(root, "group-a.zip").apply { writeBytes(fixture("group-a.zip").readBytes()) }
        deliver(listOf(copy))
        val note = File(destination, "微信流/项目群的聊天.md")
        val before = note.readText()
        copy.delete()
        assertThrows(IOException::class.java) { deliver(listOf(copy)) }
        assertEquals(before, note.readText())
        assertEquals(listOf("group-a.zip", "录屏_1.mp4", "微信图片_20261020_1.png", "需求文档.pdf"), names(File(destination, "微信流/附件")))
    }

    // ---- Kotlin-side cases ----

    @Test
    fun anArchiveWithoutATranscriptStillGetsANoteAndNeverMerges() {
        val first = deliver(listOf(fixture("files-only.zip")), chatName = null)
        val second = deliver(listOf(fixture("files-only.zip")), chatName = null)
        assertEquals(listOf("微信流/files-only.md"), first)
        assertEquals(listOf("微信流/files-only 2.md"), second)
        // No transcript: media are not unpacked, only the archive is kept.
        assertEquals(listOf("files-only (2).zip", "files-only.zip"), names(File(destination, "微信流/附件")))
    }

    @Test
    fun emptyDeliveryAndNonRegularSourcesAreRejected() {
        val empty = assertThrows(NoteDeliveryException::class.java) { deliver(emptyList()) }
        assertEquals(NoteDeliveryException.Reason.UNREADABLE_ARCHIVE, empty.reason)
        val link = File(root, "link.zip").toPath()
        java.nio.file.Files.createSymbolicLink(link, source().toPath())
        val invalid = assertThrows(NoteDeliveryException::class.java) { deliver(listOf(link.toFile())) }
        assertEquals(NoteDeliveryException.Reason.INVALID_SOURCE, invalid.reason)
        assertTrue(File(destination, "微信流/附件").list()!!.isEmpty())
    }

    @Test
    fun aFileWhereTheSubfolderShouldBeFailsWithoutReplacingIt() {
        File(destination, "微信流").writeText("not a folder")
        assertThrows(IOException::class.java) { deliver(listOf(source())) }
        assertEquals("not a folder", File(destination, "微信流").readText())
    }

    @Test
    fun unsafeSubfolderLevelsAreSanitized() {
        val notes = deliver(listOf(source()), subfolder = "/../a:b//.hidden/")
        assertEquals(1, notes.size)
        val parts = notes[0].split('/')
        assertTrue(parts.none { it == ".." || it == "." || it.isEmpty() || it.startsWith(".") }, notes[0])
        assertTrue(File(destination, notes[0]).isFile)
        assertTrue(File(destination, notes[0]).canonicalPath.startsWith(destination.canonicalPath))
    }

    @Test
    fun scratchIsCleanedUp() {
        deliver(listOf(fixture("group-a.zip")))
        assertEquals(emptyList<String>(), File(root, "scratch").list()?.toList() ?: emptyList<String>())
    }
}
