package com.xiangming.wechatbridge.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.UUID

class DiagnosticsTest {
    @TempDir
    lateinit var directory: Path

    private fun record(succeeded: Boolean = true, id: UUID = UUID.randomUUID()) = ImportDiagnostics(
        action = "clipboard",
        attachments = emptyList(),
        batchID = id,
        createdAt = Instant.now(),
        extensionVersion = "test",
        inputItemCount = 1,
        succeeded = succeeded,
    )

    /** 对应 Swift `testDiagnosticsLogKeepsOnlyTheMostRecentRecords`。 */
    @Test
    fun diagnosticsLogKeepsOnlyTheMostRecentRecords() {
        val log = directory.resolve("Diagnostics")
        for (index in 0 until DiagnosticsLog.RETAINED_RECORDS + 5) {
            DiagnosticsLog.record(record(succeeded = index % 2 == 0), log)
        }
        Files.list(log).use { stream ->
            assertEquals(DiagnosticsLog.RETAINED_RECORDS, stream.count().toInt())
        }
    }

    /** 对应 Swift `testCommitWritesDiagnosticsAlongsideTheManifest` 中的编码/解码部分。 */
    @Test
    fun encodedRecordDecodesBack() {
        val id = UUID.randomUUID()
        val diagnostics = ImportDiagnostics(
            action = "codex",
            attachments = emptyList(),
            batchID = id,
            createdAt = Instant.parse("2026-09-05T06:32:00Z"),
            extensionVersion = "0.1.0 (1)",
            inputItemCount = 1,
            succeeded = true,
        )
        val file = directory.resolve(ImportDiagnostics.FILE_NAME)
        Files.writeString(file, diagnostics.encoded()!!)

        val decoded = ImportDiagnostics.decode(Files.readString(file))
        assertNotNull(decoded)
        assertEquals(id, decoded!!.batchID)
        assertEquals("0.1.0 (1)", decoded.extensionVersion)
        assertEquals(diagnostics, decoded)
    }

    @Test
    fun jsonUsesTheSwiftCodableShape() {
        val id = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e")
        val json = ImportDiagnostics(
            action = "workBuddy",
            attachments = listOf(
                AttachmentDiagnostic(
                    itemIndex = 0,
                    attachmentIndex = 1,
                    registeredTypeIdentifiers = listOf("public.zip-archive"),
                    hasSuggestedName = true,
                    suggestedNameExtension = "zip",
                    nameSource = NameSource.FILE_URL,
                    loadStrategy = "fileRepresentation",
                    byteCount = 4096,
                ),
            ),
            batchID = id,
            createdAt = Instant.parse("2026-09-05T06:32:00.789Z"),
            extensionVersion = null,
            inputItemCount = 2,
            succeeded = false,
        ).encoded()!!

        assertTrue(json.contains("\"batchID\": \"0F8FAD5B-D9CB-469F-A165-70867728950E\""), json)
        assertTrue(json.contains("\"createdAt\": \"2026-09-05T06:32:00Z\""), json)
        assertTrue(json.contains("\"nameSource\": \"fileURL\""), json)
        assertTrue(json.contains("\"schemaVersion\": 1"), json)
        assertTrue(json.contains("\"loadStrategy\": \"fileRepresentation\""), json)
        // nil 的可选字段在 Swift 中被省略。
        assertFalse(json.contains("extensionVersion"), json)
        assertFalse(json.contains("selectedTypeIdentifier"), json)
        assertFalse(json.contains("null"), json)
    }

    @Test
    fun decodesSwiftWrittenJson() {
        val swiftJson = """
            {
              "action" : "claude",
              "attachments" : [
                {
                  "attachmentIndex" : 0,
                  "byteCount" : 12,
                  "hasSuggestedName" : false,
                  "itemIndex" : 0,
                  "nameSource" : "temporaryFile",
                  "registeredTypeIdentifiers" : [ "com.pkware.zip-archive" ]
                }
              ],
              "batchID" : "0F8FAD5B-D9CB-469F-A165-70867728950E",
              "createdAt" : "2026-09-05T06:32:00Z",
              "inputItemCount" : 1,
              "schemaVersion" : 1,
              "succeeded" : true
            }
        """.trimIndent()
        val decoded = ImportDiagnostics.decode(swiftJson)!!
        assertEquals("claude", decoded.action)
        assertEquals(NameSource.TEMPORARY_FILE, decoded.attachments.single().nameSource)
        assertNull(decoded.extensionVersion)
        assertNull(ImportDiagnostics.decode("not json"))
    }

    @Test
    fun fileNameCarriesOutcomeAndUppercaseId() {
        val log = directory.resolve("d")
        val id = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e")
        DiagnosticsLog.record(record(succeeded = false, id = id), log)
        DiagnosticsLog.record(record(succeeded = true, id = id), log)
        val names = Files.list(log).use { s -> s.map { it.fileName.toString() }.sorted().toList() }
        assertEquals(
            listOf(
                "failed-0F8FAD5B-D9CB-469F-A165-70867728950E.json",
                "ok-0F8FAD5B-D9CB-469F-A165-70867728950E.json",
            ),
            names,
        )
    }

    @Test
    fun pruneDeletesTheOldestByModificationTime() {
        val log = directory.resolve("p")
        Files.createDirectories(log)
        val total = DiagnosticsLog.RETAINED_RECORDS + 3
        for (i in 0 until total) {
            val file = log.resolve("f$i.json")
            Files.writeString(file, "{}")
            Files.setLastModifiedTime(file, FileTime.fromMillis(1_700_000_000_000L + i * 1000L))
        }
        // 隐藏文件既不计数也不删除。
        Files.writeString(log.resolve(".hidden"), "x")

        DiagnosticsLog.prune(log)

        val names = Files.list(log).use { s -> s.map { it.fileName.toString() }.toList() }.toSet()
        assertTrue(".hidden" in names)
        assertEquals(DiagnosticsLog.RETAINED_RECORDS + 1, names.size)
        for (i in 0 until 3) assertFalse("f$i.json" in names, "oldest f$i should be pruned")
        for (i in 3 until total) assertTrue("f$i.json" in names)
    }

    @Test
    fun recordNeverThrowsWhenTheDirectoryIsUnusable() {
        val blocker = directory.resolve("file")
        Files.writeString(blocker, "x")
        // 目标目录的父级是普通文件：创建目录必然失败，但不能抛出。
        DiagnosticsLog.record(record(), blocker.resolve("sub"))
        assertTrue(Files.isRegularFile(blocker))
    }

    @Test
    fun noTemporaryFileLeftBehind() {
        val log = directory.resolve("t")
        DiagnosticsLog.record(record(), log)
        Files.list(log).use { s -> assertTrue(s.noneMatch { it.fileName.toString().endsWith(".tmp") }) }
    }
}
