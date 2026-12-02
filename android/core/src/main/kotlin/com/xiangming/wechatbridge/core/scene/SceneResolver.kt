package com.xiangming.wechatbridge.core.scene

/** Why a scene was preselected. `rawValue` matches the Swift enum. */
enum class SceneMatchSource(val rawValue: String) {
    BINDING("binding"),
    KEYWORD("keyword"),
    FINGERPRINT("fingerprint"),
    LAST_USED("lastUsed"),
    DEFAULT_SCENE("defaultScene"),
    NONE("none"),
}

data class SceneResolution(
    val scenes: List<WeChatScene>,
    val groupName: String?,
    val usedFingerprint: Boolean,
    val source: SceneMatchSource,
) {
    val scene: WeChatScene? get() = scenes.firstOrNull()
}

object SceneResolver {
    /**
     * Picks the candidate scenes for one incoming chat. In order:
     *
     * 1. the group is known by name: its bound scenes, else a keyword match on its name;
     * 2. a keyword match on the given name;
     * 3. the group is recognized by its speakers ([GroupFingerprint]): its
     *    bound scenes, else its last scene, else a keyword match on its name;
     * 4. the group is known by name: its last scene;
     * 5. the default scene, when [allowDefault].
     *
     * Only enabled scenes are ever returned. Pass a null [groupName] when
     * the name is unknown, which is the usual case on Android.
     */
    fun resolve(
        groupName: String?,
        settings: SceneSettings,
        memories: Map<String, GroupMemory>,
        senders: Set<String> = emptySet(),
        allowDefault: Boolean = true,
    ): SceneResolution {
        val named = groupName?.let { memories[GroupName.normalize(it)] }
        if (named != null) {
            val scenes = settings.scenes(named.boundSceneIDs)
            if (scenes.isNotEmpty()) {
                return SceneResolution(scenes, named.displayName, false, SceneMatchSource.BINDING)
            }
            keywordMatch(named.displayName, settings)?.let {
                return SceneResolution(listOf(it), named.displayName, false, SceneMatchSource.KEYWORD)
            }
        }

        if (groupName != null) {
            keywordMatch(groupName, settings)?.let {
                return SceneResolution(listOf(it), groupName, false, SceneMatchSource.KEYWORD)
            }
        }

        val recognized = if (senders.isEmpty()) null else GroupFingerprint.match(senders, memories)?.let { memories[it] }
        if (recognized != null) {
            val scenes = settings.scenes(recognized.boundSceneIDs)
            if (scenes.isNotEmpty()) {
                return SceneResolution(scenes, recognized.displayName, true, SceneMatchSource.FINGERPRINT)
            }
            settings.scene(recognized.lastSceneID)?.let {
                return SceneResolution(listOf(it), recognized.displayName, true, SceneMatchSource.LAST_USED)
            }
            keywordMatch(recognized.displayName, settings)?.let {
                return SceneResolution(listOf(it), recognized.displayName, true, SceneMatchSource.KEYWORD)
            }
        }

        if (named != null) {
            settings.scene(named.lastSceneID)?.let {
                return SceneResolution(listOf(it), named.displayName, false, SceneMatchSource.LAST_USED)
            }
        }

        val fallback = if (allowDefault) settings.defaultScene() else null
        return SceneResolution(
            scenes = listOfNotNull(fallback),
            groupName = groupName,
            usedFingerprint = false,
            source = if (fallback == null) SceneMatchSource.NONE else SceneMatchSource.DEFAULT_SCENE,
        )
    }

    /** The enabled scene with the longest keyword contained in the name; the first such scene wins a tie. */
    private fun keywordMatch(displayName: String, settings: SceneSettings): WeChatScene? {
        val name = GroupName.normalize(displayName)
        var best: WeChatScene? = null
        var bestLength = 0
        for (scene in settings.enabledScenes) {
            for (raw in scene.keywords) {
                val keyword = GroupName.normalize(raw)
                if (keyword.isEmpty() || !name.contains(keyword)) continue
                val length = graphemeCount(keyword)
                if (best == null || length > bestLength) {
                    best = scene
                    bestLength = length
                }
            }
        }
        return best
    }
}
