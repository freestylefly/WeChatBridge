package com.xiangming.wechatbridge.core.inbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Ported from BatchStateTests.swift: what became of a share, all of it on disk. */
class BatchStateTest {
    private lateinit var temporary: TemporaryInbox

    @BeforeEach fun setUp() { temporary = TemporaryInbox() }
    @AfterEach fun tearDown() { temporary.tearDown() }

    // region Manifest

    @Test
    fun aManifestWithoutAnActionFieldReadsAsClipboard() {
        val directory = temporary.commitBatch(listOf("旧的.zip"), action = ShareAction.CLAUDE)
        editManifest(directory) { it - "action" }

        val batch = checkNotNull(temporary.reader.loadBatches().firstOrNull())
        assertEquals(ShareAction.CLIPBOARD, batch.action)
        assertEquals(listOf(ShareAction.CLIPBOARD), batch.items.map { it.action })
    }

    @Test
    fun anActionSurvivesTheManifestRoundTrip() {
        val manifest = BatchManifest(UUID.randomUUID(), Instant.ofEpochSecond(1_772_000_000), emptyList(), ShareAction.CODEX)
        assertEquals(manifest, BatchManifest.decode(manifest.encode()))
    }

    @Test
    fun aLegacyShelfActionDecodesAsClipboard() {
        assertEquals(ShareAction.CLIPBOARD, inboxJson.decodeFromString(ShareAction.serializer(), "\"shelf\""))
    }

    // endregion

    // region Initialisation

    @Test
    fun aForwardBatchStartsWithoutAnOutcome() {
        temporary.commitBatch(listOf("a.zip"), action = ShareAction.CLAUDE)

        val batch = checkNotNull(temporary.reader.loadBatches().firstOrNull())
        assertNull(batch.outcome)
        assertTrue(File(batch.directory, BatchState.FILE_NAME).exists(), "the state must be on disk")
    }

    @Test
    fun aBatchIsOnlyEverFirstSeenOnce() {
        temporary.commitBatch(listOf("a.zip"), action = ShareAction.CLAUDE)

        assertEquals(listOf(true), temporary.reader.loadBatches().map { it.isFirstSeen })
        assertEquals(listOf(false), temporary.reader.loadBatches().map { it.isFirstSeen })
    }

    @Test
    fun aClipboardOutcomeUsesTheShareTime() {
        val created = Instant.ofEpochSecond(1_700_000_000)
        temporary.commitBatch(listOf("a.zip"), createdAt = created, action = ShareAction.CLIPBOARD)

        val batch = checkNotNull(temporary.reader.loadBatches().firstOrNull())
        assertEquals(BatchOutcome.Kind.COPIED, batch.outcome?.kind)
        assertEquals(created, batch.outcome?.at)
    }

    // endregion

    // region Outcome

    @Test
    fun anOutcomeSurvivesAReload() {
        temporary.commitBatch(listOf("a.zip"), action = ShareAction.CLIPBOARD)
        val batch = temporary.reader.loadBatches().first()
        val at = Instant.ofEpochSecond(1_772_000_000)

        temporary.reader.recordOutcome(BatchOutcome(BatchOutcome.Kind.COPIED, at = at), batch.id)

        val reloaded = temporary.reader.loadBatches().first()
        assertEquals(BatchOutcome.Kind.COPIED, reloaded.outcome?.kind)
        assertEquals(at, reloaded.outcome?.at)
        assertNull(reloaded.outcome?.detail)
    }

    @Test
    fun trashingOneItemKeepsTheRest() {
        temporary.commitBatch(listOf("a.zip", "b.zip"), action = ShareAction.CLAUDE)
        val batch = temporary.reader.loadBatches().first()

        temporary.reader.discard(batch.items[0])

        assertEquals(listOf("b.zip"), temporary.reader.loadBatches().first().items.map { it.displayName })
    }

    // endregion

    // region Pruning

    @Test
    fun pruningRemovesOnlyBatchesPastTheWindow() {
        val now = Instant.now()
        val week = Duration.ofDays(7)
        temporary.commitBatch(listOf("old.zip"), createdAt = now - week - Duration.ofSeconds(60), action = ShareAction.CLAUDE)
        temporary.commitBatch(listOf("fresh.zip"), createdAt = now - Duration.ofSeconds(60), action = ShareAction.CLAUDE)

        assertEquals(1, temporary.reader.pruneHistory(week, now))
        assertEquals(listOf("fresh.zip"), temporary.reader.loadBatches().flatMap { it.items }.map { it.displayName })
    }

    @Test
    fun aBatchExactlyAtTheWindowIsKept() {
        val now = Instant.ofEpochSecond(1_772_000_000)
        val day = Duration.ofDays(1)
        temporary.commitBatch(listOf("edge.zip"), createdAt = now - day, action = ShareAction.CODEX)

        assertEquals(0, temporary.reader.pruneHistory(day, now))
        assertEquals(1, temporary.reader.loadBatches().size)
    }

    @Test
    fun aZeroWindowMeansKeepForever() {
        temporary.commitBatch(listOf("ancient.zip"), createdAt = Instant.EPOCH, action = ShareAction.CLIPBOARD)

        assertEquals(0, temporary.reader.pruneHistory(Duration.ZERO))
        assertEquals(1, temporary.reader.loadBatches().size)
    }

    // endregion

    // region Legacy manifests

    @Test
    fun aLegacyManifestWithALiveIntentUsesThatIntent() {
        val directory = temporary.commitBatch(
            listOf("转发过的.zip"),
            action = ShareAction.CLAUDE,
            intent = BatchIntent(ShareAction.CLAUDE, Instant.now()),
        )
        editManifest(directory) { it - "action" }

        assertEquals(ShareAction.CLAUDE, temporary.reader.loadBatches().first().action)
    }

    @Test
    fun theResolvedActionOutlivesTheConsumedIntent() {
        val directory = temporary.commitBatch(
            listOf("转发过的.zip"),
            action = ShareAction.CODEX,
            intent = BatchIntent(ShareAction.CODEX, Instant.now()),
        )
        editManifest(directory) { it - "action" }

        val batch = temporary.reader.loadBatches().first()
        temporary.reader.consumeIntent(batch.id)

        assertEquals(ShareAction.CODEX, temporary.reader.loadBatches().first().action)
    }

    // endregion

    // region Debris

    @Test
    fun anUnreadableBatchIsSweptOnceItAges() {
        val directory = temporary.commitBatch(listOf("坏掉的.zip"), action = ShareAction.CLIPBOARD)
        File(directory, "manifest.json").writeText("{")

        val later = Instant.now() + Duration.ofHours(1)
        assertEquals(1, temporary.reader.pruneHistory(Duration.ofSeconds(60), later))
        assertFalse(directory.exists())
    }

    @Test
    fun aBatchFromANewerSchemaIsNeverSwept() {
        val directory = temporary.commitBatch(listOf("未来的.zip"), createdAt = Instant.EPOCH, action = ShareAction.CLIPBOARD)
        editManifest(directory) { JsonObject(it + ("schemaVersion" to JsonPrimitive(BatchManifest.CURRENT_SCHEMA_VERSION + 1))) }

        assertEquals(0, temporary.reader.pruneHistory(Duration.ofSeconds(60), Instant.now() + Duration.ofHours(1)))
        assertTrue(directory.exists())
    }

    @Test
    fun countingBytesDoesNotSpendTheFirstSeenSignal() {
        temporary.commitBatch(listOf("未读的.zip"), action = ShareAction.CLIPBOARD)

        assertEquals(16L, temporary.reader.totalByteCount())
        assertEquals(0, temporary.reader.pruneHistory(Duration.ofDays(1)))
        assertEquals(true, temporary.reader.loadBatches().first().isFirstSeen)
    }

    // endregion

    // region Size

    @Test
    fun totalByteCountAddsUpEveryBatch() {
        temporary.commitBatch(listOf("a.zip", "b.zip"), action = ShareAction.CLIPBOARD)
        temporary.commitBatch(listOf("c.zip"), action = ShareAction.CODEX)

        assertEquals(48L, temporary.reader.totalByteCount())
    }

    @Test
    fun totalByteCountIsZeroOnAnEmptyInbox() {
        assertEquals(0L, temporary.reader.totalByteCount())
    }

    // endregion

    // region Android additions

    @Test
    fun anExpiredRequestIsConsumedAndReportedAsExpired() {
        val requested = Instant.ofEpochSecond(1_772_000_000)
        val directory = temporary.commitBatch(
            listOf("a.zip"),
            action = ShareAction.CLAUDE,
            intent = BatchIntent(ShareAction.CLAUDE, requested),
        )
        val id = temporary.batchId(directory)

        val consumed = temporary.reader.consumeIntent(id, requested + Duration.ofSeconds(90))
        assertEquals(ConsumedIntent.Expired(BatchIntent(ShareAction.CLAUDE, requested)), consumed)
        assertFalse(File(directory, BatchIntent.FILE_NAME).exists())
        assertEquals(ConsumedIntent.None, temporary.reader.consumeIntent(id, requested))
    }

    @Test
    fun aFreshRequestIsReadyAndCarriesItsTarget() {
        val requested = Instant.ofEpochSecond(1_772_000_000)
        val intent = BatchIntent(ShareAction.CUSTOM, requested, "com.example.cursor", "Cursor")
        val directory = temporary.commitBatch(listOf("a.zip"), action = ShareAction.CUSTOM, intent = intent)

        val first = temporary.reader.loadBatches().first()
        assertEquals("Cursor", first.targetName)
        val consumed = temporary.reader.consumeIntent(temporary.batchId(directory), requested + Duration.ofSeconds(89))
        assertEquals(ConsumedIntent.Ready(intent), consumed)
        assertEquals(ShareAction.CUSTOM, consumed.action)
    }

    @Test
    fun recordingAnOutcomeWithoutATargetKeepsTheOneAlreadyWritten() {
        val directory = temporary.commitBatch(listOf("a.zip"), action = ShareAction.CUSTOM)
        val id = temporary.batchId(directory)
        val at = Instant.ofEpochSecond(1_772_000_000)

        temporary.reader.recordOutcome(BatchOutcome(BatchOutcome.Kind.DELIVERED, at = at), id, targetName = "Cursor")
        temporary.reader.recordOutcome(BatchOutcome(BatchOutcome.Kind.FAILED, "没装", at), id)

        val state = checkNotNull(temporary.reader.state(id))
        assertEquals("Cursor", state.targetName)
        assertEquals(BatchOutcome(BatchOutcome.Kind.FAILED, "没装", at), state.outcome)
    }

    @Test
    fun recordingContextLeavesOtherFieldsAlone() {
        val directory = temporary.commitBatch(listOf("a.zip"), action = ShareAction.CODEX)
        val id = temporary.batchId(directory)

        temporary.reader.recordContext(id, chatName = "产品群", sceneId = "s1", sceneName = "周报")
        temporary.reader.recordContext(id, sceneName = "日报")

        val batch = temporary.reader.loadBatches().first()
        assertEquals("产品群", batch.chatName)
        assertEquals("s1", batch.sceneId)
        assertEquals("日报", batch.sceneName)
        assertEquals(ShareAction.CODEX, batch.action)
    }

    @Test
    fun recordingOnAMissingBatchFailsClosed() {
        val error = org.junit.jupiter.api.assertThrows<InboxException.ManifestUnreadable> {
            temporary.reader.recordOutcome(BatchOutcome(BatchOutcome.Kind.COPIED, at = Instant.EPOCH), UUID.randomUUID())
        }
        assertEquals(InboxException.Kind.MANIFEST_UNREADABLE, error.kind)
    }

    @Test
    fun anUnfinishedCollectionAndProtectedBatchesAreNeverPruned() {
        val old = Instant.EPOCH
        temporary.commitBatch(listOf("collect.zip"), createdAt = old, action = ShareAction.COLLECT)
        val protectedDir = temporary.commitBatch(listOf("protected.zip"), createdAt = old, action = ShareAction.CODEX)
        temporary.commitBatch(listOf("gone.zip"), createdAt = old, action = ShareAction.CODEX)

        assertEquals(
            1,
            temporary.reader.pruneHistory(
                retentionDays = 7,
                now = Instant.ofEpochSecond(1_772_000_000),
                excluding = setOf(temporary.batchId(protectedDir)),
            ),
        )
        assertEquals(
            setOf("collect.zip", "protected.zip"),
            temporary.reader.loadBatches().flatMap { it.items }.map { it.displayName }.toSet(),
        )
        assertEquals(0, temporary.reader.pruneHistory(retentionDays = 0, now = Instant.MAX))
    }

    @Test
    fun aRetiredShelvedOutcomeReadsAsExpired() {
        val state = BatchState.decode(
            """{"schemaVersion":1,"outcome":{"kind":"shelved","at":"2026-02-25T06:13:20Z"}}""".toByteArray(),
        )
        assertEquals(BatchOutcome.Kind.EXPIRED, state.outcome?.kind)
    }

    // endregion

    private fun editManifest(directory: File, edit: (JsonObject) -> Map<String, kotlinx.serialization.json.JsonElement>) {
        val file = File(directory, "manifest.json")
        val json = Json.parseToJsonElement(file.readText()).jsonObject
        file.writeText(JsonObject(edit(json)).toString())
    }
}
