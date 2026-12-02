package com.xiangming.wechatbridge.ui.scenes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xiangming.wechatbridge.core.scene.AgentId
import com.xiangming.wechatbridge.core.scene.GroupMemory
import com.xiangming.wechatbridge.core.scene.GroupName
import com.xiangming.wechatbridge.core.scene.SceneJson
import com.xiangming.wechatbridge.core.scene.ScenePackage
import com.xiangming.wechatbridge.core.scene.SceneSettings
import com.xiangming.wechatbridge.core.scene.WeChatScene
import com.xiangming.wechatbridge.data.SceneStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 一个群绑定的一个场景；[name] 为 null 表示场景已不存在。 */
data class BoundScene(val id: String, val name: String?, val enabled: Boolean)

data class GroupBinding(val key: String, val displayName: String, val scenes: List<BoundScene>)

/** 编辑页的草稿。文本框的内容放在这里，旋转屏幕不丢。 */
data class SceneDraft(
    /** 新建时为 null。 */
    val sceneId: String? = null,
    val isOfficial: Boolean = false,
    val name: String = "",
    val summary: String = "",
    val instruction: String = "",
    val outputSpec: String = SceneSettings.standardOutputSpec,
    val keywords: String = "",
    val agents: Set<AgentId> = AgentId.allCases.toSet(),
) {
    val isNew: Boolean get() = sceneId == null
    val canSave: Boolean get() = !isOfficial && name.isNotBlank() && agents.isNotEmpty()
}

sealed interface ScenesNotice {
    data class Imported(val count: Int) : ScenesNotice
    data class ImportFailed(val reason: String?) : ScenesNotice
    data class Exported(val count: Int) : ScenesNotice
    data class ExportFailed(val reason: String?) : ScenesNotice
    data object ExportEmpty : ScenesNotice
    data class Copied(val name: String) : ScenesNotice
}

data class ScenesUiState(
    val loaded: Boolean = false,
    val official: List<WeChatScene> = emptyList(),
    val mine: List<WeChatScene> = emptyList(),
    val groups: List<GroupBinding> = emptyList(),
    val editor: SceneDraft? = null,
    val notice: ScenesNotice? = null,
)

/**
 * 场景页状态。开关、编辑、导入导出和群绑定都经 [SceneStore]，列表直接来自
 * `store.settings` / `store.memories`，所以投递面板读到的候选场景会同步变化。
 *
 * 开关只用 [SceneSettings.scenes] + [SceneSettings.setEnabled]（全部场景的启用状态），
 * 不用只查已启用场景的 `scene(id:)`，否则关掉之后就再也打不开了（iOS 踩过的坑）。
 */
class ScenesViewModel(
    private val store: SceneStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val loaded = MutableStateFlow(false)
    private val editor = MutableStateFlow<SceneDraft?>(null)
    private val notice = MutableStateFlow<ScenesNotice?>(null)

    /** 读改写串行，连点开关时不会互相覆盖。 */
    private val mutex = Mutex()

    val state: StateFlow<ScenesUiState> = combine(
        store.settings,
        store.memories,
        loaded,
        editor,
        notice,
    ) { settings, memories, isLoaded, draft, note ->
        val scenes = settings.scenes
        ScenesUiState(
            loaded = isLoaded,
            official = scenes.filter { it.isOfficial },
            mine = scenes.filter { !it.isOfficial },
            groups = bindings(scenes, memories),
            editor = draft,
            notice = note,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ScenesUiState())

    init {
        viewModelScope.launch {
            withContext(ioDispatcher) { store.load() }
            loaded.value = true
        }
    }

    // MARK: 开关

    fun setEnabled(id: String, enabled: Boolean) = edit { snapshot ->
        val next = snapshot.settings.setEnabled(id, enabled)
        if (next !== snapshot.settings) store.setSettings(next)
    }

    // MARK: 编辑

    fun startNew() {
        editor.value = SceneDraft()
    }

    fun startEdit(id: String) {
        val scene = store.settings.value.scenes.firstOrNull { it.id == id } ?: return
        editor.value = SceneDraft(
            sceneId = scene.id,
            isOfficial = scene.isOfficial,
            name = scene.name,
            summary = scene.summary,
            instruction = scene.instruction,
            outputSpec = scene.outputSpec,
            keywords = scene.keywords.joinToString("，"),
            agents = scene.compatibleAgents.toSet(),
        )
    }

    fun updateDraft(change: (SceneDraft) -> SceneDraft) {
        editor.update { draft -> draft?.let(change) }
    }

    fun dismissEditor() {
        editor.value = null
    }

    /** 新建加入并启用；编辑保留原来的开关（[SceneSettings.replace]）。官方场景不能保存。 */
    fun saveDraft() {
        val draft = editor.value ?: return
        if (!draft.canSave) return
        edit { snapshot ->
            val settings = snapshot.settings
            val existing = draft.sceneId?.let { id -> settings.scenes.firstOrNull { it.id == id } }
            if (draft.sceneId != null && (existing == null || existing.isOfficial)) {
                // 场景已被删掉或是官方场景：不凭空再造一个。
                editor.value = null
                return@edit
            }
            val keywords = parseKeywords(draft.keywords)
            val agents = AgentId.allCases.filter { it in draft.agents }
            val next = if (existing == null) {
                settings.add(
                    WeChatScene(
                        name = draft.name.trim(),
                        summary = draft.summary.trim(),
                        instruction = draft.instruction,
                        outputSpec = draft.outputSpec,
                        keywords = keywords,
                        enabled = true,
                        compatibleAgents = agents,
                    ),
                )
            } else {
                settings.replace(
                    existing.copy(
                        name = draft.name.trim(),
                        summary = draft.summary.trim(),
                        instruction = draft.instruction,
                        outputSpec = draft.outputSpec,
                        keywords = keywords,
                        compatibleAgents = agents,
                    ),
                )
            }
            store.setSettings(next)
            editor.value = null
        }
    }

    /** 官方场景复制成可编辑的「我的场景」（已启用，新 id）。 */
    fun copyOfficial(id: String) = edit { snapshot ->
        val settings = snapshot.settings
        val source = settings.scenes.firstOrNull { it.id == id } ?: return@edit
        val copy = settings.copiedAsUserTask(source)
        store.setSettings(settings.add(copy))
        editor.value = null
        notice.value = ScenesNotice.Copied(copy.name)
    }

    /** 只能删「我的场景」；绑定到它的群一并解绑。 */
    fun delete(id: String) = edit { snapshot ->
        val scene = snapshot.settings.scenes.firstOrNull { it.id == id } ?: return@edit
        if (scene.isOfficial) return@edit
        store.setSettings(snapshot.settings.remove(id))
        for (memory in snapshot.memories.values) {
            if (id in memory.boundSceneIDs) {
                store.bind(memory.displayName, memory.boundSceneIDs - id, emptySet())
            }
        }
    }

    // MARK: 导入导出

    /**
     * 每段文本是一个场景包或一组场景包（Mac / iOS 导出的 JSON）。先全部解析，任何一个
     * 失败就整体不导入。导入的场景立刻启用；同 id 的已有场景被覆盖内容、保留位置。
     */
    fun importJson(texts: List<String>) = edit { snapshot ->
        try {
            val packages = texts.flatMap { SceneJson.decodePackages(it.removePrefix("\uFEFF")) }
            var settings = snapshot.settings
            for (pack in packages) {
                settings = settings.replace(pack.scene).setEnabled(pack.id, true)
            }
            val installed = packages.count { pack -> settings.scenes.any { it.id == pack.id } }
            store.setSettings(settings)
            notice.value = ScenesNotice.Imported(installed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice.value = ScenesNotice.ImportFailed(e.message)
        }
    }

    /** 读文件本身失败（没有权限、文件不存在……）。 */
    fun importFailed(reason: String?) {
        notice.value = ScenesNotice.ImportFailed(reason)
    }

    /** 导出「我的场景」的 JSON（与 Mac / iOS 的 `ScenePackage` 数组一致）；没有则为 null。 */
    fun exportText(): String? {
        val mine = state.value.mine
        if (mine.isEmpty()) return null
        return SceneJson.encodePackages(mine.map { ScenePackage(it) })
    }

    fun exportCount(): Int = state.value.mine.size

    fun exportDone(count: Int) {
        notice.value = ScenesNotice.Exported(count)
    }

    fun exportFailed(reason: String?) {
        notice.value = ScenesNotice.ExportFailed(reason)
    }

    fun exportEmpty() {
        notice.value = ScenesNotice.ExportEmpty
    }

    fun consumeNotice() {
        notice.value = null
    }

    // MARK: 群绑定

    fun unbind(groupName: String, sceneId: String) = edit { snapshot ->
        val key = GroupName.normalize(groupName)
        val memory = snapshot.memories[key] ?: return@edit
        if (sceneId !in memory.boundSceneIDs) return@edit
        store.bind(memory.displayName, memory.boundSceneIDs - sceneId, emptySet())
    }

    fun unbindAll(groupName: String) = edit { snapshot ->
        val key = GroupName.normalize(groupName)
        val memory = snapshot.memories[key] ?: return@edit
        if (memory.boundSceneIDs.isEmpty()) return@edit
        store.bind(memory.displayName, emptyList(), emptySet())
    }

    private fun edit(block: (SceneStore.Snapshot) -> Unit) {
        viewModelScope.launch {
            mutex.withLock {
                withContext(ioDispatcher) { block(store.current()) }
            }
        }
    }

    companion object {
        /** iOS 的拆法：逗号、全角逗号、顿号，去掉首尾空白和空项。 */
        fun parseKeywords(text: String): List<String> =
            text.split(',', '，', '、').map { it.trim() }.filter { it.isNotEmpty() }

        internal fun bindings(scenes: List<WeChatScene>, memories: Map<String, GroupMemory>): List<GroupBinding> {
            val byId = scenes.associateBy { it.id }
            return memories.entries
                .filter { it.value.boundSceneIDs.isNotEmpty() }
                .sortedBy { it.value.displayName }
                .map { (key, memory) ->
                    GroupBinding(
                        key = key,
                        displayName = memory.displayName,
                        scenes = memory.boundSceneIDs.map { id ->
                            val scene = byId[id]
                            BoundScene(id, scene?.name, scene?.enabled ?: false)
                        },
                    )
                }
        }
    }
}
