package com.xiangming.wechatbridge.core.deliver

import com.xiangming.wechatbridge.core.deliver.DeliveryFormat.ARCHIVE
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat.INLINE_TEXT
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat.TRANSCRIPT_AND_IMAGES
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat.TRANSCRIPT_ONLY
import com.xiangming.wechatbridge.core.deliver.MimeKind.IMAGE
import com.xiangming.wechatbridge.core.deliver.MimeKind.MARKDOWN
import com.xiangming.wechatbridge.core.deliver.MimeKind.OCTET_STREAM
import com.xiangming.wechatbridge.core.deliver.MimeKind.PDF
import com.xiangming.wechatbridge.core.deliver.MimeKind.TEXT
import com.xiangming.wechatbridge.core.deliver.MimeKind.VIDEO
import com.xiangming.wechatbridge.core.deliver.MimeKind.ZIP
import com.xiangming.wechatbridge.core.scene.AgentId

/**
 * The built-in capability table (plan §3.6). Order is the default grid order.
 *
 * The matrices are intent-filter declarations read with
 * `adb shell cmd package query-activities` on a Xiaomi 10 Pro, 2026-11-24.
 * They say the app claims the MIME type; they do not say the model can read a
 * ZIP or that `EXTRA_TEXT` survives. A3.7 replaces them with device results.
 *
 * How the default format is decided. After a device test, change the table,
 * not the rules:
 *
 * 1. A device-test result wins.
 * 2. Declaration only, ZIP declared → ZIP by default, with a text route in
 *    the fallback chain so the preview can switch in one tap.
 * 3. ZIP not declared → TXT + images if several images are taken, otherwise
 *    TXT only.
 * 4. Not installed, not tested → the iOS device result; where iOS has none,
 *    TXT + images.
 * 5. TXT and images together in one `SEND_MULTIPLE` (type `*`/`*`) is unknown
 *    for every target; only `image` was probed. Until A3.7 the planner keeps
 *    "inline text + images" and "TXT first, then images" ready.
 *
 * 豆包 is the one exception to rule 2: Android declares ZIP, but the iOS app
 * was seen refusing it, so the default stays on TXT + images until A3.7 and
 * the user may switch to ZIP.
 */
object BuiltInTargets {
    private val ALL_KINDS = MimeKind.entries.toSet()

    /** A full matrix: every probed kind is either declared or known not to be. */
    private fun declared(send: Set<MimeKind>, multiple: Set<MimeKind>): CapabilityMatrix = mapOf(
        SendAction.SEND to MimeKind.entries.associateWith { Reception(it in send, Evidence.DECLARED) },
        SendAction.SEND_MULTIPLE to MimeKind.entries.associateWith { Reception(it in multiple, Evidence.DECLARED) },
    )

    private val ZIP_CHAIN = listOf(ARCHIVE, TRANSCRIPT_AND_IMAGES, TRANSCRIPT_ONLY)

    val all: List<TargetProfile> = listOf(
        TargetProfile(
            id = "chatgpt",
            displayNameKey = "target_chatgpt",
            kind = TargetKind.APP,
            packageNames = listOf("com.openai.chatgpt"),
            sendActivity = "com.openai.chatgpt.MainActivity",
            accepts = declared(send = ALL_KINDS, multiple = ALL_KINDS),
            formats = ZIP_CHAIN,
            formatEvidence = Evidence.DECLARED,
            agentId = AgentId.CHATGPT_CODEX,
        ),
        // The receiver is a generic deep-link entry. If the device test shows
        // the ZIP content is not read, make TXT + images the default.
        TargetProfile(
            id = "claude",
            displayNameKey = "target_claude",
            kind = TargetKind.APP,
            packageNames = listOf("com.anthropic.claude"),
            sendActivity = "com.anthropic.claude.deeplink.DeepLinkActivity",
            accepts = declared(send = ALL_KINDS - OCTET_STREAM, multiple = ALL_KINDS - OCTET_STREAM),
            formats = ZIP_CHAIN,
            formatEvidence = Evidence.DECLARED,
            agentId = AgentId.CLAUDE,
        ),
        TargetProfile(
            id = "gemini",
            displayNameKey = "target_gemini",
            kind = TargetKind.APP,
            packageNames = listOf("com.google.android.apps.bard"),
            sendActivity = "com.google.android.apps.bard.shellapp.BardEntryPointActivity",
            accepts = declared(send = setOf(TEXT, PDF, IMAGE, VIDEO), multiple = setOf(TEXT, PDF, IMAGE, VIDEO)),
            formats = listOf(TRANSCRIPT_AND_IMAGES, INLINE_TEXT, TRANSCRIPT_ONLY),
            formatEvidence = Evidence.DECLARED,
        ),
        // No ZIP for a single send and no multi-image: one TXT per Intent.
        TargetProfile(
            id = "yuanbao",
            displayNameKey = "target_yuanbao",
            kind = TargetKind.APP,
            packageNames = listOf("com.tencent.hunyuan.app.chat"),
            sendActivity = "com.tencent.hunyuan.app.chat.biz.openfile.ExternalOpeFileActivity",
            accepts = declared(
                send = setOf(OCTET_STREAM, TEXT, MARKDOWN, PDF, IMAGE),
                multiple = setOf(ZIP, OCTET_STREAM, PDF),
            ),
            maxAttachments = 1,
            formats = listOf(TRANSCRIPT_ONLY, INLINE_TEXT),
            formatEvidence = Evidence.DECLARED,
        ),
        // Declares ZIP, but refuses it (iOS R2 2026-10-24; the user confirmed on
        // Android 2026-11-25) and drops shared text. As on iOS, the default is
        // TXT + images and 「改发原始 ZIP」 stays available.
        TargetProfile(
            id = "doubao",
            displayNameKey = "target_doubao",
            kind = TargetKind.APP,
            packageNames = listOf("com.larus.nova"),
            sendActivity = "com.larus.home.impl.OuterShareDeliverActivity",
            accepts = declared(send = ALL_KINDS - VIDEO, multiple = ALL_KINDS - VIDEO),
            promptChannel = PromptChannel.CLIPBOARD,
            formats = listOf(TRANSCRIPT_AND_IMAGES, TRANSCRIPT_ONLY),
            formatEvidence = Evidence.IOS_ONLY,
            agentId = AgentId.DOUBAO,
        ),
        // Probed on Xiaomi 10 Pro (2026-11-25): declares TEXT/MARKDOWN/PDF/IMAGE
        // for SEND & SEND_MULTIPLE (no ZIP). Mixed text/plain + image/* in one
        // SEND_MULTIPLE (*/*) silently drops images, and sending two rounds
        // replaces the previous attachment. INLINE_TEXT sends pure image/* in
        // one round with the chat text in EXTRA_TEXT (plus clipboard backup).
        TargetProfile(
            id = "qwen",
            displayNameKey = "target_qwen",
            kind = TargetKind.APP,
            packageNames = listOf("com.aliyun.tongyi"),
            sendActivity = "com.ucpro.startup.ExternalEntryActivity",
            accepts = declared(
                send = setOf(TEXT, MARKDOWN, PDF, IMAGE),
                multiple = setOf(TEXT, MARKDOWN, PDF, IMAGE),
            ),
            separatesTextAndImages = true,
            promptChannel = PromptChannel.CLIPBOARD,
            formats = listOf(INLINE_TEXT, TRANSCRIPT_AND_IMAGES, TRANSCRIPT_ONLY),
            formatEvidence = Evidence.IOS_ONLY,
            agentId = AgentId.QWEN_WORK,
        ),
        // Not installed and untested on iOS too: the most conservative route.
        TargetProfile(
            id = "deepseek",
            displayNameKey = "target_deepseek",
            kind = TargetKind.APP,
            packageNames = listOf("com.deepseek.chat"),
            formats = listOf(TRANSCRIPT_AND_IMAGES, TRANSCRIPT_ONLY),
            formatEvidence = Evidence.UNTESTED,
        ),
        TargetProfile(
            id = "lark",
            displayNameKey = "target_lark",
            kind = TargetKind.APP,
            packageNames = listOf("com.ss.android.lark"),
            sendActivity = "com.ss.android.lark.share.impl.systemshare.ShareActivity",
            accepts = declared(send = ALL_KINDS, multiple = ALL_KINDS),
            formats = ZIP_CHAIN,
            formatEvidence = Evidence.DECLARED,
        ),
        TargetProfile(
            id = "yuque",
            displayNameKey = "target_yuque",
            kind = TargetKind.APP,
            packageNames = listOf("com.yuque.mobile.android.app"),
            sendActivity = "com.yuque.mobile.android.app.share.ContentShareActivity",
            accepts = declared(send = setOf(TEXT, IMAGE), multiple = setOf(IMAGE)),
            separatesTextAndImages = true,
            formats = listOf(TRANSCRIPT_AND_IMAGES, INLINE_TEXT),
            formatEvidence = Evidence.DECLARED,
        ),
        // Text or one image, single send only.
        TargetProfile(
            id = "minotes",
            displayNameKey = "target_minotes",
            kind = TargetKind.APP,
            packageNames = listOf("com.miui.notes"),
            sendActivity = "com.miui.notes.ui.activity.IntermediaryActivity",
            accepts = declared(send = setOf(TEXT, IMAGE), multiple = emptySet()),
            maxAttachments = 1,
            formats = listOf(INLINE_TEXT, TRANSCRIPT_ONLY),
            formatEvidence = Evidence.DECLARED,
        ),
        // SAF writer; the package is only used to offer "open in Obsidian".
        TargetProfile(
            id = "obsidian",
            displayNameKey = "target_obsidian",
            kind = TargetKind.VAULT,
            packageNames = listOf("md.obsidian"),
            formats = listOf(DeliveryFormat.KNOWLEDGE_NOTE),
            formatEvidence = Evidence.UNTESTED,
        ),
        TargetProfile(
            id = "folder",
            displayNameKey = "target_folder",
            kind = TargetKind.FOLDER,
            formats = listOf(DeliveryFormat.FOLDER),
            formatEvidence = Evidence.VERIFIED,
        ),
        TargetProfile(
            id = "other",
            displayNameKey = "target_other",
            kind = TargetKind.CHOOSER,
            formats = ZIP_CHAIN,
            formatEvidence = Evidence.VERIFIED,
        ),
    )

    fun byId(id: String): TargetProfile? = all.firstOrNull { it.id == id }
}
