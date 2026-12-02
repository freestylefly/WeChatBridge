package com.xiangming.wechatbridge.core.scene

/**
 * The skill id rule shared with the Mac app: lowercase letters, digits and
 * single hyphens, at most 64 characters. Only the parts scenes depend on are
 * ported (validation, legacy id migration); installing skills is not.
 */
object SkillId {
    const val MAX_LENGTH = 64

    // `$` also matches before a final line terminator, as it does in ICU.
    private val pattern = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")

    /** Pre-spec ids (dotted) mapped to their spec-compliant replacements. */
    private val legacy = mapOf(
        "wechatbridge.wechat-article-extract" to "wechat-article-extract",
        "wechatbridge.video-information-reading" to "video-information-reading",
    )

    fun isValid(id: String?): Boolean {
        if (id.isNullOrEmpty() || graphemeCount(id) > MAX_LENGTH) return false
        return pattern.containsMatchIn(id)
    }

    /** The current id for [id]; unknown ids pass through unchanged. */
    fun migrate(id: String): String = legacy[id] ?: id

    /** Rewrites legacy ids in a scene's declared skills and inline references. */
    fun migrate(scene: WeChatScene): WeChatScene {
        val ids = LinkedHashSet<String>()
        for (id in scene.requiredSkillIDs) ids.add(migrate(id))
        return scene.copy(
            requiredSkillIDs = ids.toList(),
            instruction = SkillReference.replace(scene.instruction) { SkillReference.token(migrate(it)) },
            outputSpec = SkillReference.replace(scene.outputSpec) { SkillReference.token(migrate(it)) },
        )
    }
}

/** Inline skill references inside scene prompts: `{{skill:id}}`. */
object SkillReference {
    // ICU's `\s` is [\t\n\f\r\p{Z}]; Java's default `\s` is ASCII only.
    private val tokenPattern = Regex("""\{\{skill:([^\t\n\u000C\r\p{Z}{}]+)\}\}""")

    fun token(id: String): String = "{{skill:$id}}"

    /** Valid referenced ids in first-appearance order, without duplicates. */
    fun parse(text: String?): List<String> = captures(text).filter { SkillId.isValid(it) }.distinct()

    /** Referenced ids that break the [SkillId] rule. */
    fun invalid(text: String?): List<String> = captures(text).filter { !SkillId.isValid(it) }.distinct()

    /**
     * Replaces every token with [render]'s text. Tokens whose id is invalid
     * are left verbatim; legacy dotted ids are handed over so migration can
     * rewrite them.
     */
    fun replace(text: String?, render: (String) -> String): String {
        if (text.isNullOrEmpty()) return text ?: ""
        return tokenPattern.replace(text) { match ->
            val id = match.groupValues[1]
            if (SkillId.isValid(id) || SkillId.migrate(id) != id) render(id) else match.value
        }
    }

    private fun captures(text: String?): List<String> {
        if (text.isNullOrEmpty()) return emptyList()
        return tokenPattern.findAll(text).map { it.groupValues[1] }.toList()
    }
}

/** How one referenced skill reaches the destination agent. */
enum class SkillRenderMode {
    /** Installed in the agent's own skill system: name it. */
    NATIVE,

    /** A local copy exists: the prompt points at its SKILL.md. */
    PATH,

    /** Known skill whose copy is absent: the agent proceeds without it. */
    MISSING,

    /** Nothing knows this id. */
    UNKNOWN,
}

/** One skill resolved for one destination. */
data class SkillResolution(
    val id: String,
    val displayName: String,
    val mode: SkillRenderMode,
    val skillFile: String? = null,
)

/** Everything [ScenePrompt] needs to turn `{{skill:id}}` into agent-facing text. */
class SkillRenderContext(
    val agent: AgentId?,
    private val resolver: (String) -> SkillResolution,
) {
    fun resolve(id: String): SkillResolution = resolver(id)

    /** Reads naturally after a verb, so it works inline and as a bullet. */
    fun phrase(id: String, text: SceneText = SceneText.ZhHans): String {
        val skill = resolve(id)
        return when (skill.mode) {
            SkillRenderMode.NATIVE -> text.skillNative(skill.displayName, skill.id)
            SkillRenderMode.PATH -> text.skillPath(skill.displayName, skill.skillFile ?: "")
            SkillRenderMode.MISSING -> text.skillMissing(skill.displayName)
            SkillRenderMode.UNKNOWN -> text.skillUnknown(skill.id)
        }
    }
}
