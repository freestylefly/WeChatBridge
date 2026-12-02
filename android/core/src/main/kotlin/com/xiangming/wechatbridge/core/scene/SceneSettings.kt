package com.xiangming.wechatbridge.core.scene

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The scene library and its forward attachment switch.
 *
 * Immutable: every edit returns a new value. Like the Swift struct, the
 * invariants (unique non-empty ids; the default scene exists and is enabled)
 * are re-established by construction, [add], [remove] and [replace], but not
 * by [setEnabled], which only flips one switch.
 */
@Serializable(with = SceneSettingsSerializer::class)
class SceneSettings private constructor(
    val scenes: List<WeChatScene>,
    val defaultSceneID: String?,
    val attachToForwards: Boolean,
    @Suppress("UNUSED_PARAMETER") raw: Unit,
) {
    constructor(
        scenes: List<WeChatScene>,
        defaultSceneID: String? = null,
        attachToForwards: Boolean = false,
    ) : this(
        unique(scenes),
        defaultSceneID.takeIf { id -> unique(scenes).any { it.id == id && it.enabled } },
        attachToForwards,
        Unit,
    )

    /** Re-normalizes, like assigning the fields and running Swift's memberwise init. */
    fun copy(
        scenes: List<WeChatScene> = this.scenes,
        defaultSceneID: String? = this.defaultSceneID,
        attachToForwards: Boolean = this.attachToForwards,
    ): SceneSettings = SceneSettings(scenes, defaultSceneID, attachToForwards)

    /**
     * Adds missing official scenes, resets the prompt and skill wiring of
     * stored official ones to the shipped version (they are read-only
     * templates), and migrates legacy skill ids everywhere.
     */
    fun installOfficialScenes(): SceneSettings {
        val starters = OfficialScenes.starterScenes
        val existing = scenes.map { it.id }.toSet()
        val all = (scenes + starters.filter { it.id !in existing }).toMutableList()
        for (starter in starters) {
            val index = all.indexOfFirst { it.id == starter.id && it.isOfficial }
            if (index < 0) continue
            all[index] = all[index].copy(
                compatibleAgents = starter.compatibleAgents,
                instruction = starter.instruction,
                outputSpec = starter.outputSpec,
                requiredSkillIDs = starter.requiredSkillIDs,
            )
        }
        return SceneSettings(all.map(SkillId::migrate), defaultSceneID, attachToForwards, Unit)
    }

    val enabledScenes: List<WeChatScene> get() = scenes.filter { it.enabled }

    /** Only finds enabled scenes. To read or flip the switch itself, use [scenes] and [setEnabled]. */
    fun scene(id: String?): WeChatScene? {
        if (id == null) return null
        return scenes.firstOrNull { it.id == id && it.enabled }
    }

    /** Returns enabled scenes in library order, regardless of binding order. */
    fun scenes(ids: Collection<String>): List<WeChatScene> {
        val wanted = ids.toSet()
        return scenes.filter { it.enabled && it.id in wanted }
    }

    fun defaultScene(): WeChatScene? = scene(defaultSceneID)

    fun add(scene: WeChatScene): SceneSettings = SceneSettings(scenes + scene, defaultSceneID, attachToForwards)

    fun remove(id: String): SceneSettings =
        SceneSettings(scenes.filter { it.id != id }, defaultSceneID, attachToForwards)

    /** Replaces the scene with the same id but keeps its stored switch; adds it when missing. */
    fun replace(scene: WeChatScene): SceneSettings {
        val index = scenes.indexOfFirst { it.id == scene.id }
        if (index < 0) return add(scene)
        val updated = scenes.toMutableList()
        updated[index] = scene.copy(enabled = scenes[index].enabled)
        return SceneSettings(updated, defaultSceneID, attachToForwards)
    }

    /**
     * Flips one scene's switch and nothing else (Swift callers write
     * `scenes[index].enabled` directly). The default scene id is kept even
     * when its scene is switched off; [scene] and [defaultScene] ignore
     * disabled scenes, and the next [add], [remove] or [replace] clears it.
     */
    fun setEnabled(id: String, enabled: Boolean): SceneSettings {
        val index = scenes.indexOfFirst { it.id == id }
        if (index < 0 || scenes[index].enabled == enabled) return this
        val updated = scenes.toMutableList()
        updated[index] = scenes[index].copy(enabled = enabled)
        return SceneSettings(updated, defaultSceneID, attachToForwards, Unit)
    }

    /** An editable, enabled copy with a fresh id. */
    fun copiedAsUserTask(scene: WeChatScene, text: SceneText = SceneText.ZhHans): WeChatScene = WeChatScene(
        name = text.copyName(scene.name),
        summary = scene.summary,
        instruction = scene.instruction,
        outputSpec = scene.outputSpec,
        keywords = scene.keywords,
        enabled = true,
        packageVersion = scene.packageVersion,
        author = "",
        applicability = scene.applicability,
        requiredSkillIDs = scene.requiredSkillIDs,
        compatibleAgents = scene.compatibleAgents,
        isOfficial = false,
    )

    /** `defaultSceneID` is omitted when null, as Swift's synthesized encoding does. */
    fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonElement>("scenes" to JsonArray(scenes.map { it.toJson() }))
        defaultSceneID?.let { fields["defaultSceneID"] = JsonPrimitive(it) }
        fields["attachToForwards"] = JsonPrimitive(attachToForwards)
        return JsonObject(fields)
    }

    override fun equals(other: Any?): Boolean = other is SceneSettings &&
        other.scenes == scenes && other.defaultSceneID == defaultSceneID && other.attachToForwards == attachToForwards

    override fun hashCode(): Int = 31 * (31 * scenes.hashCode() + (defaultSceneID?.hashCode() ?: 0)) + attachToForwards.hashCode()

    override fun toString(): String =
        "SceneSettings(scenes=$scenes, defaultSceneID=$defaultSceneID, attachToForwards=$attachToForwards)"

    companion object {
        val starterScenes: List<WeChatScene> get() = OfficialScenes.starterScenes
        val standardOutputSpec: String get() = OfficialScenes.STANDARD_OUTPUT_SPEC

        private fun unique(scenes: List<WeChatScene>) = scenes.filter { it.id.isNotEmpty() }.distinctBy { it.id }

        fun makeDefault(): SceneSettings = SceneSettings(starterScenes)

        private val uuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

        /** Swift decodes these as `UUID` and reads them back upper-cased. */
        private fun uuidString(raw: String, key: String): String {
            if (!uuid.matches(raw)) throw SerializationException("\"$key\": expected a UUID")
            return raw.uppercase()
        }

        fun fromJson(element: JsonElement, text: SceneText = SceneText.ZhHans): SceneSettings {
            val json = element.asObject("SceneSettings")
            json.arrayOrNull("scenes")?.let { stored ->
                return SceneSettings(
                    stored.map(WeChatScene::fromJson),
                    json.stringOrNull("defaultSceneID"),
                    json.boolOrNull("attachToForwards") ?: false,
                    Unit,
                ).installOfficialScenes().copy()
            }

            // The old attached-prompt blob had no `scenes` key. Convert each
            // prompt into a scene and keep the surface switch and selection.
            val prompts = json.arrayOrNull("prompts") ?: JsonArray(emptyList())
            val converted = prompts.mapIndexed { index, item ->
                val prompt = item.asObject("prompt")
                WeChatScene(
                    id = uuidString(prompt.string("id"), "id"),
                    name = text.legacyPromptName(index + 1),
                    summary = text.legacyPromptSummary,
                    instruction = prompt.string("text"),
                    outputSpec = standardOutputSpec,
                    enabled = true,
                    packageVersion = "1.0.0",
                    author = "",
                    applicability = "",
                )
            }
            if (converted.isEmpty()) return makeDefault()
            val scenes = starterScenes + converted
            val selected = json.stringOrNull("selectedID")?.let { uuidString(it, "selectedID") }
            return SceneSettings(
                scenes,
                if (scenes.any { it.id == selected }) selected else converted.first().id,
                json.boolOrNull("attachToForwards") ?: false,
            )
        }
    }
}

internal object SceneSettingsSerializer : JsonObjectSerializer<SceneSettings>("SceneSettings") {
    override fun fromJson(element: JsonElement) = SceneSettings.fromJson(element)
    override fun toJson(value: SceneSettings) = value.toJson()
}
