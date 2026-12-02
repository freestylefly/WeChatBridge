package com.xiangming.wechatbridge.core.scene

/**
 * A target that can carry an Agent Skill. Port of the Swift `AgentID` enum,
 * reduced to what scenes need: the raw values, which are the JSON strings
 * shared with the Mac and iOS apps. Display names, bundle identifiers and
 * logos are platform concerns and stay out of :core.
 *
 * Order matches Swift's `allCases`; it is the default for
 * `compatibleAgents`, so it is part of the JSON contract.
 */
enum class AgentId(val rawValue: String) {
    CHATGPT_CODEX("chatGPTCodex"),
    CLAUDE("claude"),
    DOUBAO("doubao"),
    QWEN_WORK("qwenWork"),
    WORK_BUDDY("workBuddy"),
    WE_SIGHT("weSight"),
    ;

    companion object {
        /** Swift's `allCases`. */
        val allCases: List<AgentId> = entries.toList()

        /** Swift's `AgentID(rawValue:)`: exact, case-sensitive. */
        fun fromRawValue(raw: String): AgentId? = entries.firstOrNull { it.rawValue == raw }
    }
}
