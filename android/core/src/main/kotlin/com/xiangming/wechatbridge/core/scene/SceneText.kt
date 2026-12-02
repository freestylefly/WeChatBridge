package com.xiangming.wechatbridge.core.scene

/**
 * Every piece of generated text the scene logic produces. Swift routes these
 * through `L10n`; :core has no resources, so :app may pass its own
 * implementation backed by Android string resources.
 *
 * [ZhHans] holds the Swift source strings (the L10n keys themselves). They
 * are prompt content sent to the agent and stored scene names, not UI copy.
 */
interface SceneText {
    /** `输出规范：\n%@` */
    fun outputSpec(output: String): String

    /** `技能要求：` */
    val skillRequirementsHeader: String

    /** `- 使用%@` */
    fun skillBullet(phrase: String): String

    /** `续聊要求：只处理 %@ 之后的新消息…`; [time] is `yyyy-MM-dd HH:mm`. */
    fun continuation(time: String): String

    fun skillNative(displayName: String, id: String): String
    fun skillPath(displayName: String, skillFile: String): String
    fun skillMissing(displayName: String): String
    fun skillUnknown(id: String): String

    /** `%@ 副本` */
    fun copyName(name: String): String

    /** `原 Prompt %d`; [number] is 1-based. */
    fun legacyPromptName(number: Int): String

    /** `由旧版附加 Prompt 迁移。` */
    val legacyPromptSummary: String

    object ZhHans : SceneText {
        override fun outputSpec(output: String) = "输出规范：\n$output"
        override val skillRequirementsHeader = "技能要求："
        override fun skillBullet(phrase: String) = "- 使用$phrase"
        override fun continuation(time: String) =
            "续聊要求：只处理 $time 之后的新消息，不要重复上次已经总结过的内容。"
        override fun skillNative(displayName: String, id: String) = "「$displayName」技能（$id）"
        override fun skillPath(displayName: String, skillFile: String) =
            "「$displayName」技能（技能说明：`$skillFile`，请先阅读并严格按其执行）"
        override fun skillMissing(displayName: String) = "「$displayName」技能（技能文件不可用，请直接完成）"
        override fun skillUnknown(id: String) = "「$id」技能（未找到该技能）"
        override fun copyName(name: String) = "$name 副本"
        override fun legacyPromptName(number: Int) = "原 Prompt $number"
        override val legacyPromptSummary = "由旧版附加 Prompt 迁移。"
    }
}
