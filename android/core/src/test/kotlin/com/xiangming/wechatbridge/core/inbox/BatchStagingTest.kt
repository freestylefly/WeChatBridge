package com.xiangming.wechatbridge.core.inbox

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.time.Instant
import java.util.UUID

class BatchStagingTest {
    private lateinit var temporary: TemporaryInbox

    @BeforeEach fun setUp() { temporary = TemporaryInbox() }
    @AfterEach fun tearDown() { temporary.tearDown() }

    // region Ported from BatchStagingTests.swift

    @Test
    fun commitMovesTheWholeBatchIntoReady() {
        val destination = temporary.commitBatch(listOf("聊天记录.zip"))

        assertTrue(destination.exists())
        assertEquals(temporary.inbox.ready.canonicalFile, destination.parentFile.canonicalFile)
        assertTrue(File(destination, "manifest.json").exists())
        // Nothing is left behind for the app to trip over.
        assertEquals(emptyList<String>(), temporary.inbox.staging.list()!!.toList())
    }

    @Test
    fun twoAttachmentsWithTheSameNameDoNotOverwriteEachOther() {
        temporary.commitBatch(listOf("聊天记录.zip", "聊天记录.zip"))

        val items = temporary.reader.loadBatches().flatMap { it.items }
        assertEquals(2, items.size)
        assertEquals(setOf("聊天记录.zip"), items.map { it.displayName }.toSet())
        assertEquals(2, items.map { it.file }.toSet().size)
        items.forEach { assertTrue(it.file.exists()) }
    }

    @Test
    fun discardedStagingIsNeverVisibleInReady() {
        val staging = BatchStaging.create(temporary.inbox)
        temporary.makeSourceFile("half.zip").copyTo(staging.destination(UUID.randomUUID(), "half.zip"))

        staging.discard()

        assertEquals(emptyList<ReadyBatch>(), temporary.reader.loadBatches())
        assertFalse(staging.directory.exists())
    }

    @Test
    fun anUncommittedBatchIsInvisibleEvenWithItsFilesInPlace() {
        val staging = BatchStaging.create(temporary.inbox)
        temporary.makeSourceFile("half.zip").copyTo(staging.destination(UUID.randomUUID(), "half.zip"))

        // The state a receiver killed mid-copy leaves behind.
        assertEquals(emptyList<ReadyBatch>(), temporary.reader.loadBatches())
    }

    @Test
    fun commitWritesDiagnosticsAlongsideTheManifest() {
        val staging = BatchStaging.create(temporary.inbox)
        val payload = """{"batchID":"${staging.batchId.toString().uppercase()}","extensionVersion":"0.1.0 (1)"}"""
        val destination = staging.commit(
            manifest = BatchManifest(staging.batchId, Instant.now(), emptyList()),
            diagnostics = payload.toByteArray(),
            intent = null,
            inbox = temporary.inbox,
        )

        assertEquals(payload, File(destination, BatchStaging.DIAGNOSTICS_FILE_NAME).readText())
    }

    @Test
    fun manifestSurvivesACodingRoundTrip() {
        val manifest = BatchManifest(
            batchId = UUID.randomUUID(),
            createdAt = Instant.ofEpochSecond(1_772_000_000),
            items = listOf(
                ManifestItem(
                    id = UUID.randomUUID(),
                    displayName = "聊天记录.zip",
                    relativePath = "items/x/聊天记录.zip",
                    contentType = "public.zip-archive",
                    byteCount = 4096,
                    itemIndex = 0,
                    attachmentIndex = 1,
                    loadStrategy = LoadStrategy.FILE_URL,
                ),
            ),
        )
        assertEquals(manifest, BatchManifest.decode(manifest.encode()))
    }

    // endregion

    // region Android additions

    @Test
    fun stagingAndReadyUseTheAndroidLayout() {
        val staging = BatchStaging.create(temporary.inbox)
        assertEquals(File(temporary.inbox.root, "staging/${staging.batchId.toString().uppercase()}"), staging.directory)
        assertTrue(File(staging.directory, "items").isDirectory)
        assertEquals(
            "items/${staging.batchId.toString().uppercase()}/a.zip",
            staging.relativePath(staging.batchId, "a.zip"),
        )
    }

    @Test
    fun aCommitThatFailsWritingTheManifestLeavesReadyEmpty() {
        val staging = BatchStaging.create(temporary.inbox)
        temporary.makeSourceFile("a.zip").copyTo(staging.destination(UUID.randomUUID(), "a.zip"))
        // A directory where the manifest should go makes the atomic rename fail.
        File(staging.directory, "manifest.json/blocker").mkdirs()

        assertThrows<Exception> {
            staging.commit(BatchManifest(staging.batchId, Instant.now(), emptyList()), null, null, temporary.inbox)
        }

        assertEquals(emptyList<String>(), temporary.inbox.ready.list()!!.toList())
        assertTrue(staging.directory.exists(), "debris stays in staging for pruning")
        assertEquals(emptyList<ReadyBatch>(), temporary.reader.loadBatches())
    }

    @Test
    fun aCommitThatFailsWritingTheIntentLeavesReadyEmpty() {
        val staging = BatchStaging.create(temporary.inbox)
        File(staging.directory, "intent.json/blocker").mkdirs()

        assertThrows<Exception> {
            staging.commit(
                BatchManifest(staging.batchId, Instant.now(), emptyList(), ShareAction.CLAUDE),
                null,
                BatchIntent(ShareAction.CLAUDE, Instant.now()),
                temporary.inbox,
            )
        }
        assertEquals(emptyList<String>(), temporary.inbox.ready.list()!!.toList())
    }

    @Test
    fun aFailingDiagnosticsWriteDoesNotCostTheBatch() {
        val staging = BatchStaging.create(temporary.inbox)
        File(staging.directory, "diagnostics.json/blocker").mkdirs()

        val destination = staging.commit(
            BatchManifest(staging.batchId, Instant.now(), emptyList()),
            "{}".toByteArray(),
            null,
            temporary.inbox,
        )
        assertTrue(File(destination, "manifest.json").isFile)
    }

    @Test
    fun aCommitNeverReplacesAnExistingReadyBatch() {
        val staging = BatchStaging.create(temporary.inbox)
        val existing = File(temporary.inbox.ready, staging.batchId.toString().uppercase()).apply { mkdirs() }

        assertThrows<FileAlreadyExistsException> {
            staging.commit(BatchManifest(staging.batchId, Instant.now(), emptyList()), null, null, temporary.inbox)
        }
        assertEquals(emptyList<String>(), existing.list()!!.toList())
        assertTrue(staging.directory.exists())
    }

    @Test
    fun commitLeavesNoTemporaryFilesBehind() {
        val destination = temporary.commitBatch(listOf("a.zip"), intent = BatchIntent(ShareAction.CODEX, Instant.now()))
        assertEquals(
            setOf("items", "manifest.json", "intent.json"),
            destination.list()!!.toSet(),
        )
    }

    @Test
    fun aDisplayNameThatLeavesItsDirectoryIsRefused() {
        val staging = BatchStaging.create(temporary.inbox)
        for (name in listOf("", ".", "..", "../x.zip", "a/b.zip", "a\u0000.zip")) {
            assertThrows<IllegalArgumentException>(name) { staging.destination(UUID.randomUUID(), name) }
        }
    }

    // endregion
}
