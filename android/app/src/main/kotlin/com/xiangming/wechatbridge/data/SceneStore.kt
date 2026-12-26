package com.xiangming.wechatbridge.data

import com.xiangming.wechatbridge.core.scene.GroupMemory
import com.xiangming.wechatbridge.core.scene.GroupName
import com.xiangming.wechatbridge.core.scene.SceneJson
import com.xiangming.wechatbridge.core.scene.SceneSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Instant

/**
 * Scenes and group memory, in `<filesDir>/scenes.json` and
 * `<filesDir>/group-memories.json` (android-plan §3.3). The JSON is what
 * [SceneJson] writes, the same as the Swift `Codable` output the Mac and iOS
 * apps keep under `scenes.v3` / `groupMemory.v1`, so a file moves between
 * platforms unchanged. Port of the scene half of iOS `Preferences`.
 *
 * Blocking file IO behind one lock: call from a background dispatcher. The
 * files are read on first use. A file that does not decode is kept beside the
 * original as `<name>.corrupt` and the defaults are used, as iOS falls back to
 * `makeDefault()` / `[:]`, but without losing what was there.
 */
class SceneStore(
    private val directory: File,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val lock = Any()
    private var loaded = false
    private val _settings = MutableStateFlow(SceneSettings.makeDefault().installOfficialScenes())
    private val _memories = MutableStateFlow<Map<String, GroupMemory>>(emptyMap())
    private val _lastError = MutableStateFlow<Throwable?>(null)

    /** Valid after the first blocking call ([load], [current], any edit). */
    val settings: StateFlow<SceneSettings> = _settings.asStateFlow()

    /** Normalized group name ([GroupName.normalize]) to memory. */
    val memories: StateFlow<Map<String, GroupMemory>> = _memories.asStateFlow()

    /** The last read or write failure, for diagnostics. */
    val lastError: StateFlow<Throwable?> = _lastError.asStateFlow()

    val settingsFile: File get() = File(directory, SETTINGS_FILE)
    val memoriesFile: File get() = File(directory, MEMORIES_FILE)

    data class Snapshot(val settings: SceneSettings, val memories: Map<String, GroupMemory>)

    /** Reads both files once; later calls are no-ops. */
    fun load() {
        synchronized(lock) { loadLocked() }
    }

    fun current(): Snapshot = synchronized(lock) {
        loadLocked()
        Snapshot(_settings.value, _memories.value)
    }

    fun setSettings(settings: SceneSettings) {
        synchronized(lock) {
            loadLocked()
            _settings.value = settings
            write(settingsFile, SceneJson.encodeSettings(settings))
        }
    }

    /** iOS `Preferences.rememberGroup`: after a delivery with a scene. A blank name is ignored. */
    fun rememberGroup(displayName: String, sceneID: String, senders: Set<String>, end: Instant?) {
        val key = GroupName.normalize(displayName)
        if (key.isEmpty()) return
        editMemories { memories ->
            memories + (key to GroupMemory.advancing(memories[key], displayName, sceneID, senders, end, clock.instant()))
        }
    }

    /** iOS `Preferences.bind`: the scenes the user bound to a group, plus the speakers seen. */
    fun bind(displayName: String, sceneIDs: List<String>, senders: Set<String>) {
        val key = GroupName.normalize(displayName)
        if (key.isEmpty()) return
        editMemories { memories ->
            val existing = memories[key] ?: GroupMemory(displayName = displayName, updatedAt = clock.instant())
            val updated = existing.copy(
                boundSceneIDs = sceneIDs,
                senders = LinkedHashSet(existing.senders).apply { addAll(senders) },
                updatedAt = clock.instant(),
            )
            memories + (key to updated)
        }
    }

    fun forgetGroup(displayName: String) {
        val key = GroupName.normalize(displayName)
        editMemories { it - key }
    }

    private fun editMemories(edit: (Map<String, GroupMemory>) -> Map<String, GroupMemory>) {
        synchronized(lock) {
            loadLocked()
            val next = edit(_memories.value)
            _memories.value = next
            write(memoriesFile, SceneJson.encodeMemories(next))
        }
    }

    private fun loadLocked() {
        if (loaded) return
        loaded = true
        read(settingsFile) { SceneJson.decodeSettings(it) }?.let { _settings.value = it }
        read(memoriesFile) { SceneJson.decodeMemories(it) }?.let { _memories.value = it }
    }

    private fun <T> read(file: File, decode: (String) -> T): T? {
        if (!file.isFile) return null
        return try {
            decode(file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            _lastError.value = e
            runCatching { file.copyTo(File(file.path + CORRUPT_SUFFIX), overwrite = true) }
            null
        }
    }

    /** Temp file and rename in the same directory, so a crash never leaves half a file. */
    private fun write(file: File, text: String) {
        try {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("cannot create $directory")
            val temp = File(directory, ".${file.name}.tmp")
            temp.writeText(text, Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.delete()
                if (!temp.renameTo(file)) throw IOException("cannot replace $file")
            }
        } catch (e: Exception) {
            _lastError.value = e
        }
    }

    companion object {
        const val SETTINGS_FILE = "scenes.json"
        const val MEMORIES_FILE = "group-memories.json"
        const val CORRUPT_SUFFIX = ".corrupt"
    }
}
