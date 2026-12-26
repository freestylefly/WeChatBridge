package com.xiangming.wechatbridge.core.inbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Instant

/** Ported from InboxReaderTests.swift. */
class InboxReaderTest {
    private lateinit var temporary: TemporaryInbox

    @BeforeEach fun setUp() { temporary = TemporaryInbox() }
    @AfterEach fun tearDown() { temporary.tearDown() }

    @Test
    fun batchesComeBackNewestFirst() {
        temporary.commitBatch(listOf("old.zip"), createdAt = Instant.ofEpochSecond(1_000_000))
        temporary.commitBatch(listOf("recent.zip"), createdAt = Instant.ofEpochSecond(2_000_000))

        assertEquals(
            listOf("recent.zip", "old.zip"),
            temporary.reader.loadBatches().map { it.items.firstOrNull()?.displayName },
        )
    }

    @Test
    fun aBatchWrittenByANewerSchemaIsSkippedRatherThanGuessedAt() {
        val destination = temporary.commitBatch(listOf("future.zip"))
        val file = File(destination, "manifest.json")
        val json = Json.parseToJsonElement(file.readText()).jsonObject
        file.writeText(JsonObject(json + ("schemaVersion" to JsonPrimitive(BatchManifest.CURRENT_SCHEMA_VERSION + 1))).toString())

        assertEquals(emptyList<ReadyBatch>(), temporary.reader.loadBatches())
    }

    @Test
    fun aManifestEntryWithoutItsFileIsNotAdvertised() {
        val destination = temporary.commitBatch(listOf("gone.zip", "kept.zip"))
        val gone = temporary.reader.loadBatches().flatMap { it.items }.first { it.displayName == "gone.zip" }
        assertTrue(gone.file.delete())

        assertEquals(listOf("kept.zip"), temporary.reader.loadBatches().flatMap { it.items }.map { it.displayName })
        assertTrue(destination.exists())
    }

    @Test
    fun removingOneItemRewritesTheManifestAndKeepsTheRest() {
        temporary.commitBatch(listOf("a.zip", "b.zip"))
        val first = temporary.reader.loadBatches().flatMap { it.items }.first { it.displayName == "a.zip" }

        temporary.reader.discard(first)

        assertEquals(listOf("b.zip"), temporary.reader.loadBatches().flatMap { it.items }.map { it.displayName })
        assertFalse(first.file.exists())
        assertFalse(first.file.parentFile.exists())
    }

    @Test
    fun removingTheLastItemRemovesTheBatchDirectory() {
        val destination = temporary.commitBatch(listOf("only.zip"))
        val item = temporary.reader.loadBatches().flatMap { it.items }.first()

        temporary.reader.discard(item)

        assertEquals(emptyList<ReadyBatch>(), temporary.reader.loadBatches())
        assertFalse(destination.exists())
    }

    @Test
    fun discardAllEmptiesReady() {
        temporary.commitBatch(listOf("a.zip"))
        temporary.commitBatch(listOf("b.zip", "c.zip"))

        temporary.reader.discardAll()

        assertEquals(emptyList<ReadyBatch>(), temporary.reader.loadBatches())
        assertEquals(emptyList<String>(), temporary.inbox.ready.list()!!.toList())
    }

    // region Android additions

    @Test
    fun aManifestNamingAnUnknownActionIsSkipped() {
        val destination = temporary.commitBatch(listOf("a.zip"))
        val file = File(destination, "manifest.json")
        val json = Json.parseToJsonElement(file.readText()).jsonObject
        file.writeText(JsonObject(json + ("action" to JsonPrimitive("teleport"))).toString())

        assertEquals(emptyList<ReadyBatch>(), temporary.reader.loadBatches())
    }

    @Test
    fun anItemPathThatEscapesTheBatchIsNotFollowed() {
        val destination = temporary.commitBatch(listOf("a.zip"))
        File(temporary.inbox.root, "outside.zip").writeText("x")
        val file = File(destination, "manifest.json")
        val manifest = BatchManifest.decode(file.readBytes())
        val escaped = manifest.items[0].copy(relativePath = "../../outside.zip")
        file.writeBytes(manifest.copy(items = manifest.items + escaped.copy(id = java.util.UUID.randomUUID())).encode())

        assertEquals(listOf("a.zip"), temporary.reader.loadBatches().flatMap { it.items }.map { it.displayName })
    }

    @Test
    fun aHiddenEntryInReadyIsIgnored() {
        File(temporary.inbox.ready, ".DS_Store").writeText("x")
        temporary.commitBatch(listOf("a.zip"))

        assertEquals(1, temporary.reader.loadBatches().size)
        assertEquals(1, temporary.reader.pruneHistory(java.time.Duration.ofSeconds(1), Instant.ofEpochSecond(4_000_000_000)))
        assertTrue(File(temporary.inbox.ready, ".DS_Store").exists())
    }

    // endregion
}
