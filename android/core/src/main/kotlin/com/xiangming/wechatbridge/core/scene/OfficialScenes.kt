package com.xiangming.wechatbridge.core.scene

/**
 * The scenes shipped with the app. Ids, versions and skill wiring are shared
 * with the Mac and iOS apps; the wording is the Chinese source text those
 * apps use as their localization keys.
 */
object OfficialScenes {
    const val AUTHOR = "微信流"

    const val STANDARD_OUTPUT_SPEC =
        "输出以下六项：1. 要点；2. 结论；3. 待办；4. 风险；5. 负责人；6. 截止时间。没有信息的项目明确写“无”。"

    val starterScenes: List<WeChatScene> = listOf(
        WeChatScene(
            id = "wechatflow.starter.customer-review",
            name = "客户复盘",
            summary = "提取客户群里的需求、承诺、风险和下一步。",
            instruction = "阅读附件里的聊天记录，聚焦客户需求、业务结论、承诺和下一步推进。",
            outputSpec = STANDARD_OUTPUT_SPEC,
            keywords = listOf("客户", "甲方"),
            enabled = false,
            packageVersion = "1.0.0",
            author = AUTHOR,
            applicability = "适合客户群、售后群和甲方沟通群。",
            isOfficial = true,
        ),
        WeChatScene(
            id = "wechatflow.starter.project-sync",
            name = "项目周会",
            summary = "整理项目进展、阻塞、负责人和截止时间。",
            instruction = "阅读附件里的聊天记录，整理项目进展、决策、阻塞和待办。",
            outputSpec = STANDARD_OUTPUT_SPEC,
            keywords = listOf("项目", "周会"),
            enabled = false,
            packageVersion = "1.0.0",
            author = AUTHOR,
            applicability = "适合项目群、跨团队协作群和固定周会群。",
            isOfficial = true,
        ),
        WeChatScene(
            id = "wechatflow.starter.daily-summary",
            name = "日常摘要",
            summary = "按时间线总结一段群聊，保留关键事实和待办。",
            instruction = "阅读附件里的微信聊天记录，按时间线总结重要信息，不要逐条复述。",
            outputSpec = STANDARD_OUTPUT_SPEC,
            keywords = emptyList(),
            enabled = false,
            packageVersion = "1.0.0",
            author = AUTHOR,
            applicability = "通用群聊摘要场景。",
            isOfficial = true,
        ),
        WeChatScene(
            id = "wechatflow.official.article-extract",
            name = "公众号文章提取",
            summary = "从聊天记录中找出公众号文章，提取正文并整理成 Markdown。",
            instruction = "读取附件中的聊天记录，找出公众号文章链接或分享卡片，用 {{skill:wechat-article-extract}} 提取标题、公众号、发布时间、正文和图片，并保留原文链接。",
            outputSpec = "按文章逐篇输出 Markdown：标题、公众号、发布时间、核心摘要、正文、图片、原文链接。无法访问的文章明确标记。",
            keywords = listOf("公众号", "文章"),
            enabled = false,
            packageVersion = "1.0.0",
            author = AUTHOR,
            applicability = "适合包含公众号文章分享的群聊和收藏群。",
            requiredSkillIDs = listOf("wechat-article-extract"),
            isOfficial = true,
        ),
        WeChatScene(
            id = "wechatflow.official.video-reading",
            name = "视频信息读取",
            summary = "读取聊天里的视频链接或文件，提炼逐字稿、摘要和关键时间点。",
            instruction = "读取附件中的聊天记录，找出视频链接或本地视频文件，用 {{skill:video-information-reading}} 提取可获得的逐字稿、摘要、关键结论和时间点，并保留来源。",
            outputSpec = "输出来源、时长、逐字稿或摘要、关键结论、关键时间点和无法读取的部分。",
            keywords = listOf("视频", "抖音", "B站"),
            enabled = false,
            packageVersion = "1.0.0",
            author = AUTHOR,
            applicability = "适合经常分享视频链接或视频文件的群聊。",
            requiredSkillIDs = listOf("video-information-reading"),
            isOfficial = true,
        ),
    )
}
