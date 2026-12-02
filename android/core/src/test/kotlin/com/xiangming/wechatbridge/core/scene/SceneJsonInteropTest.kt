package com.xiangming.wechatbridge.core.scene

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * JSON written in the exact shape Swift's `Codable` produces must decode
 * here and encode back to an equivalent structure.
 */
class SceneJsonInteropTest {
    /** `ScenePackage.encoder()` output: pretty-printed, sorted keys, ` : ` separators. */
    private val macExport = """
    [
      {
        "applicability" : "客户群",
        "author" : "作者",
        "compatibleAgents" : [
          "chatGPTCodex",
          "claude",
          "doubao",
          "qwenWork",
          "workBuddy",
          "weSight"
        ],
        "id" : "8E2B0C1D-5A4F-4E21-9C0B-0E6C2F3A7B11",
        "instruction" : "整理客户消息，参考 https://example.com/a/b，用 {{skill:wechat-article-extract}} 读文章",
        "isOfficial" : false,
        "keywords" : [
          "客户",
          "甲方"
        ],
        "name" : "客户复盘",
        "outputSpec" : "要点、结论、待办",
        "requiredSkillIDs" : [
          "wechat-article-extract"
        ],
        "schemaVersion" : 3,
        "version" : "1.2.3"
      },
      {
        "applicability" : "",
        "author" : "",
        "compatibleAgents" : [
          "doubao"
        ],
        "id" : "com.example.minimal",
        "instruction" : "总结",
        "isOfficial" : false,
        "keywords" : [

        ],
        "name" : "最小",
        "outputSpec" : "",
        "requiredSkillIDs" : [

        ],
        "schemaVersion" : 3,
        "version" : "2.0"
      }
    ]
    """.trimIndent()

    @Test
    fun macScenePackageExportImportsAndExportsUnchanged() {
        val packages = SceneJson.decodePackages(macExport)
        assertEquals(2, packages.size)
        val first = packages[0]
        assertEquals(3, first.schemaVersion)
        assertEquals("客户复盘", first.name)
        assertEquals(AgentId.allCases, first.compatibleAgents)
        assertEquals(listOf("wechat-article-extract"), first.requiredSkillIDs)
        assertEquals(listOf(AgentId.DOUBAO), packages[1].compatibleAgents)

        val exported = SceneJson.encodePackages(packages)
        assertEquals(Json.parseToJsonElement(macExport), Json.parseToJsonElement(exported))
        assertFalse(exported.contains("\\/"))
        // Sorted keys, so two exports of the same library diff cleanly.
        val keys = Regex("^ {8}\"(\\w+)\"", RegexOption.MULTILINE).findAll(exported).map { it.groupValues[1] }.toList()
        assertEquals(24, keys.size)
        assertEquals(keys.take(12).sorted(), keys.take(12))
    }

    @Test
    fun importingThroughTheLibraryAndExportingAgainKeepsThePackage() {
        val packages = SceneJson.decodePackages(macExport)
        // What the scenes screen does on import: replace keeps a stored switch, so the scene is switched on after.
        var settings = SceneSettings.makeDefault()
        for (item in packages) settings = settings.replace(item.scene).setEnabled(item.id, true)

        val mine = settings.scenes.filter { !it.isOfficial }
        assertEquals(2, mine.size)
        assertTrue(mine.all { it.enabled })
        assertEquals("客户群", mine[0].summary)
        assertEquals(packages, mine.map { ScenePackage(it) })
        assertEquals(
            Json.parseToJsonElement(macExport),
            Json.parseToJsonElement(SceneJson.encodePackages(mine.map { ScenePackage(it) })),
        )
    }

    @Test
    fun exportDeclaresInlineSkillsAndStampsTheCurrentSchema() {
        val scene = WeChatScene(
            id = "x",
            name = "n",
            instruction = "用 {{skill:video-information-reading}}",
            outputSpec = "{{skill:other-skill}}",
            requiredSkillIDs = listOf("declared", "other-skill"),
            enabled = true,
        )
        val json = Json.parseToJsonElement(SceneJson.encodePackage(ScenePackage(scene))).jsonObject
        assertEquals(3, json.getValue("schemaVersion").jsonPrimitive.content.toInt())
        assertEquals(
            listOf("video-information-reading", "other-skill", "declared"),
            json.getValue("requiredSkillIDs").jsonArray.map { it.jsonPrimitive.content },
        )
        assertFalse("enabled" in json)
        assertFalse("summary" in json)
        assertEquals("1.0.0", json.getValue("version").jsonPrimitive.content)
    }

    /** `JSONEncoder().encode(SceneSettings)`: compact, all thirteen scene fields, no key for a nil default. */
    private val scenesJson = """{"scenes":[{"id":"wechatflow.starter.customer-review","name":"客户复盘","summary":"提取客户群里的需求、承诺、风险和下一步。","instruction":"过期的旧指令","outputSpec":"过期的旧输出","keywords":["客户","甲方"],"enabled":true,"packageVersion":"1.0.0","author":"微信流","applicability":"适合客户群、售后群和甲方沟通群。","requiredSkillIDs":[],"compatibleAgents":["chatGPTCodex"],"isOfficial":true},{"id":"3F0A6C52-7C1E-4B7A-9E0D-2B8B5D7C9A10","name":"我的日报","summary":"","instruction":"用 {{skill:wechatbridge.video-information-reading}} 看视频","outputSpec":"三句话","keywords":["日报"],"enabled":true,"packageVersion":"1.0.0","author":"","applicability":"","requiredSkillIDs":["wechatbridge.video-information-reading"],"compatibleAgents":["claude","doubao"],"isOfficial":false}],"defaultSceneID":"3F0A6C52-7C1E-4B7A-9E0D-2B8B5D7C9A10","attachToForwards":true}"""

    @Test
    fun scenesJsonFromSwiftDecodesInstallsOfficialScenesAndRoundTrips() {
        val settings = SceneJson.decodeSettings(scenesJson)
        assertEquals("3F0A6C52-7C1E-4B7A-9E0D-2B8B5D7C9A10", settings.defaultSceneID)
        assertTrue(settings.attachToForwards)
        // Two stored scenes plus the four official ones that were missing.
        assertEquals(6, settings.scenes.size)
        assertEquals(SceneSettings.starterScenes.map { it.id }.toSet(), settings.scenes.filter { it.isOfficial }.map { it.id }.toSet())

        // A stored official scene keeps its switch but follows the shipped prompt and wiring.
        val official = settings.scenes[0]
        assertTrue(official.enabled)
        assertEquals(SceneSettings.starterScenes[0].instruction, official.instruction)
        assertEquals(SceneSettings.standardOutputSpec, official.outputSpec)
        assertEquals(AgentId.allCases, official.compatibleAgents)

        // User scenes are untouched except for the legacy skill id migration.
        val mine = settings.scenes[1]
        assertEquals("用 {{skill:video-information-reading}} 看视频", mine.instruction)
        assertEquals(listOf("video-information-reading"), mine.requiredSkillIDs)
        assertEquals(listOf(AgentId.CLAUDE, AgentId.DOUBAO), mine.compatibleAgents)

        val encoded = SceneJson.encodeSettings(settings)
        assertEquals(settings, SceneJson.decodeSettings(encoded))
        val scene = Json.parseToJsonElement(encoded).jsonObject.getValue("scenes").jsonArray[1].jsonObject
        assertEquals(
            listOf(
                "id", "name", "summary", "instruction", "outputSpec", "keywords", "enabled", "packageVersion",
                "author", "applicability", "requiredSkillIDs", "compatibleAgents", "isOfficial",
            ),
            scene.keys.toList(),
        )
        // Also through the generated serializer, for callers that embed these types.
        assertEquals(settings, Json.decodeFromString(SceneSettings.serializer(), encoded))
    }

    @Test
    fun scenesJsonDefaultsAndStaleDefaultId() {
        // Minimal stored scenes: only the four required fields.
        val json = """{"scenes":[{"id":"wechatflow.custom","name":"a","instruction":"i","outputSpec":"o"},{"id":"u","name":"b","instruction":"i","outputSpec":"o","enabled":null}],"defaultSceneID":"u"}"""
        val settings = SceneJson.decodeSettings(json)
        val (prefixed, plain) = settings.scenes
        assertTrue(prefixed.isOfficial)
        assertFalse(plain.isOfficial)
        assertFalse(plain.enabled)
        assertEquals("1.0.0", plain.packageVersion)
        assertEquals(AgentId.allCases, plain.compatibleAgents)
        // The default pointed at a disabled scene, so it is dropped, and the key is omitted on encode.
        assertNull(settings.defaultSceneID)
        assertFalse(settings.attachToForwards)
        assertFalse("defaultSceneID" in Json.parseToJsonElement(SceneJson.encodeSettings(settings)).jsonObject)

        // No scenes key and no prompts: a fresh default library.
        assertEquals(SceneSettings.makeDefault(), SceneJson.decodeSettings("""{"attachToForwards":true}"""))
        assertEquals(SceneSettings.makeDefault(), SceneJson.decodeSettings("""{"scenes":null,"prompts":[]}"""))
    }

    /** `JSONEncoder().encode([String: GroupMemory])`: dates are seconds since 2001-01-01. */
    private val memoriesJson = """{"华东大客户群":{"displayName":"华东大客户群","boundSceneIDs":["wechatflow.starter.customer-review","3F0A6C52-7C1E-4B7A-9E0D-2B8B5D7C9A10"],"lastSceneID":"wechatflow.starter.customer-review","lastSummaryAt":814150800,"senders":["张三","李四","王五"],"updatedAt":814154400.125},"project sync":{"displayName":"Project Sync","boundSceneIDs":[],"senders":[],"updatedAt":814000000}}"""

    @Test
    fun groupMemoriesFromSwiftDecodeAndRoundTrip() {
        val memories = SceneJson.decodeMemories(memoriesJson)
        assertEquals(setOf("华东大客户群", "project sync"), memories.keys)

        val customer = memories.getValue(GroupName.normalize("华东大客户群"))
        assertEquals(2, customer.boundSceneIDs.size)
        assertEquals(Instant.parse("2026-10-20T01:00:00Z"), customer.lastSummaryAt)
        assertEquals(Instant.parse("2026-10-20T02:00:00.125Z"), customer.updatedAt)
        assertEquals(setOf("张三", "李四", "王五"), customer.senders)

        val project = memories.getValue(GroupName.normalize("Project Sync"))
        assertNull(project.lastSceneID)
        assertNull(project.lastSummaryAt)

        val encoded = SceneJson.encodeMemories(memories)
        assertEquals(memories, SceneJson.decodeMemories(encoded))
        val original = Json.parseToJsonElement(memoriesJson).jsonObject
        val written = Json.parseToJsonElement(encoded).jsonObject
        assertEquals(original.keys, written.keys)
        for ((key, value) in original) {
            val a = value.jsonObject
            val b = written.getValue(key).jsonObject
            assertEquals(a.keys, b.keys, key)
            assertEquals(a.strings("boundSceneIDs"), b.strings("boundSceneIDs"))
            assertEquals(a.strings("senders").toSet(), b.strings("senders").toSet())
            assertEquals(a.getValue("updatedAt").jsonPrimitive.content.toDouble(), b.getValue("updatedAt").jsonPrimitive.content.toDouble())
            assertEquals(a["lastSummaryAt"]?.jsonPrimitive?.content?.toDouble(), b["lastSummaryAt"]?.jsonPrimitive?.content?.toDouble())
        }
    }

    @Test
    fun groupMemoryWithoutDatesOrBindingsGetsDefaults() {
        val now = Instant.parse("2026-11-01T00:00:00Z")
        val memory = GroupMemory.fromJson(Json.parseToJsonElement("""{"displayName":"群","lastSummaryAt":null}"""), now)
        assertEquals(emptyList<String>(), memory.boundSceneIDs)
        assertEquals(emptySet<String>(), memory.senders)
        assertNull(memory.lastSummaryAt)
        assertEquals(now, memory.updatedAt)

        // The newer list wins over the legacy single binding, and is cleaned up.
        val both = GroupMemory.fromJson(
            Json.parseToJsonElement("""{"displayName":"群","boundSceneIDs":["a","","a","b"],"boundSceneID":"old"}"""),
            now,
        )
        assertEquals(listOf("a", "b"), both.boundSceneIDs)
    }

    private fun JsonObject.strings(key: String): List<String> = getValue(key).jsonArray.map { it.jsonPrimitive.content }
}
