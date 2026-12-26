package com.xiangming.wechatbridge.core.scene

import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Ported one-for-one from macos/Tests/WeChatBridgeCoreTests/SceneTests.swift. */
class SceneTest {
    @Test
    fun scenePackageRoundTripsWithoutLocalState() {
        val scene = WeChatScene(
            id = "com.example.customer-review",
            name = "客户复盘",
            summary = "summary",
            instruction = "整理客户消息",
            outputSpec = "要点、结论、待办",
            keywords = listOf("客户", "甲方"),
            enabled = true,
            packageVersion = "1.2.3",
            author = "作者",
            applicability = "客户群",
        )
        val data = SceneJson.encodePackage(ScenePackage(scene))
        val decoded = SceneJson.decodePackages(data).single()
        assertEquals(scene.id, decoded.id)
        assertEquals("1.2.3", decoded.version)
        assertEquals(listOf("客户", "甲方"), decoded.keywords)
        assertFalse(decoded.scene.enabled)
    }

    @Test
    fun versionsCompareByNumericComponents() {
        assertEquals(SceneVersion.parse("1.2.0")!!, SceneVersion.parse("1.2")!!)
        assertTrue(SceneVersion.parse("1.10.0")!! > SceneVersion.parse("1.2.9")!!)
        assertNull(SceneVersion.parse("1.beta"))
        assertNull(SceneVersion.parse(""))
    }

    @Test
    fun legacyPromptBlobMigratesAndKeepsForwardSwitch() {
        val json = """
        {
          "prompts": [
            {"id":"11111111-1111-1111-1111-111111111111","text":"请总结"},
            {"id":"22222222-2222-2222-2222-222222222222","text":"请翻译"}
          ],
          "selectedID":"22222222-2222-2222-2222-222222222222",
          "attachToForwards":true
        }
        """
        val settings = SceneJson.decodeSettings(json)
        assertEquals(7, settings.scenes.size)
        assertEquals("22222222-2222-2222-2222-222222222222", settings.defaultSceneID)
        assertTrue(settings.attachToForwards)
        assertEquals("请翻译", settings.scene(settings.defaultSceneID)?.instruction)
    }

    @Test
    fun v1AndV2PackagesBecomeTasksWithDefaults() {
        val v1 = """
        {
          "schemaVersion": 1,
          "id": "example.v1",
          "name": "旧任务",
          "version": "1.0.0",
          "instruction": "整理",
          "outputSpec": "输出"
        }
        """
        val decodedV1 = SceneJson.decodePackages(v1).single()
        assertEquals(emptyList<String>(), decodedV1.requiredSkillIDs)
        assertEquals(AgentId.allCases, decodedV1.compatibleAgents)
        assertFalse(decodedV1.isOfficial)

        val v2 = """
        {
          "schemaVersion": 2,
          "id": "example.v2",
          "name": "新任务",
          "version": "1.0.0",
          "instruction": "整理",
          "outputSpec": "输出",
          "requiredSkillIDs": ["wechatbridge.wechat-article-extract"],
          "compatibleAgents": ["chatGPTCodex"],
          "isOfficial": true
        }
        """
        val decodedV2 = SceneJson.decodePackages(v2).single()
        assertEquals(listOf("wechatbridge.wechat-article-extract"), decodedV2.requiredSkillIDs)
        assertEquals(listOf(AgentId.CHATGPT_CODEX), decodedV2.compatibleAgents)
        assertTrue(decodedV2.isOfficial)
        // Swift also checks AgentID.matching(ShareAction); share actions are Mac-only.
        assertEquals(AgentId.WE_SIGHT, AgentId.fromRawValue("weSight"))
        assertNull(AgentId.fromRawValue("deepSeekHarness"))
    }

    @Test
    fun officialTaskCopiesToAnEditableUserTask() {
        val official = WeChatScene(
            id = "official",
            name = "官方任务",
            instruction = "整理",
            outputSpec = "输出",
            requiredSkillIDs = listOf("skill"),
            compatibleAgents = listOf(AgentId.DOUBAO),
            isOfficial = true,
        )
        val copied = SceneSettings(listOf(official)).copiedAsUserTask(official)
        assertNotEquals(official.id, copied.id)
        assertFalse(copied.isOfficial)
        assertTrue(copied.enabled)
        assertEquals(official.requiredSkillIDs, copied.requiredSkillIDs)
        assertEquals(official.compatibleAgents, copied.compatibleAgents)
    }

    @Test
    fun promptListsDeclaredOnlySkillUnderSkillRequirements() {
        val scene = WeChatScene(
            name = "提取文章",
            instruction = "整理",
            outputSpec = "输出",
            requiredSkillIDs = listOf("article-extract"),
            isOfficial = true,
        )
        val context = SkillRenderContext(agent = null) { id ->
            SkillResolution(id = id, displayName = "文章提取", mode = SkillRenderMode.NATIVE)
        }
        val prompt = ScenePrompt.render(scene, previousSummaryAt = null, skills = context)!!
        assertTrue(prompt.contains("技能要求："))
        assertTrue(prompt.contains("- 使用「文章提取」技能（article-extract）"))
    }

    @Test
    fun matchingPrefersBindingThenLongestKeyword() {
        val first = WeChatScene(
            id = "customer", name = "客户复盘", instruction = "a", outputSpec = "b",
            keywords = listOf("客户"), enabled = true,
        )
        val second = WeChatScene(
            id = "large-customer", name = "大客户复盘", instruction = "a", outputSpec = "b",
            keywords = listOf("大客户"), enabled = true,
        )
        val settings = SceneSettings(listOf(first, second), defaultSceneID = first.id)
        val keyword = SceneResolver.resolve("华东大客户群", settings, emptyMap())
        assertEquals(second.id, keyword.scene?.id)
        assertEquals(SceneMatchSource.KEYWORD, keyword.source)

        val memory = GroupMemory(displayName = "华东大客户群", boundSceneIDs = listOf(first.id))
        val binding = SceneResolver.resolve(
            "华东大客户群",
            settings,
            mapOf(GroupName.normalize("华东大客户群") to memory),
        )
        assertEquals(first.id, binding.scene?.id)
        assertEquals(SceneMatchSource.BINDING, binding.source)
    }

    @Test
    fun groupBindingKeepsMultipleCandidateScenesInLibraryOrder() {
        val first = WeChatScene(id = "first", name = "一", instruction = "a", outputSpec = "", enabled = true)
        val second = WeChatScene(id = "second", name = "二", instruction = "b", outputSpec = "", enabled = true)
        val settings = SceneSettings(listOf(first, second))
        val memory = GroupMemory(displayName = "群", boundSceneIDs = listOf(second.id, first.id))
        val resolved = SceneResolver.resolve("群", settings, mapOf(GroupName.normalize("群") to memory))
        assertEquals(listOf(first.id, second.id), resolved.scenes.map { it.id })

        val legacy = """{"displayName":"旧群","boundSceneID":"first","senders":[],"updatedAt":0}"""
        val decoded = SceneJson.decodeMemories("""{"旧群":$legacy}""").getValue("旧群")
        assertEquals(listOf("first"), decoded.boundSceneIDs)
        // 0 is Foundation's reference date.
        assertEquals(Instant.parse("2001-01-01T00:00:00Z"), decoded.updatedAt)
    }

    @Test
    fun fingerprintRequiresUniqueThresholdMatch() {
        val knownA = GroupMemory(displayName = "客户群 A", senders = setOf("张三", "李四", "王五"))
        val knownB = GroupMemory(displayName = "客户群 B", senders = setOf("赵六", "钱七", "孙八"))
        val memories = mapOf(
            GroupName.normalize("客户群 A") to knownA,
            GroupName.normalize("客户群 B") to knownB,
        )
        assertEquals(GroupName.normalize("客户群 A"), GroupFingerprint.match(setOf("张三", "李四"), memories))
        assertNull(GroupFingerprint.match(setOf("张三"), memories))
        assertNull(
            GroupFingerprint.match(
                setOf("张三", "赵六"),
                mapOf(
                    "a" to GroupMemory(displayName = "A", senders = setOf("张三", "甲")),
                    "b" to GroupMemory(displayName = "B", senders = setOf("赵六", "乙")),
                ),
            ),
        )
    }

    @Test
    fun continuationPromptIncludesOnlyNewerBoundary() {
        val zone = ZoneOffset.ofHours(8)
        val date = LocalDateTime.of(2026, 9, 17, 8, 30).toInstant(zone)
        val scene = WeChatScene(name = "日常", instruction = "总结附件", outputSpec = "输出要点", enabled = true)
        val prompt = ScenePrompt.render(scene, previousSummaryAt = date, currentEnd = date.plusSeconds(60), zone = zone)!!
        assertTrue(prompt.contains("2026-09-17 08:30"))
        assertTrue(prompt.contains("不要重复"))

        assertFalse(ScenePrompt.render(scene, previousSummaryAt = date, currentEnd = null, zone = zone)!!.contains("不要重复"))
        assertFalse(ScenePrompt.render(scene, previousSummaryAt = date, currentEnd = date, zone = zone)!!.contains("不要重复"))
    }

    @Test
    fun groupTitleParserHandlesCountsAndPlainNames() {
        assertEquals("华东客户群", GroupTitleParser.parse(listOf("华东客户群 (128)"))?.name)
        assertEquals(12, GroupTitleParser.parse(listOf("本周项目会（12）"))?.memberCount)
        assertEquals("没有人数", GroupTitleParser.parse(listOf("没有人数"))?.name)
        assertNull(GroupTitleParser.parse(listOf("   ")))
        assertEquals("华东客户群", GroupTitleParser.parse(listOf("微信", "华东客户群 (128)", "搜索"))?.name)
    }

    @Test
    fun defaultSceneRequiresExplicitSelection() {
        val scene = WeChatScene(name = "客户复盘", instruction = "总结", outputSpec = "要点", enabled = true)
        val settings = SceneSettings(listOf(scene))
        assertNull(settings.defaultSceneID)
        assertNull(settings.defaultScene())
        assertNull(SceneResolver.resolve("未匹配群", settings, emptyMap()).scene)
    }

    @Test
    fun exactGroupCanFallBackToItsLastScene() {
        val last = WeChatScene(id = "last", name = "上次场景", instruction = "总结", outputSpec = "要点", enabled = true)
        val settings = SceneSettings(listOf(last))
        val memory = GroupMemory(displayName = "项目群", lastSceneID = last.id)
        val resolved = SceneResolver.resolve("项目群", settings, mapOf(GroupName.normalize("项目群") to memory))
        assertEquals(last.id, resolved.scene?.id)
        assertEquals(SceneMatchSource.LAST_USED, resolved.source)
    }

    @Test
    fun groupMemoryAdvancesOnlyForward() {
        val old = Instant.ofEpochSecond(100)
        val newer = Instant.ofEpochSecond(200)
        val evenNewer = Instant.ofEpochSecond(300)
        val first = GroupMemory.advancing(null, "群", sceneID = "a", senders = setOf("张三"), end = newer, at = old)
        val second = GroupMemory.advancing(first, "群", sceneID = "b", senders = setOf("李四"), end = old, at = newer)
        assertEquals(newer, second.lastSummaryAt)
        assertEquals("b", second.lastSceneID)
        assertEquals(setOf("张三", "李四"), second.senders)

        val third = GroupMemory.advancing(second, "群", sceneID = "c", senders = emptySet(), end = evenNewer)
        assertEquals(evenNewer, third.lastSummaryAt)
    }

    // testBatchStateContextIsBackwardCompatible exercises BatchState, which belongs to core/inbox (A1.4).

    // ---- Kotlin-side additions for the same types ----

    @Test
    fun versionsRejectAnythingButAsciiDigitRuns() {
        for (raw in listOf("1.", ".1", "1..2", "1.-2", "+1", " 1", "１.２", "99999999999999999999")) {
            assertNull(SceneVersion.parse(raw), raw)
        }
        assertEquals(listOf(0L), SceneVersion.parse("0.0.0")!!.components)
        assertEquals(0, SceneVersion.parse("2")!!.compareTo(SceneVersion.parse("2.0.0")!!))
        assertTrue(SceneVersion.parse("1.0.1")!! > SceneVersion.parse("1")!!)
        assertEquals(SceneVersion.parse("01.2")!!.hashCode(), SceneVersion.parse("1.2.0")!!.hashCode())
    }

    @Test
    fun settingsDropEmptyAndDuplicateIdsAndClearADisabledDefault() {
        val on = WeChatScene(id = "a", name = "一", instruction = "x", outputSpec = "", enabled = true)
        val duplicate = on.copy(name = "重复", enabled = false)
        val blank = WeChatScene(id = "", name = "空", instruction = "x", outputSpec = "")
        val off = WeChatScene(id = "b", name = "二", instruction = "x", outputSpec = "")

        val settings = SceneSettings(listOf(on, duplicate, blank, off), defaultSceneID = "a")
        assertEquals(listOf("一", "二"), settings.scenes.map { it.name })
        assertEquals("a", settings.defaultSceneID)

        assertNull(SceneSettings(listOf(on, off), defaultSceneID = "b").defaultSceneID)
        assertNull(SceneSettings(listOf(on), defaultSceneID = "missing").defaultSceneID)
        // The kept duplicate decides: here the first "a" is the disabled one.
        assertNull(SceneSettings(listOf(duplicate, on), defaultSceneID = "a").defaultSceneID)
        assertNull(settings.remove("a").defaultSceneID)
    }

    @Test
    fun replaceKeepsTheStoredSwitchAndSetEnabledFlipsIt() {
        val stored = WeChatScene(id = "a", name = "旧", instruction = "x", outputSpec = "", enabled = false)
        val settings = SceneSettings(listOf(stored))

        // The pitfall iOS hit: neither scene(id) nor replace can turn a scene on.
        assertNull(settings.scene("a"))
        val replaced = settings.replace(stored.copy(name = "新", enabled = true))
        assertEquals("新", replaced.scenes.single().name)
        assertFalse(replaced.scenes.single().enabled)

        val enabled = replaced.setEnabled("a", true)
        assertEquals("新", enabled.scene("a")?.name)
        assertEquals(listOf("a"), enabled.enabledScenes.map { it.id })
        assertEquals(enabled, enabled.setEnabled("missing", true))

        // Replacing an unknown id adds it, with the switch it came with.
        val added = settings.replace(WeChatScene(id = "b", name = "二", instruction = "x", outputSpec = "", enabled = true))
        assertEquals(listOf("a", "b"), added.scenes.map { it.id })
        assertTrue(added.scenes.last().enabled)
    }

    @Test
    fun switchingTheDefaultSceneOffAndOnKeepsItAsDefault() {
        val scene = WeChatScene(id = "a", name = "一", instruction = "x", outputSpec = "", enabled = true)
        val off = SceneSettings(listOf(scene), defaultSceneID = "a").setEnabled("a", false)
        assertNull(off.defaultScene())
        assertEquals("a", off.setEnabled("a", true).defaultScene()?.id)
        // Any library edit while it is off drops the stale default.
        assertNull(off.add(scene.copy(id = "b")).setEnabled("a", true).defaultScene())
    }

    @Test
    fun defaultLibraryIsTheFiveOfficialScenesAllOff() {
        val settings = SceneSettings.makeDefault()
        assertEquals(
            listOf(
                "wechatflow.starter.customer-review",
                "wechatflow.starter.project-sync",
                "wechatflow.starter.daily-summary",
                "wechatflow.official.article-extract",
                "wechatflow.official.video-reading",
            ),
            settings.scenes.map { it.id },
        )
        assertTrue(settings.scenes.all { it.isOfficial && !it.enabled && it.author == "微信流" })
        assertTrue(settings.enabledScenes.isEmpty())
        assertFalse(settings.attachToForwards)
        assertEquals(listOf("wechat-article-extract"), settings.scenes[3].effectiveSkillIDs)
    }

    @Test
    fun copyOfAnOfficialSceneGetsAnUpperCaseUuidAndTheCopySuffix() {
        val official = SceneSettings.starterScenes.first()
        val copy = SceneSettings.makeDefault().copiedAsUserTask(official)
        assertEquals("客户复盘 副本", copy.name)
        assertEquals("", copy.author)
        assertTrue(Regex("[0-9A-F]{8}(-[0-9A-F]{4}){3}-[0-9A-F]{12}").matches(copy.id))
    }

    @Test
    fun promptRendersInlineSkillsAndOmitsEmptySections() {
        val article = SceneSettings.starterScenes[3]
        val prompt = ScenePrompt.render(article, previousSummaryAt = null)!!
        // No skill library: the reference is named by id and nothing is listed twice.
        assertTrue(prompt.contains("用 「wechat-article-extract」技能（技能文件不可用，请直接完成） 提取"))
        assertFalse(prompt.contains("{{skill:"))
        assertFalse(prompt.contains("技能要求："))
        assertTrue(prompt.contains("\n\n输出规范：\n按文章逐篇输出"))

        val blank = WeChatScene(name = "空", instruction = " \n", outputSpec = "　")
        assertNull(ScenePrompt.render(blank, previousSummaryAt = null))
        assertEquals("只有指令", ScenePrompt.render(blank.copy(instruction = " 只有指令\n"), null))
        assertEquals("输出规范：\n只有输出", ScenePrompt.render(blank.copy(outputSpec = "只有输出"), null))
    }

    @Test
    fun promptTextCanBeReplacedByTheApp() {
        val english = object : SceneText by SceneText.ZhHans {
            override fun outputSpec(output: String) = "Output:\n$output"
            override fun continuation(time: String) = "Only messages after $time."
        }
        val scene = WeChatScene(name = "n", instruction = "do", outputSpec = "list")
        val start = Instant.parse("2026-10-20T01:00:00Z")
        assertEquals(
            "do\n\nOutput:\nlist\n\nOnly messages after 2026-10-20 09:00.",
            ScenePrompt.render(scene, start, start.plusSeconds(1), zone = ZoneOffset.ofHours(8), text = english),
        )
    }

    @Test
    fun skillReferencesParseReplaceAndMigrate() {
        val text = "用 {{skill:a-b}} 和 {{skill:Bad_ID}}，再用 {{skill:a-b}} {{skill:wechatbridge.wechat-article-extract}}"
        assertEquals(listOf("a-b"), SkillReference.parse(text))
        assertEquals(listOf("Bad_ID", "wechatbridge.wechat-article-extract"), SkillReference.invalid(text))
        assertEquals(
            "用 <a-b> 和 {{skill:Bad_ID}}，再用 <a-b> <wechatbridge.wechat-article-extract>",
            SkillReference.replace(text) { "<$it>" },
        )
        assertEquals("", SkillReference.replace(null) { it })
        assertFalse(SkillId.isValid("a--b"))
        assertFalse(SkillId.isValid("a".repeat(65)))
        assertTrue(SkillId.isValid("a".repeat(64)))

        val legacy = WeChatScene(
            name = "n",
            instruction = "用 {{skill:wechatbridge.wechat-article-extract}}",
            outputSpec = "",
            requiredSkillIDs = listOf("wechatbridge.wechat-article-extract", "wechat-article-extract", "other"),
        )
        val migrated = SkillId.migrate(legacy)
        assertEquals("用 {{skill:wechat-article-extract}}", migrated.instruction)
        assertEquals(listOf("wechat-article-extract", "other"), migrated.requiredSkillIDs)
        assertEquals(listOf("wechat-article-extract", "other"), migrated.effectiveSkillIDs)
    }

    @Test
    fun groupNamesIgnoreCaseDiacriticsAndOuterWhitespace() {
        assertEquals("project cafe", GroupName.normalize("  Project CAFÉ　\n"))
        assertEquals(GroupName.normalize("Café"), GroupName.normalize("café"))
        assertEquals(GroupName.normalize("STRASSE"), GroupName.normalize("Straße"))
        assertEquals("华东 客户群", GroupName.normalize(" 华东 客户群 "))
        assertEquals("", GroupName.normalizeSender(" \t"))
    }

    @Test
    fun groupTitleParserEdgeCases() {
        assertEquals(GroupTitleParser.Title("群", 99999), GroupTitleParser.parse(listOf("群( 99999 ) ")))
        // Six digits, full-width digits and a bare count are not member counts.
        assertEquals(GroupTitleParser.Title("群(123456)", null), GroupTitleParser.parse(listOf("群(123456)")))
        assertEquals(GroupTitleParser.Title("群（１２）", null), GroupTitleParser.parse(listOf("群（１２）")))
        assertEquals(GroupTitleParser.Title("(12)", null), GroupTitleParser.parse(listOf("(12)")))
        // Without a count, the longest line wins and the first of equals is kept.
        assertEquals("较长的标题", GroupTitleParser.parse(listOf("短", "较长的标题", "另一个标题"))?.name)
        assertNull(GroupTitleParser.parse(emptyList()))
    }

    @Test
    fun groupMemoryDropsEmptyAndRepeatedBindingsAndCapsSenders() {
        val memory = GroupMemory(displayName = "群", boundSceneIDs = listOf("a", "", "b", "a"))
        assertEquals(listOf("a", "b"), memory.boundSceneIDs)

        val many = (1..250).map { "成员$it" }.toCollection(LinkedHashSet())
        val advanced = GroupMemory.advancing(
            GroupMemory(displayName = "群", senders = setOf("老成员")),
            "群", sceneID = "s", senders = many, end = null, at = Instant.ofEpochSecond(1),
        )
        assertEquals(GroupMemory.MAX_SENDERS, advanced.senders.size)
        assertTrue("老成员" in advanced.senders)
        assertNull(advanced.lastSummaryAt)
        assertEquals("群", advanced.displayName)
    }

    @Test
    fun decodingFailsClosedOnWrongShapes() {
        val bad = listOf(
            """{"name":"缺 id","version":"1","instruction":"x"}""",
            """{"id":1,"name":"n","version":"1","instruction":"x"}""",
            """{"id":"a","name":"n","version":"1","instruction":"x","compatibleAgents":["gemini"]}""",
            """{"id":"a","name":"n","version":"1","instruction":"x","isOfficial":"true"}""",
            """{"id":"a","name":"n","version":"1","instruction":"x","schemaVersion":1.5}""",
            """[{"id":"a","name":"n","version":"1","instruction":"x"}, 3]""",
            """"just a string"""",
            """{"id":"a","name":"n","version":"1","instruction":"x"""",
        )
        for (json in bad) {
            assertThrows(SerializationException::class.java, { SceneJson.decodePackages(json) }, json)
        }
        assertThrows(SerializationException::class.java) {
            SceneJson.decodeSettings("""{"prompts":[{"id":"not-a-uuid","text":"x"}]}""")
        }
        assertThrows(SerializationException::class.java) {
            SceneJson.decodeMemories("""{"群":{"displayName":"群","updatedAt":"2026-01-01T00:00:00Z"}}""")
        }
    }
}
