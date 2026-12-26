package com.xiangming.wechatbridge.core.inbox

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Ported from InboxMaintenanceTests.swift. Not ported here:
 * `testSharedStorageUsesTheProvidedRoot` (App Group fallback, absent on
 * Android) and `testDiagnosticsLogKeepsOnlyTheMostRecentRecords` (DiagnosticsLog
 * belongs to core/util).
 */
class InboxMaintenanceTest {
    private lateinit var temporary: TemporaryInbox

    @BeforeEach fun setUp() { temporary = TemporaryInbox() }
    @AfterEach fun tearDown() { temporary.tearDown() }

    @Test
    fun pruningRemovesOnlyStagingOlderThanTheWindow() {
        val stale = BatchStaging.create(temporary.inbox)
        val fresh = BatchStaging.create(temporary.inbox)
        TemporaryInbox.setModificationTime(Instant.now() - Duration.ofHours(1), stale.directory)

        val removed = temporary.inbox.pruneStaging(Duration.ofMinutes(30))

        assertEquals(1, removed)
        assertFalse(stale.directory.exists())
        assertTrue(fresh.directory.exists())
    }

    @Test
    fun anOldDirectoryStillBeingWrittenIntoIsNotPruned() {
        // A 1 GB copy only touches the file being written; judging by the
        // parent's timestamp would delete a share that is still arriving.
        val staging = BatchStaging.create(temporary.inbox)
        TemporaryInbox.setModificationTime(Instant.now() - Duration.ofHours(1), staging.directory)
        temporary.makeSourceFile("big.zip").copyTo(staging.destination(UUID.randomUUID(), "big.zip"))

        assertEquals(0, temporary.inbox.pruneStaging(Duration.ofMinutes(30)))
        assertTrue(staging.directory.exists())
    }

    @Test
    fun pruningLeavesReadyBatchesAlone() {
        val destination = temporary.commitBatch(listOf("kept.zip"))
        TemporaryInbox.setModificationTime(Instant.now() - Duration.ofDays(1), destination)

        temporary.inbox.pruneStaging(Duration.ofSeconds(60))

        assertEquals(1, temporary.reader.loadBatches().size)
    }

    // region Android additions

    @Test
    fun theDefaultStagingLifetimeIsThirtyMinutesMeasuredFromTheInjectedNow() {
        val staging = BatchStaging.create(temporary.inbox)
        val touched = Instant.ofEpochSecond(1_772_000_000)
        TemporaryInbox.setModificationTime(touched, staging.directory)

        assertEquals(0, temporary.inbox.pruneStaging(now = touched + Duration.ofMinutes(30)))
        assertTrue(staging.directory.exists())
        assertEquals(1, temporary.inbox.pruneStaging(now = touched + Duration.ofMinutes(31)))
        assertFalse(staging.directory.exists())
    }

    @Test
    fun pruningStagingDoesNotFollowSymlinksOutOfTheInbox() {
        val outside = File(temporary.root, "outside").apply { mkdirs() }
        val precious = File(outside, "precious.txt").apply { writeText("keep") }
        val staging = BatchStaging.create(temporary.inbox)
        java.nio.file.Files.createSymbolicLink(File(staging.directory, "link").toPath(), outside.toPath())
        TemporaryInbox.setModificationTime(Instant.ofEpochSecond(1_000), staging.directory)

        assertEquals(1, temporary.inbox.pruneStaging(now = Instant.ofEpochSecond(4_000_000_000)))
        assertFalse(staging.directory.exists())
        assertTrue(precious.exists())
    }

    @Test
    fun prepareDirectoriesCreatesTheAndroidLayout() {
        val inbox = Inbox(File(temporary.root, "fresh/inbox"))
        inbox.prepareDirectories()
        assertEquals(setOf("staging", "ready", "diagnostics"), inbox.root.list()!!.toSet())
    }

    // endregion
}
