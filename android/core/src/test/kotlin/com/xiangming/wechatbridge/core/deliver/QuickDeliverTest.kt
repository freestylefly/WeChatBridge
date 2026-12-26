package com.xiangming.wechatbridge.core.deliver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Port of ios/Tests/QuickDeliverTests.swift, plus the Android-only offer and once-per-batch rules. */
class QuickDeliverTest {
    private val doubao = QuickDeliver.Target("doubao", "豆包")
    private val chatgpt = QuickDeliver.Target("chatgpt", "ChatGPT")
    private val now = Instant.parse("2026-11-25T08:00:00Z")

    // --- Swift tests ---

    @Test
    fun onByDefaultAndKeepsThreeTargets() {
        assertTrue(QuickDeliver.isEnabled(null))
        val five = (1..5).map { QuickDeliver.Target("t$it", "目标$it") }
        assertEquals(listOf("t1", "t2", "t3"), QuickDeliver.targets(five).map { it.id })
        val stored = QuickDeliver.encodePairs(five)
        assertEquals(listOf("t1", "t2", "t3"), QuickDeliver.decodePairs(stored).map { it.id })
    }

    @Test
    fun contentPointsAtTheFirstTarget() {
        val id = UUID.randomUUID()
        val content = QuickDeliver.content(id, "group-a.zip", listOf(doubao, chatgpt))
        assertEquals(QuickDeliver.Body.DeliverTo("group-a.zip", "豆包"), content.body)
        assertEquals(id.toString().uppercase(), content.userInfo[QuickDeliver.BATCH_KEY])
        assertEquals("doubao", content.userInfo[QuickDeliver.TARGET_KEY])
        assertEquals(listOf("deliver.doubao", "deliver.chatgpt"), QuickDeliver.actions(listOf(doubao, chatgpt)).map { it.identifier })
        assertEquals(listOf("deliver.doubao", "deliver.chatgpt"), content.actions.map { it.identifier })
    }

    @Test
    fun withoutTargetsTheTapOpensThePanel() {
        val content = QuickDeliver.content(UUID.randomUUID(), "2 个文件", emptyList())
        assertEquals(QuickDeliver.Body.OpenPanel("2 个文件"), content.body)
        assertEquals("", content.userInfo[QuickDeliver.TARGET_KEY])
        assertNull(content.targetId)
    }

    @Test
    fun preferencesPublishTheArrangedTargets() {
        // iOS: lastTarget "qwen" → [qwen, chatgpt, doubao]. Android's built-in grid
        // order is chatgpt, claude, …, so the same rule gives [qwen, chatgpt, claude].
        val arranged = TargetProfile.arranged(BuiltInTargets.all, emptyList(), emptySet(), lastUsed = "qwen")
        assertEquals(listOf("qwen", "chatgpt", "claude"), QuickDeliver.targets(arranged) { it.id }.map { it.id })
    }

    // --- request(from:) (untested on iOS; same rules) ---

    @Test
    fun actionNamesItsTarget() {
        val id = UUID.randomUUID()
        val info = QuickDeliver.content(id, "a.zip", listOf(doubao, chatgpt)).userInfo
        assertEquals(QuickDeliver.Request(id, "chatgpt"), QuickDeliver.request(info, "deliver.chatgpt"))
        assertEquals(QuickDeliver.Request(id, "doubao"), QuickDeliver.request(info, null))
        assertEquals(QuickDeliver.Request(id, "doubao"), QuickDeliver.request(info, "com.apple.UNNotificationDefaultActionIdentifier"))
    }

    @Test
    fun emptyTargetOpensThePanelAndBadBatchIsRejected() {
        val id = UUID.randomUUID()
        val info = QuickDeliver.content(id, "a.zip", emptyList()).userInfo
        assertEquals(QuickDeliver.Request(id, null), QuickDeliver.request(info, null))
        assertNull(QuickDeliver.request(emptyMap(), "deliver.doubao"))
        assertNull(QuickDeliver.request(mapOf(QuickDeliver.BATCH_KEY to "not-a-uuid"), null))
        assertNull(QuickDeliver.request(mapOf(QuickDeliver.BATCH_KEY to "1-2-3-4-5"), null))
        assertEquals(QuickDeliver.Request(id, null), QuickDeliver.request(mapOf(QuickDeliver.BATCH_KEY to id.toString()), null))
    }

    @Test
    fun malformedStoredPairsAreSkipped() {
        val decoded = QuickDeliver.decodePairs(listOf(listOf("a"), listOf("b", "B"), listOf("c", "C", "x"), listOf("d", "D")))
        assertEquals(listOf(QuickDeliver.Target("b", "B"), QuickDeliver.Target("d", "D")), decoded)
    }

    // --- Android: when to offer ---

    private fun decide(
        enabled: Boolean = true,
        collect: Boolean = false,
        target: QuickDeliver.Target? = doubao,
        batch: UUID = UUID.randomUUID(),
        savedAt: Instant = now,
        ledger: QuickDeliver.Ledger = QuickDeliver.Ledger(),
    ) = QuickDeliver.decide(enabled, collect, target, batch, savedAt, now, ledger)

    @Test
    fun offersAfterAPlainSaveWithALastTarget() {
        assertEquals(QuickDeliver.Decision.Post(doubao), decide())
    }

    @Test
    fun skipsWhenOffCollectingOrWithoutTarget() {
        assertEquals(QuickDeliver.Decision.Skip.DISABLED, decide(enabled = false))
        assertEquals(QuickDeliver.Decision.Skip.COLLECT_ENTRY, decide(collect = true))
        assertEquals(QuickDeliver.Decision.Skip.NO_TARGET, decide(target = null))
        assertEquals(QuickDeliver.Decision.Skip.NO_TARGET, decide(target = QuickDeliver.Target(" ", "空")))
    }

    @Test
    fun expiresAfterAnHourAndFailsClosedOnFutureSaves() {
        assertEquals(QuickDeliver.Decision.Post(doubao), decide(savedAt = now - QuickDeliver.EXPIRY + Duration.ofSeconds(1)))
        assertEquals(QuickDeliver.Decision.Skip.EXPIRED, decide(savedAt = now - QuickDeliver.EXPIRY))
        assertEquals(QuickDeliver.Decision.Skip.EXPIRED, decide(savedAt = now + Duration.ofSeconds(1)))
    }

    // --- Android: once per batch ---

    @Test
    fun postsOncePerBatch() {
        val ledger = QuickDeliver.Ledger()
        val batch = UUID.randomUUID()
        assertTrue(ledger.markPosted(batch))
        assertFalse(ledger.markPosted(batch))
        assertEquals(QuickDeliver.Decision.Skip.ALREADY_HANDLED, decide(batch = batch, ledger = ledger))
        assertEquals(QuickDeliver.Decision.Post(doubao), decide(ledger = ledger))
    }

    @Test
    fun aUsedLaunchIsNotAcceptedOrPostedAgain() {
        val ledger = QuickDeliver.Ledger()
        val batch = UUID.randomUUID()
        ledger.markPosted(batch)
        assertTrue(ledger.consume(batch))
        assertTrue(ledger.isConsumed(batch))
        assertFalse(ledger.consume(batch))
        assertFalse(ledger.markPosted(batch))
        assertEquals(QuickDeliver.Decision.Skip.ALREADY_HANDLED, decide(batch = batch, ledger = ledger))
    }

    @Test
    fun receiptButtonFirstStillBlocksTheNotification() {
        val ledger = QuickDeliver.Ledger()
        val batch = UUID.randomUUID()
        assertTrue(ledger.consume(batch))
        assertFalse(ledger.canPost(batch))
    }

    @Test
    fun dismissedNotificationIsNotRepostedAndLedgerIsBounded() {
        val ledger = QuickDeliver.Ledger(capacity = 2)
        val (a, b, c) = List(3) { UUID.randomUUID() }
        ledger.markPosted(a)
        ledger.dismiss(a)
        assertFalse(ledger.canPost(a))
        ledger.consume(b)
        ledger.consume(c)
        // a fell out of the bounded window; only the latest batches are remembered.
        assertTrue(ledger.canPost(a))
        assertFalse(ledger.canPost(b))
        assertFalse(ledger.canPost(c))
        assertThrows<IllegalArgumentException> { QuickDeliver.Ledger(capacity = 0) }
    }
}
