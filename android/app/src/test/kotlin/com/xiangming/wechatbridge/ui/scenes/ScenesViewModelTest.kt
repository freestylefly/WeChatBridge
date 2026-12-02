package com.xiangming.wechatbridge.ui.scenes

import com.xiangming.wechatbridge.core.scene.AgentId
import com.xiangming.wechatbridge.core.scene.GroupName
import com.xiangming.wechatbridge.core.scene.SceneJson
import com.xiangming.wechatbridge.core.scene.SceneSettings
import com.xiangming.wechatbridge.core.scene.WeChatScene
import com.xiangming.wechatbridge.data.SceneStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScenesViewModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var dir: File
    private lateinit var store: SceneStore
    private lateinit var vm: ScenesViewModel

    @Before
    fun setUp() {
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(dispatcher)
        dir = File(temp.root, "files")
        store = SceneStore(dir)
        vm = ScenesViewModel(store, dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun scene(id: String) = vm.state.value.let { s -> (s.official + s.mine).first { it.id == id } }
    private fun reloaded() = SceneStore(dir).current()

    // MARK: 开关（iOS 的坑：关掉之后必须还能再打开）

    @Test
    fun loadsOfficialAndMineGroups() {
        val state = vm.state.value
        assertTrue(state.loaded)
        assertTrue(state.official.isNotEmpty())
        assertTrue(state.official.all { it.isOfficial })
        assertTrue(state.mine.isEmpty())
    }

    @Test
    fun turningAnOfficialSceneOffThenOnAgainWorks() {
        val id = vm.state.value.official.first().id
        vm.setEnabled(id, true)
        assertTrue(scene(id).enabled)

        vm.setEnabled(id, false)
        assertFalse(scene(id).enabled)
        // 关掉的场景仍在列表里，才有得开。
        assertTrue(vm.state.value.official.any { it.id == id })
        assertFalse(reloaded().settings.scenes.first { it.id == id }.enabled)
        assertNull(store.settings.value.scene(id))

        vm.setEnabled(id, true)
        assertTrue(scene(id).enabled)
        assertTrue(reloaded().settings.scenes.first { it.id == id }.enabled)
        assertNotNull(store.settings.value.scene(id))
    }

    @Test
    fun turningMySceneOffThenOnAgainWorks() {
        vm.startNew()
        vm.updateDraft { it.copy(name = "周报", instruction = "总结") }
        vm.saveDraft()
        val id = vm.state.value.mine.single().id
        assertTrue(scene(id).enabled)

        vm.setEnabled(id, false)
        assertFalse(scene(id).enabled)
        vm.setEnabled(id, true)
        assertTrue(scene(id).enabled)
        assertEquals(listOf(id), store.settings.value.enabledScenes.map { it.id }.filter { it == id })
    }

    // MARK: 编辑

    @Test
    fun newSceneIsAddedEnabledWithParsedKeywordsAndTargets() {
        vm.startNew()
        assertTrue(vm.state.value.editor!!.isNew)
        assertFalse(vm.state.value.editor!!.canSave)
        vm.updateDraft {
            it.copy(
                name = "  项目群日报 ",
                instruction = "整理成日报",
                keywords = "项目，日报, 周会、 ,",
                agents = setOf(AgentId.CLAUDE, AgentId.DOUBAO),
            )
        }
        assertTrue(vm.state.value.editor!!.canSave)
        vm.saveDraft()

        assertNull(vm.state.value.editor)
        val saved = vm.state.value.mine.single()
        assertEquals("项目群日报", saved.name)
        assertTrue(saved.enabled)
        assertFalse(saved.isOfficial)
        assertEquals(listOf("项目", "日报", "周会"), saved.keywords)
        assertEquals(listOf(AgentId.CLAUDE, AgentId.DOUBAO), saved.compatibleAgents)
        assertEquals(saved, reloaded().settings.scenes.first { it.id == saved.id })
    }

    @Test
    fun blankNameOrNoTargetCannotBeSaved() {
        vm.startNew()
        vm.updateDraft { it.copy(name = "   ") }
        vm.saveDraft()
        assertTrue(vm.state.value.mine.isEmpty())
        assertNotNull(vm.state.value.editor)

        vm.updateDraft { it.copy(name = "x", agents = emptySet()) }
        vm.saveDraft()
        assertTrue(vm.state.value.mine.isEmpty())
    }

    @Test
    fun editingKeepsTheSwitchAndOtherFields() {
        val original = WeChatScene(
            name = "旧名", instruction = "旧", outputSpec = "格式", enabled = true,
            author = "我", requiredSkillIDs = listOf("skill.a"),
        )
        store.setSettings(store.current().settings.add(original))
        vm = ScenesViewModel(store, Dispatchers.Main)
        vm.setEnabled(original.id, false)

        vm.startEdit(original.id)
        vm.updateDraft { it.copy(name = "新名", instruction = "新") }
        vm.saveDraft()

        val saved = vm.state.value.mine.single()
        assertEquals("新名", saved.name)
        assertEquals("新", saved.instruction)
        assertFalse(saved.enabled)
        assertEquals("我", saved.author)
        assertEquals(listOf("skill.a"), saved.requiredSkillIDs)
    }

    @Test
    fun officialSceneIsReadOnlyButCanBeCopied() {
        val official = vm.state.value.official.first()
        vm.startEdit(official.id)
        val draft = vm.state.value.editor!!
        assertTrue(draft.isOfficial)
        assertFalse(draft.canSave)
        vm.saveDraft()
        vm.delete(official.id)
        assertEquals(official, scene(official.id))

        vm.copyOfficial(official.id)
        assertNull(vm.state.value.editor)
        val copy = vm.state.value.mine.single()
        assertNotEquals(official.id, copy.id)
        assertTrue(copy.enabled)
        assertFalse(copy.isOfficial)
        assertEquals(official.instruction, copy.instruction)
        assertEquals(ScenesNotice.Copied(copy.name), vm.state.value.notice)
    }

    private fun assertNotEquals(a: Any, b: Any) = assertTrue("$a == $b", a != b)

    @Test
    fun deleteRemovesMySceneAndItsGroupBindings() {
        vm.startNew()
        vm.updateDraft { it.copy(name = "要删的", instruction = "x") }
        vm.saveDraft()
        val doomed = vm.state.value.mine.single().id
        val official = vm.state.value.official.first().id
        store.bind("产品群", listOf(doomed, official), setOf("甲"))

        vm.delete(doomed)

        assertTrue(vm.state.value.mine.isEmpty())
        assertEquals(listOf(official), vm.state.value.groups.single().scenes.map { it.id })
        assertTrue(reloaded().settings.scenes.none { it.id == doomed })
    }

    // MARK: 导入导出

    @Test
    fun importsV1AndV2PackagesFromMacTests() {
        val v1 = """
            {
              "schemaVersion": 1,
              "id": "example.v1",
              "name": "旧任务",
              "version": "1.0.0",
              "instruction": "整理",
              "outputSpec": "输出"
            }
        """.trimIndent()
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
        """.trimIndent()

        vm.importJson(listOf(v1, v2))

        assertEquals(ScenesNotice.Imported(2), vm.state.value.notice)
        val v1Scene = scene("example.v1")
        assertEquals("旧任务", v1Scene.name)
        assertTrue(v1Scene.enabled)
        assertEquals(AgentId.allCases, v1Scene.compatibleAgents)
        val v2Scene = scene("example.v2")
        assertEquals(listOf(AgentId.CHATGPT_CODEX), v2Scene.compatibleAgents)
        assertTrue(v2Scene.enabled)
        assertTrue(reloaded().settings.scenes.any { it.id == "example.v1" && it.enabled })
    }

    @Test
    fun importsMacExportedArrayWithEscapedSlashesAndSortedKeys() {
        // Mac / iOS 的 ScenePackage.encoder()：美化、键排序、"/" 转义。
        val export = """
            [
              {
                "applicability" : "站会纪要",
                "author" : "小明",
                "compatibleAgents" : [
                  "claude",
                  "weSight"
                ],
                "id" : "6C0B3F44-2D3E-4C4B-9E64-3E5E3F6E7A10",
                "instruction" : "按 2026\/11\/25 的格式整理",
                "isOfficial" : false,
                "keywords" : [
                  "站会"
                ],
                "name" : "站会",
                "outputSpec" : "列表",
                "requiredSkillIDs" : [],
                "schemaVersion" : 3,
                "version" : "1.2.0"
              },
              {
                "id" : "B",
                "instruction" : "i",
                "name" : "第二个",
                "schemaVersion" : 3,
                "version" : "1.0.0"
              }
            ]
        """.trimIndent()

        vm.importJson(listOf(export))

        assertEquals(ScenesNotice.Imported(2), vm.state.value.notice)
        val first = scene("6C0B3F44-2D3E-4C4B-9E64-3E5E3F6E7A10")
        assertEquals("站会", first.name)
        assertEquals("站会纪要", first.summary)
        assertEquals("1.2.0", first.packageVersion)
        assertEquals("按 2026/11/25 的格式整理", first.instruction)
        assertEquals(listOf(AgentId.CLAUDE, AgentId.WE_SIGHT), first.compatibleAgents)
        assertTrue(first.enabled)
        assertEquals("", scene("B").outputSpec)
        assertEquals(2, vm.state.value.mine.size)
    }

    @Test
    fun importingAgainOverwritesContentAndTurnsTheSceneOn() {
        val json = { name: String ->
            """{"schemaVersion":3,"id":"dup","name":"$name","version":"1.0.0","instruction":"i","outputSpec":"o"}"""
        }
        vm.importJson(listOf(json("第一版")))
        vm.setEnabled("dup", false)

        vm.importJson(listOf(json("第二版")))

        assertEquals(1, vm.state.value.mine.size)
        assertEquals("第二版", scene("dup").name)
        assertTrue(scene("dup").enabled)
    }

    @Test
    fun badImportChangesNothing() {
        val good = """{"schemaVersion":3,"id":"ok","name":"好","version":"1","instruction":"i","outputSpec":"o"}"""
        val before = store.settings.value

        vm.importJson(listOf("not json"))
        assertTrue(vm.state.value.notice is ScenesNotice.ImportFailed)
        assertEquals(before, store.settings.value)

        // 一个坏、一个好：整体失败，好的那个也不进来。
        vm.importJson(listOf(good, """{"schemaVersion":3,"id":"bad"}"""))
        assertTrue(vm.state.value.notice is ScenesNotice.ImportFailed)
        assertEquals(before, store.settings.value)
        assertFalse(File(dir, SceneStore.SETTINGS_FILE).exists())
    }

    @Test
    fun exportThenImportRoundTripsMyScenes() {
        assertNull(vm.exportText())
        vm.startNew()
        vm.updateDraft {
            it.copy(name = "往返", summary = "说明", instruction = "整理 {{skill:wechatbridge.wechat-article-extract}}", keywords = "a，b")
        }
        vm.saveDraft()
        val mine = vm.state.value.mine.single()

        val text = vm.exportText()!!
        assertEquals(1, vm.exportCount())
        assertEquals(listOf(mine.id), SceneJson.decodePackages(text).map { it.id })
        // 官方场景不导出。
        assertTrue(SceneJson.decodePackages(text).none { it.isOfficial })

        val other = ScenesViewModel(SceneStore(File(temp.root, "other")), Dispatchers.Main)
        other.importJson(listOf(text))
        val imported = other.state.value.mine.single()
        assertEquals(mine.id, imported.id)
        assertEquals("往返", imported.name)
        assertEquals(listOf("a", "b"), imported.keywords)
        assertEquals(mine.instruction, imported.instruction)
        assertEquals(mine.compatibleAgents, imported.compatibleAgents)
        assertTrue(imported.enabled)
    }

    // MARK: 群绑定

    @Test
    fun groupsListBoundScenesAndCanBeUnbound() {
        val ids = vm.state.value.official.take(2).map { it.id }
        store.bind("产品群", ids, setOf("甲", "乙"))
        store.bind("空绑定群", emptyList(), setOf("丙"))
        store.rememberGroup("只记住的群", ids[0], setOf("丁"), null)

        val groups = vm.state.value.groups
        assertEquals(listOf("产品群"), groups.map { it.displayName })
        assertEquals(ids, groups.single().scenes.map { it.id })
        assertTrue(groups.single().scenes.all { it.name != null })

        vm.unbind("产品群", ids[0])
        assertEquals(listOf(ids[1]), vm.state.value.groups.single().scenes.map { it.id })
        assertEquals(listOf(ids[1]), reloaded().memories[GroupName.normalize("产品群")]!!.boundSceneIDs)
        // 群的发言人记忆不受影响。
        assertEquals(setOf("甲", "乙"), reloaded().memories[GroupName.normalize("产品群")]!!.senders)

        vm.unbindAll("产品群")
        assertTrue(vm.state.value.groups.isEmpty())
    }

    @Test
    fun boundDisabledAndMissingScenesAreMarked() {
        val official = vm.state.value.official.first()
        vm.setEnabled(official.id, false)
        store.bind("群", listOf(official.id, "gone"), emptySet())

        val scenes = vm.state.value.groups.single().scenes
        assertEquals(BoundScene(official.id, official.name, false), scenes[0])
        assertEquals(BoundScene("gone", null, false), scenes[1])
    }

    @Test
    fun parseKeywordsSplitsOnAllThreeSeparators() {
        assertEquals(listOf("a", "b", "c", "d"), ScenesViewModel.parseKeywords(" a,b，c、 d ,, "))
        assertTrue(ScenesViewModel.parseKeywords("  ").isEmpty())
        assertEquals(SceneSettings.standardOutputSpec, SceneDraft().outputSpec)
    }
}
