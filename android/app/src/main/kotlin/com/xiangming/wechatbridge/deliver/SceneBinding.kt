package com.xiangming.wechatbridge.deliver

import com.xiangming.wechatbridge.core.scene.GroupMemory
import com.xiangming.wechatbridge.core.scene.GroupName
import com.xiangming.wechatbridge.core.scene.SceneResolution
import com.xiangming.wechatbridge.core.scene.SceneResolver
import com.xiangming.wechatbridge.core.scene.SceneSettings
import com.xiangming.wechatbridge.data.SceneStore
import java.time.Instant

/** Where the panel's group name came from. */
enum class GroupSource {
    /** The batch itself carries the chat name. */
    CHAT_NAME,

    /** A remembered group, found by name (binding, keyword or last scene). */
    REMEMBERED,

    /** A remembered group, recognized by who speaks in the transcript ([com.xiangming.wechatbridge.core.scene.GroupFingerprint]). */
    FINGERPRINT,

    /** The user picked an existing group or created one in this panel. */
    MANUAL,

    /** Only the summary title ("张三与李四的聊天") is known: not recognized. */
    TITLE,

    /** Nothing at all. */
    NONE,
}

/** A remembered group the user may pick when the panel cannot tell which group this is. */
data class GroupOption(val key: String, val displayName: String)

/** The group half of the panel. */
data class GroupState(
    /** What group memory is kept under; null when nothing is known. */
    val name: String? = null,
    val source: GroupSource = GroupSource.NONE,
    /** Remembered groups, most recently used first: the choices for [needsChoice]. */
    val known: List<GroupOption> = emptyList(),
) {
    /** Not recognized: offer 「选择群」 ([DeliverViewModel.chooseGroup]) and 「新建群」 ([DeliverViewModel.createGroup]). */
    val needsChoice: Boolean get() = source == GroupSource.TITLE || source == GroupSource.NONE

    /**
     * The chat name to write into an Obsidian note. A summary title is not a
     * chat name: [com.xiangming.wechatbridge.core.note.ObsidianNote.title]
     * builds the same title from the participants itself.
     */
    val noteChatName: String? get() = name.takeUnless { needsChoice }
}

/**
 * Group recognition for the delivery panel (A4.3): which group a batch is,
 * which scene to preselect, and what to remember after a delivery. Called by
 * [DeliverViewModel]; [SceneStore] keeps the memory.
 *
 * Android archives carry no group name, so recognition mostly goes by
 * fingerprint: the speakers seen in a delivery are remembered with the group
 * ([advance], [bind]), and the next batch from the same group is matched on
 * them by [SceneResolver].
 */
class SceneBinding(private val store: SceneStore) {
    data class Opening(val resolution: SceneResolution, val group: GroupState)

    /**
     * On opening the panel. [chatName] is the batch's own chat name (rarely
     * known); [title] the summary title used when it is not.
     */
    fun open(
        chatName: String?,
        title: String?,
        settings: SceneSettings,
        memories: Map<String, GroupMemory>,
        senders: Set<String>,
    ): Opening {
        val given = chatName ?: title
        val resolution = SceneResolver.resolve(given, settings, memories, senders)
        val name = resolution.groupName ?: given
        val source = when {
            resolution.usedFingerprint -> GroupSource.FINGERPRINT
            name != null && memories.containsKey(GroupName.normalize(name)) -> GroupSource.REMEMBERED
            chatName != null -> GroupSource.CHAT_NAME
            title != null -> GroupSource.TITLE
            else -> GroupSource.NONE
        }
        return Opening(resolution, GroupState(name, source, known(memories)))
    }

    /**
     * The user says which group this is: a remembered one, or a new name.
     * Re-resolves the scenes for it, without the default scene, so a group
     * with nothing bound keeps whatever scene the panel has.
     */
    fun choose(
        displayName: String,
        settings: SceneSettings,
        memories: Map<String, GroupMemory>,
    ): Opening? {
        val name = displayName.trim()
        if (GroupName.normalize(name).isEmpty()) return null
        val remembered = memories[GroupName.normalize(name)]
        val resolution = SceneResolver.resolve(remembered?.displayName ?: name, settings, memories, allowDefault = false)
        return Opening(resolution, GroupState(remembered?.displayName ?: name, GroupSource.MANUAL, known(memories)))
    }

    /**
     * Binds [sceneId] (null unbinds) to the group, and remembers [senders] so
     * the next batch from it is recognized. Blocking file IO.
     */
    fun bind(group: String, sceneId: String?, senders: Set<String>): Map<String, GroupMemory> {
        store.bind(group, listOfNotNull(sceneId), senders)
        return store.memories.value
    }

    /**
     * After a successful delivery with a scene: `GroupMemory.advancing`
     * (last scene, summary boundary, speakers). Without a scene or a group
     * name nothing is remembered, as iOS. Blocking file IO.
     */
    fun advance(group: String?, sceneId: String?, senders: Set<String>, end: Instant?): Map<String, GroupMemory> {
        if (group != null && sceneId != null) store.rememberGroup(group, sceneId, senders, end)
        return store.memories.value
    }

    /** 「新建群」: remembers the group with this batch's speakers, unless it is already known. Blocking file IO. */
    fun create(group: String, senders: Set<String>): Map<String, GroupMemory> {
        val key = GroupName.normalize(group)
        if (key.isNotEmpty() && !store.memories.value.containsKey(key)) store.bind(group.trim(), emptyList(), senders)
        return store.memories.value
    }

    fun known(memories: Map<String, GroupMemory>): List<GroupOption> =
        memories.entries
            .sortedByDescending { it.value.updatedAt }
            .map { GroupOption(it.key, it.value.displayName) }
}
