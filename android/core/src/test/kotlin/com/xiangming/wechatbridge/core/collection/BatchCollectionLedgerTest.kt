package com.xiangming.wechatbridge.core.collection

import com.xiangming.wechatbridge.core.collection.BatchCollection.Status
import com.xiangming.wechatbridge.core.collection.BatchCollectionException.Failure
import com.xiangming.wechatbridge.core.inbox.BatchOutcome
import com.xiangming.wechatbridge.core.inbox.ShareAction
import com.xiangming.wechatbridge.core.inbox.TemporaryInbox
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Port of `BatchCollectionTests.swift` plus Kotlin-side coverage. */
class BatchCollectionLedgerTest {
    private lateinit var temp: TemporaryInbox

    @BeforeEach fun setUp() { temp = TemporaryInbox() }
    @AfterEach fun tearDown() { temp.tearDown() }

    private val ledgerFile: File get() = File(temp.inbox.root, "collections.json")

    private fun failure(block: () -> Unit): Failure = assertThrows<BatchCollectionException>(block).failure

    // ---- Swift tests ----

    @Test
    fun olderLedgerWithoutDefaultConversationStillLoads() {
        val ledger = BatchCollectionLedger()
        val id = ledger.append(UUID.randomUUID())
        ledger.setDefaultChatName(id, "研发群")
        ledger.save(ledgerFile)
        val json = Json.parseToJsonElement(ledgerFile.readText()).jsonObject
        val groups = json.getValue("collections").jsonArray.map { group ->
            JsonObject(group.jsonObject.filterKeys { it != "defaultChatName" })
        }
        ledgerFile.writeText(JsonObject(json + ("collections" to JsonArray(groups))).toString())
        val restored = BatchCollectionLedger.load(ledgerFile)
        assertEquals(id, restored.current?.id)
        assertNull(restored.current?.defaultChatName)
    }

    @Test
    fun deliveryFreezesMembersAndLaterShareStartsNewCollection() {
        val ledger = BatchCollectionLedger()
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val third = UUID.randomUUID()
        val group = ledger.append(first)
        assertEquals(group, ledger.append(second))
        assertEquals(listOf(first, second), ledger.beginDelivery(group))
        assertEquals(Failure.BUSY, failure { ledger.remove(first, group) })
        val next = ledger.append(third)
        assertNotEquals(group, next)
        assertEquals(listOf(third), ledger.current?.batchIDs)
        ledger.finishDelivery(group, succeeded = false, target = "Codex", detail = "failure")
        assertEquals(Status.RETRY, ledger.collections.first().status)
        assertEquals(setOf(first, second, third), ledger.protectedBatchIDs)
    }

    @Test
    fun restartRecoversInterruptedDeliveryWithoutReplayingOrRecollecting() {
        var ledger = BatchCollectionLedger()
        val first = UUID.randomUUID()
        val removed = UUID.randomUUID()
        val id = ledger.append(first)
        ledger.append(removed)
        val position = ledger.remove(removed, id)
        ledger.save(ledgerFile)
        ledger = BatchCollectionLedger.load(ledgerFile)
        ledger.append(removed)
        assertEquals(listOf(first), ledger.current?.batchIDs)
        ledger.restore(removed, id, position)
        ledger.beginDelivery(id)
        ledger.save(ledgerFile)
        ledger = BatchCollectionLedger.load(ledgerFile)
        ledger.recoverInterruptedDeliveries()
        assertEquals(Status.RETRY, ledger.collections.first().status)
        assertEquals(BatchCollectionLedger.INTERRUPTED_DETAIL, ledger.collections.first().detail)
        assertNull(ledger.current)
        assertEquals(listOf(first, removed), ledger.collections.first().batchIDs)
    }

    @Test
    fun resumingDraftParksTheOtherActiveGroup() {
        val ledger = BatchCollectionLedger()
        val first = ledger.append(UUID.randomUUID())
        ledger.parkCurrent()
        val second = ledger.append(UUID.randomUUID())
        ledger.resume(first)
        assertEquals(first, ledger.current?.id)
        assertEquals(Status.DRAFT, ledger.collections.first { it.id == second }.status)
    }

    @Test
    fun retentionDoesNotDeleteUnfinishedOrUnclaimedCollections() {
        val old = Instant.now().minusSeconds(10_000)
        val unclaimed = temp.commitBatch(listOf("video.zip"), createdAt = old, action = ShareAction.COLLECT)
        val protected = temp.commitBatch(listOf("protected.zip"), createdAt = old, action = ShareAction.COLLECT)
        val finished = temp.commitBatch(listOf("finished.zip"), createdAt = old, action = ShareAction.COLLECT)
        for (directory in listOf(protected, finished)) {
            temp.reader.recordOutcome(BatchOutcome(BatchOutcome.Kind.DELIVERED, at = old), temp.batchId(directory))
        }
        assertEquals(
            1,
            temp.reader.pruneHistory(Duration.ofSeconds(60), excluding = setOf(temp.batchId(protected))),
        )
        assertTrue(unclaimed.exists())
        assertTrue(protected.exists())
        assertFalse(finished.exists())
    }

    @Test
    fun corruptLedgerFailsClosedAndCollectionHasNoPasteIntent() {
        ledgerFile.writeText("{invalid")
        assertThrows<SerializationException> { BatchCollectionLedger.load(ledgerFile) }
        assertFalse(ShareAction.COLLECT.needsIntent)
        val directory = temp.commitBatch(listOf("original.zip"), action = ShareAction.COLLECT)
        val batch = checkNotNull(temp.reader.batch(directory))
        assertNull(batch.outcome)
    }

    // ---- Kotlin-side coverage ----

    @Test
    fun protectedIdsFeedPruneHistoryEndToEnd() {
        val old = Instant.now().minusSeconds(10_000)
        val ledger = BatchCollectionLedger()
        val held = temp.commitBatch(listOf("held.zip"), createdAt = old, action = ShareAction.COLLECT)
        val delivered = temp.commitBatch(listOf("delivered.zip"), createdAt = old, action = ShareAction.COLLECT)
        val heldId = temp.batchId(held)
        val deliveredId = temp.batchId(delivered)
        ledger.append(heldId)
        val group = ledger.append(deliveredId)
        ledger.remove(heldId, group)
        ledger.parkCurrent()
        val other = ledger.append(UUID.randomUUID())
        assertNotEquals(group, other)
        // `held` was detached from the only group that listed it: nothing protects it now.
        assertEquals(setOf(deliveredId), ledger.collections.first { it.id == group }.batchIDs.toSet())
        ledger.beginDelivery(group)
        ledger.finishDelivery(group, succeeded = true, target = "Codex", detail = "")
        val outcome = BatchOutcome(BatchOutcome.Kind.DELIVERED, at = old)
        temp.reader.recordOutcome(outcome, heldId)
        temp.reader.recordOutcome(outcome, deliveredId)
        assertFalse(deliveredId in ledger.protectedBatchIDs)
        assertEquals(2, temp.reader.pruneHistory(Duration.ofSeconds(60), excluding = ledger.protectedBatchIDs))
        assertFalse(held.exists())
        assertFalse(delivered.exists())
    }

    @Test
    fun appendIsIdempotentAndDetachedBatchIsNotRecollected() {
        val ledger = BatchCollectionLedger()
        val a = UUID.randomUUID()
        val group = ledger.append(a)
        assertEquals(group, ledger.append(a))
        assertEquals(listOf(a), ledger.current?.batchIDs)
        ledger.remove(a, group)
        assertEquals(Status.DRAFT, ledger.collections.single().status)
        // Seen but detached: reports the batch's own id and creates nothing.
        assertEquals(a, ledger.append(a))
        assertNull(ledger.current)
        assertEquals(setOf(a), ledger.seenBatchIDs)
    }

    @Test
    fun removeMissingMemberAndRestoreRules() {
        val ledger = BatchCollectionLedger()
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val group = ledger.append(a)
        ledger.append(b)
        assertEquals(Failure.MISSING, failure { ledger.remove(UUID.randomUUID(), group) })
        assertEquals(Failure.MISSING, failure { ledger.remove(a, UUID.randomUUID()) })
        assertEquals(Failure.BUSY, failure { ledger.restore(a, group, 0) })
        val position = ledger.remove(a, group)
        assertEquals(0, position)
        ledger.restore(a, group, 99) // clamped to the end
        assertEquals(listOf(b, a), ledger.current?.batchIDs)
        ledger.remove(b, group)
        ledger.remove(a, group)
        assertEquals(Status.DRAFT, ledger.collections.single().status)
        ledger.restore(b, group, -5) // clamped to the start
        assertEquals(listOf(b), ledger.collections.single().batchIDs)
    }

    @Test
    fun emptyGroupCannotBeResumedOrDelivered() {
        val ledger = BatchCollectionLedger()
        val group = ledger.append(UUID.randomUUID())
        ledger.remove(checkNotNull(ledger.current).batchIDs.single(), group)
        assertEquals(Failure.EMPTY, failure { ledger.resume(group) })
        assertEquals(Failure.EMPTY, failure { ledger.beginDelivery(group) })
    }

    @Test
    fun deliveringGroupRejectsEditsAndFinishNeedsDelivering() {
        val ledger = BatchCollectionLedger()
        val group = ledger.append(UUID.randomUUID())
        assertEquals(Failure.MISSING, failure { ledger.finishDelivery(group, true, "x", "y") })
        ledger.beginDelivery(group)
        assertEquals(Failure.BUSY, failure { ledger.rename(group, "n") })
        assertEquals(Failure.BUSY, failure { ledger.resume(group) })
        assertEquals(Failure.BUSY, failure { ledger.forget(group) })
        assertEquals(Failure.BUSY, failure { ledger.setDefaultChatName(group, "g") })
        ledger.finishDelivery(group, succeeded = true, target = "Codex", detail = "ok", scene = "总结")
        val done = ledger.collections.single()
        assertEquals(Status.DELIVERED, done.status)
        assertEquals("Codex", done.targetName)
        assertEquals("ok", done.detail)
        assertEquals("总结", done.sceneName)
        assertTrue(ledger.protectedBatchIDs.isEmpty())
        // Not delivering any more: a second finish is refused.
        assertEquals(Failure.MISSING, failure { ledger.finishDelivery(group, true, "x", "y") })
    }

    @Test
    fun retryGroupCanBeResumedAndClearsDetail() {
        val ledger = BatchCollectionLedger()
        val group = ledger.append(UUID.randomUUID())
        ledger.beginDelivery(group)
        ledger.finishDelivery(group, succeeded = false, target = "Codex", detail = "boom")
        assertEquals("boom", ledger.collections.single().detail)
        ledger.resume(group)
        assertEquals(Status.COLLECTING, ledger.collections.single().status)
        assertNull(ledger.collections.single().detail)
    }

    @Test
    fun renameTrimsAndCapsAtOneHundredTwentyCharacters() {
        val ledger = BatchCollectionLedger()
        val group = ledger.append(UUID.randomUUID())
        ledger.rename(group, "  \u00A0周报 \n")
        assertEquals("周报", ledger.current?.name)
        ledger.rename(group, "字".repeat(200))
        assertEquals(120, ledger.current?.name?.length)
        // Grapheme clusters are kept whole: 119 characters + one family emoji.
        val family = "👨‍👩‍👧"
        ledger.rename(group, "a".repeat(119) + family + "tail")
        assertEquals("a".repeat(119) + family, ledger.current?.name)
        assertEquals(Failure.INVALID, failure { ledger.setDefaultChatName(group, " \n ") })
        ledger.setDefaultChatName(group, "  研发群 ")
        assertEquals("研发群", ledger.current?.defaultChatName)
    }

    @Test
    fun forgetDropsGroupButKeepsSeenIds() {
        val ledger = BatchCollectionLedger()
        val a = UUID.randomUUID()
        val group = ledger.append(a)
        ledger.forget(group)
        assertTrue(ledger.collections.isEmpty())
        assertEquals(setOf(a), ledger.seenBatchIDs)
        assertEquals(a, ledger.append(a))
        assertNull(ledger.current)
        assertEquals(Failure.MISSING, failure { ledger.forget(group) })
    }

    @Test
    fun missingFileIsEmptyLedgerAndCopyIsIndependent() {
        val empty = BatchCollectionLedger.load(File(temp.root, "nope.json"))
        assertEquals(BatchCollectionLedger(), empty)
        val ledger = BatchCollectionLedger()
        ledger.append(UUID.randomUUID())
        val snapshot = ledger.copy()
        assertEquals(ledger, snapshot)
        ledger.parkCurrent()
        assertNotEquals(ledger, snapshot)
        assertEquals(Status.COLLECTING, snapshot.current?.status)
    }

    @Test
    fun saveRoundTripKeepsEverythingAndRestrictsPermissions() {
        val ledger = BatchCollectionLedger()
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val at = Instant.parse("2026-03-04T05:06:07Z")
        val group = ledger.append(a, at)
        ledger.append(b)
        ledger.rename(group, "周报")
        ledger.setDefaultChatName(group, "研发群")
        ledger.beginDelivery(group)
        ledger.finishDelivery(group, succeeded = false, target = "Codex", detail = "失败", scene = "总结")
        ledger.save(ledgerFile)
        assertEquals(ledger, BatchCollectionLedger.load(ledgerFile))
        assertEquals(at, BatchCollectionLedger.load(ledgerFile).collections.single().createdAt)
        val permissions = java.nio.file.Files.getPosixFilePermissions(ledgerFile.toPath())
        assertEquals(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"), permissions)
    }

    // ---- Validation, fail closed ----

    private val idA = "11111111-1111-1111-1111-111111111111"
    private val idB = "22222222-2222-2222-2222-222222222222"
    private val idC = "33333333-3333-3333-3333-333333333333"

    private fun ledgerJson(
        collections: String,
        seen: String = "\"$idA\", \"$idB\", \"$idC\"",
        schema: Int = 1,
    ) = """{"schemaVersion": $schema, "collections": [$collections], "seenBatchIDs": [$seen]}"""

    private fun group(id: String, members: String, status: String = "draft") = """
        {"id": "$id", "createdAt": "2026-03-04T05:06:07Z", "name": "", "batchIDs": [$members], "status": "$status"}
    """.trimIndent()

    @Test
    fun inconsistentLedgersFailClosed() {
        val g1 = "AAAAAAAA-0000-0000-0000-000000000001"
        val g2 = "AAAAAAAA-0000-0000-0000-000000000002"
        val bad = listOf(
            ledgerJson(group(g1, "\"$idA\""), schema = 2),
            ledgerJson(group(g1, "\"$idA\"") + "," + group(g1, "\"$idB\"")),
            ledgerJson(group(g1, "\"$idA\"") + "," + group(g2, "\"$idA\"")),
            ledgerJson(group(g1, "\"$idA\", \"$idA\"")),
            ledgerJson(group(g1, "\"$idA\""), seen = "\"$idB\""),
            ledgerJson(group(g1, "\"$idA\"", "collecting") + "," + group(g2, "\"$idB\"", "collecting")),
        )
        for (text in bad) {
            ledgerFile.writeText(text)
            assertEquals(Failure.INVALID, failure { BatchCollectionLedger.load(ledgerFile) }, text)
        }
    }

    @Test
    fun incompleteOrMistypedJsonFailsClosed() {
        val g1 = "AAAAAAAA-0000-0000-0000-000000000001"
        val bad = listOf(
            """{"schemaVersion": 1, "collections": []}""",
            """{"collections": [], "seenBatchIDs": []}""",
            ledgerJson(group(g1, "\"$idA\"", "paused")),
            ledgerJson(group(g1, "\"not-a-uuid\"")),
            ledgerJson("""{"id": "$g1", "createdAt": 1000.0, "name": "", "batchIDs": [], "status": "draft"}"""),
            ledgerJson("""{"id": "$g1", "createdAt": "2026-03-04T05:06:07Z", "batchIDs": [], "status": "draft"}"""),
            "[]",
        )
        for (text in bad) {
            ledgerFile.writeText(text)
            assertThrows<SerializationException>(text) { BatchCollectionLedger.load(ledgerFile) }
        }
    }

    // ---- Swift interop ----

    /** `collections.json` exactly as Swift's `BatchManifest.encoder()` writes it. */
    private val swiftLedger = """
        {
          "collections" : [
            {
              "batchIDs" : [
                "11111111-1111-1111-1111-111111111111",
                "22222222-2222-2222-2222-222222222222"
              ],
              "createdAt" : "2026-03-04T05:06:07Z",
              "defaultChatName" : "研发群",
              "detail" : "failure",
              "id" : "AAAAAAAA-0000-0000-0000-000000000001",
              "name" : "周报",
              "sceneName" : "总结",
              "status" : "retry",
              "targetName" : "Codex"
            },
            {
              "batchIDs" : [
                "33333333-3333-3333-3333-333333333333"
              ],
              "createdAt" : "2026-03-05T00:00:00Z",
              "id" : "AAAAAAAA-0000-0000-0000-000000000002",
              "name" : "",
              "status" : "collecting"
            }
          ],
          "schemaVersion" : 1,
          "seenBatchIDs" : [
            "11111111-1111-1111-1111-111111111111",
            "22222222-2222-2222-2222-222222222222",
            "33333333-3333-3333-3333-333333333333",
            "44444444-4444-4444-4444-444444444444"
          ]
        }
    """.trimIndent()

    @Test
    fun decodesLedgerWrittenBySwift() {
        val ledger = BatchCollectionLedger.decode(swiftLedger)
        val (retry, open) = ledger.collections
        assertEquals(UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001"), retry.id)
        assertEquals(Instant.parse("2026-03-04T05:06:07Z"), retry.createdAt)
        assertEquals(Status.RETRY, retry.status)
        assertEquals("周报", retry.name)
        assertEquals("Codex", retry.targetName)
        assertEquals("failure", retry.detail)
        assertEquals("总结", retry.sceneName)
        assertEquals("研发群", retry.defaultChatName)
        assertEquals(2, retry.batchIDs.size)
        assertEquals(open, ledger.current)
        assertNull(open.targetName)
        assertEquals(4, ledger.seenBatchIDs.size)
        assertEquals(
            setOf(UUID.fromString(idA), UUID.fromString(idB), UUID.fromString(idC)),
            ledger.protectedBatchIDs,
        )
    }

    @Test
    fun encodesLikeSwift() {
        val ledger = BatchCollectionLedger.decode(swiftLedger)
        val text = ledger.encode()
        val element = Json.parseToJsonElement(text).jsonObject
        assertEquals(listOf("collections", "schemaVersion", "seenBatchIDs"), element.keys.toList())
        val first = element.getValue("collections").jsonArray[0].jsonObject
        assertEquals(
            listOf(
                "batchIDs", "createdAt", "defaultChatName", "detail", "id", "name", "sceneName", "status", "targetName",
            ),
            first.keys.toList(),
        )
        assertTrue(text.contains("\"id\": \"AAAAAAAA-0000-0000-0000-000000000001\""), text)
        assertTrue(text.contains("\"createdAt\": \"2026-03-04T05:06:07Z\""), text)
        assertTrue(text.contains("\"status\": \"retry\""), text)
        // Absent optionals are omitted, never written as null.
        val second = element.getValue("collections").jsonArray[1].jsonObject
        assertEquals(listOf("batchIDs", "createdAt", "id", "name", "status"), second.keys.toList())
        assertFalse(text.contains("null"))
        assertEquals(ledger, BatchCollectionLedger.decode(text))
    }

    @Test
    fun explicitNullOptionalsDecodeAsAbsentAndUnknownKeysAreIgnored() {
        val text = ledgerJson(
            """{"id": "AAAAAAAA-0000-0000-0000-000000000001", "createdAt": "2026-03-04T05:06:07Z", "name": "x",
                "batchIDs": ["$idA"], "status": "collecting", "detail": null, "future": 1}""",
            seen = "\"$idA\"",
        )
        val ledger = BatchCollectionLedger.decode(text)
        assertNull(ledger.current?.detail)
        assertEquals("x", ledger.current?.name)
    }
}
