package com.xiangming.wechatbridge.core.scene

import com.xiangming.wechatbridge.core.archive.WeChatArchive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId

/**
 * Group recognition by speakers. Android gets no group name with a shared
 * archive, so this is how a returning group finds its scene.
 */
class GroupFingerprintTest {
    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun memory(name: String, vararg senders: String, bound: List<String> = emptyList(), last: String? = null) =
        GroupMemory(displayName = name, boundSceneIDs = bound, lastSceneID = last, senders = senders.toSet())

    private fun memories(vararg items: GroupMemory) = items.associateBy { GroupName.normalize(it.displayName) }

    // ---- GroupFingerprint.match ----

    @Test
    fun needsAtLeastTwoSpeakersOnBothSides() {
        val known = memories(memory("群", "甲", "乙", "丙"))
        assertNull(GroupFingerprint.match(emptySet(), known))
        assertNull(GroupFingerprint.match(setOf("甲"), known))
        // Blank names and names that normalize to the same speaker do not count twice.
        assertNull(GroupFingerprint.match(setOf("甲", " ", ""), known))
        assertNull(GroupFingerprint.match(setOf("Alice", " alice "), memories(memory("群", "alice", "bob"))))
        assertEquals("群", GroupFingerprint.match(setOf("甲", "乙"), known))

        // A group remembered from a single speaker can never be matched.
        assertNull(GroupFingerprint.match(setOf("甲", "乙"), memories(memory("单人", "甲"))))
        assertNull(GroupFingerprint.match(setOf("甲", "乙"), emptyMap()))
    }

    @Test
    fun scoreIsOverlapOverTheSmallerSetWithAThresholdOfSeventyPercent() {
        val ten = (1..10).map { "成员$it" }.toTypedArray()
        val known = memories(memory("大群", *ten))

        // A short excerpt of a large group matches fully.
        assertEquals("大群", GroupFingerprint.match(setOf("成员1", "成员2"), known))
        // 7 of 10 is exactly the threshold; 6 of 10 is below it.
        val seven = (1..7).map { "成员$it" } + listOf("外人1", "外人2", "外人3")
        assertEquals("大群", GroupFingerprint.match(seven.toSet(), known))
        val six = (1..6).map { "成员$it" } + listOf("外人1", "外人2", "外人3", "外人4")
        assertNull(GroupFingerprint.match(six.toSet(), known))
        // One stranger among two speakers is 50 %.
        assertNull(GroupFingerprint.match(setOf("成员1", "外人"), known))
        // 2 of 3 is below, 3 of 4 is above.
        assertNull(GroupFingerprint.match(setOf("成员1", "成员2", "外人"), known))
        assertEquals("大群", GroupFingerprint.match(setOf("成员1", "成员2", "成员3", "外人"), known))
    }

    @Test
    fun aSharedBestScoreMatchesNothingButAStrictlyBetterGroupWins() {
        val a = memory("群 A", "甲", "乙", "丙")
        val b = memory("群 B", "甲", "乙", "丁")
        // Both groups contain both speakers: ambiguous, so no guess.
        assertNull(GroupFingerprint.match(setOf("甲", "乙"), memories(a, b)))
        // 丙 only speaks in A: A scores 3/3, B scores 2/3 (below threshold).
        assertEquals("群 a", GroupFingerprint.match(setOf("甲", "乙", "丙"), memories(a, b)))

        // Two qualifying groups with different scores: the higher one wins, whatever the map order.
        val wide = memory("宽", "甲", "乙", "丙", "丁", "戊")
        val narrow = memory("窄", "甲", "乙", "丙", "丁", "己", "庚", "辛")
        val speakers = setOf("甲", "乙", "丙", "丁", "戊")
        assertEquals("宽", GroupFingerprint.match(speakers, memories(wide, narrow)))
        assertEquals("宽", GroupFingerprint.match(speakers, memories(narrow, wide)))

        // A tie below the best score does not block the winner, in any order.
        val tiedLow1 = memory("并列一", "甲", "乙", "丙", "丁", "x1")
        val tiedLow2 = memory("并列二", "甲", "乙", "丙", "丁", "x2")
        val best = memory("最佳", "甲", "乙", "丙", "丁", "戊")
        for (order in listOf(listOf(tiedLow1, tiedLow2, best), listOf(best, tiedLow1, tiedLow2), listOf(tiedLow1, best, tiedLow2))) {
            assertEquals("最佳", GroupFingerprint.match(speakers, memories(*order.toTypedArray())))
        }
    }

    @Test
    fun speakersAreComparedWithoutCaseDiacriticsOrOuterSpaces() {
        val known = memories(memory("Team", "Alice", "José", "王五"))
        assertEquals("team", GroupFingerprint.match(setOf(" alice", "JOSE "), known))
    }

    // ---- SceneResolver through the fingerprint ----

    private val customer = WeChatScene(id = "customer", name = "客户复盘", instruction = "a", outputSpec = "b", keywords = listOf("客户"), enabled = true)
    private val project = WeChatScene(id = "project", name = "项目周会", instruction = "a", outputSpec = "b", keywords = listOf("项目"), enabled = true)
    private val fallback = WeChatScene(id = "fallback", name = "日常", instruction = "a", outputSpec = "b", enabled = true)
    private val settings = SceneSettings(listOf(customer, project, fallback), defaultSceneID = "fallback")

    @Test
    fun recognizedGroupUsesItsBindingThenLastSceneThenNameKeyword() {
        val speakers = setOf("甲", "乙")

        val bound = SceneResolver.resolve(null, settings, memories(memory("研发群", "甲", "乙", "丙", bound = listOf("project", "customer"), last = "fallback")), speakers)
        assertEquals(listOf("customer", "project"), bound.scenes.map { it.id })
        assertEquals(SceneMatchSource.FINGERPRINT, bound.source)
        assertTrue(bound.usedFingerprint)
        assertEquals("研发群", bound.groupName)

        val last = SceneResolver.resolve(null, settings, memories(memory("研发群", "甲", "乙", "丙", last = "project")), speakers)
        assertEquals("project", last.scene?.id)
        assertEquals(SceneMatchSource.LAST_USED, last.source)
        assertTrue(last.usedFingerprint)

        val keyword = SceneResolver.resolve(null, settings, memories(memory("华东客户群", "甲", "乙", "丙")), speakers)
        assertEquals("customer", keyword.scene?.id)
        assertEquals(SceneMatchSource.KEYWORD, keyword.source)
        assertTrue(keyword.usedFingerprint)
        assertEquals("华东客户群", keyword.groupName)
    }

    @Test
    fun unrecognizedSpeakersFallBackToTheDefaultSceneOrNothing() {
        val known = memories(memory("研发群", "甲", "乙", "丙", bound = listOf("project")))

        val stranger = SceneResolver.resolve(null, settings, known, setOf("丁", "戊"))
        assertEquals("fallback", stranger.scene?.id)
        assertEquals(SceneMatchSource.DEFAULT_SCENE, stranger.source)
        assertFalse(stranger.usedFingerprint)
        assertNull(stranger.groupName)

        val none = SceneResolver.resolve(null, settings, known, setOf("丁", "戊"), allowDefault = false)
        assertTrue(none.scenes.isEmpty())
        assertEquals(SceneMatchSource.NONE, none.source)

        // A one-person chat is never fingerprinted, even when that person is known.
        assertEquals(SceneMatchSource.DEFAULT_SCENE, SceneResolver.resolve(null, settings, known, setOf("甲")).source)
        // Two candidate groups: no guess.
        val ambiguous = memories(
            memory("研发群", "甲", "乙", "丙", bound = listOf("project")),
            memory("客户群", "甲", "乙", "丁", bound = listOf("customer")),
        )
        assertEquals(SceneMatchSource.DEFAULT_SCENE, SceneResolver.resolve(null, settings, ambiguous, setOf("甲", "乙")).source)
    }

    @Test
    fun recognizedGroupWhoseScenesAreAllSwitchedOffFallsThrough() {
        val off = settings.setEnabled("project", false)
        val known = memories(memory("研发群", "甲", "乙", "丙", bound = listOf("project"), last = "project"))
        val resolved = SceneResolver.resolve(null, off, known, setOf("甲", "乙"))
        assertEquals("fallback", resolved.scene?.id)
        assertEquals(SceneMatchSource.DEFAULT_SCENE, resolved.source)
        assertFalse(resolved.usedFingerprint)

        // One of two bound scenes switched off: the other is still offered.
        val partly = memories(memory("研发群", "甲", "乙", "丙", bound = listOf("project", "customer")))
        assertEquals(listOf("customer"), SceneResolver.resolve(null, off, partly, setOf("甲", "乙")).scenes.map { it.id })
    }

    @Test
    fun aKnownNameOrNameKeywordOutranksTheFingerprint() {
        val known = memories(
            memory("研发群", "甲", "乙", "丙", bound = listOf("project")),
            memory("老板群", "丁", "戊", bound = listOf("fallback")),
        )
        // The name is bound: the speakers (who look like 研发群) are not consulted.
        val byName = SceneResolver.resolve(" 老板群 ", settings, known, setOf("甲", "乙"))
        assertEquals("fallback", byName.scene?.id)
        assertEquals(SceneMatchSource.BINDING, byName.source)
        assertFalse(byName.usedFingerprint)

        // An unknown name with a keyword still wins over the fingerprint.
        val byKeyword = SceneResolver.resolve("新客户对接", settings, known, setOf("甲", "乙"))
        assertEquals("customer", byKeyword.scene?.id)
        assertEquals(SceneMatchSource.KEYWORD, byKeyword.source)

        // An unknown name without a keyword falls to the fingerprint.
        val bySpeakers = SceneResolver.resolve("随便起的名字", settings, known, setOf("甲", "乙"))
        assertEquals("project", bySpeakers.scene?.id)
        assertEquals(SceneMatchSource.FINGERPRINT, bySpeakers.source)
        assertEquals("研发群", bySpeakers.groupName)

        // A group known by name with only a last scene: the fingerprint of another group is tried first.
        val named = memories(
            memory("随便起的名字", "x", "y", last = "customer"),
            memory("研发群", "甲", "乙", "丙", bound = listOf("project")),
        )
        assertEquals("project", SceneResolver.resolve("随便起的名字", settings, named, setOf("甲", "乙")).scene?.id)
        assertEquals("customer", SceneResolver.resolve("随便起的名字", settings, named, setOf("x", "外人")).scene?.id)
    }

    @Test
    fun keywordMatchingIgnoresCaseAndDisabledScenesAndPrefersTheEarlierSceneOnEqualLength() {
        val a = WeChatScene(id = "a", name = "a", instruction = "i", outputSpec = "", keywords = listOf("", " VIP "), enabled = true)
        val b = WeChatScene(id = "b", name = "b", instruction = "i", outputSpec = "", keywords = listOf("群聊", "vip"), enabled = true)
        val c = WeChatScene(id = "c", name = "c", instruction = "i", outputSpec = "", keywords = listOf("vip 客户群聊"), enabled = false)
        val library = SceneSettings(listOf(a, b, c))
        assertEquals("a", SceneResolver.resolve("Vip 客户群聊", library, emptyMap()).scene?.id)
        assertEquals("b", SceneResolver.resolve("家庭群聊", library, emptyMap()).scene?.id)
        assertEquals(SceneMatchSource.NONE, SceneResolver.resolve("无关", library, emptyMap()).source)
    }

    // ---- With real archives ----

    private fun fixture(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "ios/Tests/Fixtures/$name")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("fixture $name not found above ${File("").absolutePath}")
    }

    private class Batch(val senders: Set<String>, val end: Instant?)

    private fun batch(name: String): Batch {
        val transcript = WeChatArchive.transcript(fixture(name), shanghai)!!
        return Batch(transcript.records!!.map { it.sender }.toSet(), transcript.end)
    }

    @Test
    fun laterArchiveOfTheSameGroupFindsTheSceneBoundAfterTheFirst() {
        val first = batch("group-a.zip")
        assertEquals(setOf("甲", "乙", "丙"), first.senders)
        val library = settings

        // First import: nothing is known, so only the default scene is offered.
        var memories = emptyMap<String, GroupMemory>()
        assertEquals(SceneMatchSource.DEFAULT_SCENE, SceneResolver.resolve(null, library, memories, first.senders).source)

        // The user names the group, binds a scene and delivers.
        val key = GroupName.normalize("发布计划群")
        val delivered = Instant.parse("2026-10-20T02:00:00Z")
        memories = mapOf(
            key to GroupMemory.advancing(
                GroupMemory(displayName = "发布计划群", boundSceneIDs = listOf("project"), updatedAt = delivered),
                displayName = "发布计划群",
                sceneID = "project",
                senders = first.senders,
                end = first.end,
                at = delivered,
            ),
        )
        // What is stored is what gets matched next time.
        memories = SceneJson.decodeMemories(SceneJson.encodeMemories(memories))
        assertEquals(first.end, memories.getValue(key).lastSummaryAt)

        // Second import, a day later, with no group name.
        val later = batch("group-a-later.zip")
        assertEquals(key, GroupFingerprint.match(later.senders, memories))
        val resolved = SceneResolver.resolve(null, library, memories, later.senders)
        assertEquals("project", resolved.scene?.id)
        assertEquals(SceneMatchSource.FINGERPRINT, resolved.source)
        assertEquals("发布计划群", resolved.groupName)

        // The prompt asks only for what is new since the first delivery.
        val prompt = ScenePrompt.render(
            resolved.scene!!,
            previousSummaryAt = memories.getValue(key).lastSummaryAt,
            currentEnd = later.end,
            zone = shanghai,
        )!!
        assertTrue(prompt.contains("只处理 2026-10-20 09:"), prompt)

        // Re-importing the first archive after the later one adds no continuation paragraph.
        val advanced = GroupMemory.advancing(memories.getValue(key), "发布计划群", "project", later.senders, later.end)
        assertEquals(later.end, advanced.lastSummaryAt)
        assertFalse(ScenePrompt.render(resolved.scene!!, advanced.lastSummaryAt, first.end, zone = shanghai)!!.contains("续聊要求"))
    }

    @Test
    fun anUnboundGroupIsRecognizedByItsLastScene() {
        val first = batch("group-a.zip")
        val memories = memories(
            GroupMemory.advancing(null, "发布计划群", sceneID = "customer", senders = first.senders, end = first.end),
            memory("另一个群", "赵六", "钱七", "孙八", bound = listOf("project")),
        )
        val resolved = SceneResolver.resolve(null, settings, memories, batch("group-a-later.zip").senders)
        assertEquals("customer", resolved.scene?.id)
        assertEquals(SceneMatchSource.LAST_USED, resolved.source)
        assertTrue(resolved.usedFingerprint)
    }

    @Test
    fun otherArchivesDoNotMatchTheRememberedGroup() {
        val first = batch("group-a.zip")
        val memories = memories(GroupMemory.advancing(null, "发布计划群", "project", first.senders, first.end))
        for (name in listOf("interleave.zip", "text-note.zip", "files-only.zip")) {
            val senders = WeChatArchive.transcript(fixture(name), shanghai)?.records?.map { it.sender }?.toSet() ?: emptySet()
            val expected = if (senders.size >= 2 && senders.count { it in first.senders } >= 0.7 * minOf(senders.size, 3)) "发布计划群" else null
            assertEquals(expected, GroupFingerprint.match(senders, memories), "$name $senders")
        }
    }
}
