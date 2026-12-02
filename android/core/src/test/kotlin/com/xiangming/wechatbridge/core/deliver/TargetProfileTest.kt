package com.xiangming.wechatbridge.core.deliver

import com.xiangming.wechatbridge.core.deliver.DeliveryFormat.ARCHIVE
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat.INLINE_TEXT
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat.KNOWLEDGE_NOTE
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat.TRANSCRIPT_AND_IMAGES
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat.TRANSCRIPT_ONLY
import com.xiangming.wechatbridge.core.scene.AgentId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The first six tests are ported from ios/Tests/TargetProfileTests.swift,
 * with the ids and formats of the Android table (plan §3.6). The rest cover
 * what only exists on Android.
 */
class TargetProfileTest {
    private fun target(id: String): TargetProfile = TargetProfile.builtIn.first { it.id == id }

    // region ported from Swift

    @Test
    fun builtInTable() {
        val formats = TargetProfile.builtIn.associate { it.id to it.format }
        assertEquals(
            listOf(
                "chatgpt", "claude", "gemini", "yuanbao", "doubao", "qwen", "deepseek",
                "lark", "yuque", "minotes", "obsidian", "folder", "other",
            ),
            TargetProfile.builtIn.map { it.id },
        )
        assertEquals(ARCHIVE, formats["chatgpt"])
        assertEquals(ARCHIVE, formats["claude"])
        assertEquals(TRANSCRIPT_AND_IMAGES, formats["gemini"])
        assertEquals(TRANSCRIPT_ONLY, formats["yuanbao"])
        assertEquals(TRANSCRIPT_AND_IMAGES, formats["doubao"])
        assertEquals(INLINE_TEXT, formats["qwen"])
        assertEquals(TRANSCRIPT_AND_IMAGES, formats["deepseek"])
        assertEquals(ARCHIVE, formats["lark"])
        assertEquals(TRANSCRIPT_AND_IMAGES, formats["yuque"])
        assertEquals(INLINE_TEXT, formats["minotes"])
        assertEquals(KNOWLEDGE_NOTE, formats["obsidian"])
        assertEquals(DeliveryFormat.FOLDER, formats["folder"])
        assertEquals(ARCHIVE, formats["other"])
    }

    @Test
    fun logoForTargetsTheProjectShipsArtFor() {
        assertEquals(
            listOf("logo_chatgpt", "logo_claude", "logo_doubao", "logo_qwen", "logo_obsidian"),
            TargetProfile.builtIn.mapNotNull { it.logo },
        )
    }

    @Test
    fun hint() {
        val doubao = target("doubao")
        // An explicit Intent has nothing to pick; the chooser fallback names the app.
        assertEquals(PickHint.NONE, doubao.hint())
        assertEquals(PickHint.NAMED_APP, doubao.hint(viaChooser = true))
        assertEquals(PickHint.ANY_APP, target("other").hint())
        assertEquals(PickHint.NONE, target("obsidian").hint())
        assertEquals(PickHint.NONE, target("obsidian").hint(viaChooser = true))
    }

    @Test
    fun pasteHintOnlyForTextDroppersWithPrompt() {
        val doubao = target("doubao")
        assertEquals(SendHint(PickHint.NAMED_APP, pastePrompt = true), doubao.sendHint(hasPrompt = true, viaChooser = true))
        assertEquals(SendHint(PickHint.NAMED_APP, pastePrompt = false), doubao.sendHint(hasPrompt = false, viaChooser = true))
        assertTrue(doubao.sendHint(hasPrompt = true).pastePrompt)
        val chatgpt = target("chatgpt")
        assertEquals(SendHint(chatgpt.hint(), pastePrompt = false), chatgpt.sendHint(hasPrompt = true))
        assertTrue(target("qwen").dropsSharedText)
        assertFalse(chatgpt.dropsSharedText)
    }

    @Test
    fun arrangedAppliesOrderHiddenOverridesAndLastUsed() {
        val arranged = TargetProfile.arranged(
            TargetProfile.builtIn,
            order = listOf("qwen", "chatgpt"),
            hidden = setOf("deepseek", "other"),
            overrides = mapOf("chatgpt" to "transcriptAndImages", "obsidian" to "archive", "qwen" to "bogus"),
            lastUsed = "folder",
        )
        assertEquals(
            listOf("folder", "qwen", "chatgpt", "claude", "gemini", "yuanbao", "doubao", "lark", "yuque", "minotes", "obsidian"),
            arranged.map { it.id },
        )
        assertEquals(TRANSCRIPT_AND_IMAGES, arranged.first { it.id == "chatgpt" }.format)
        // Writers keep their format; unknown values are ignored.
        assertEquals(KNOWLEDGE_NOTE, arranged.first { it.id == "obsidian" }.format)
        assertEquals(INLINE_TEXT, arranged.first { it.id == "qwen" }.format)
    }

    @Test
    fun unknownIDsInOrderAreSkipped() {
        val arranged = TargetProfile.arranged(
            TargetProfile.builtIn,
            order = listOf("gone", "other"),
            hidden = emptySet(),
            overrides = emptyMap(),
            lastUsed = "gone",
        )
        assertEquals("other", arranged.first().id)
        assertEquals(TargetProfile.builtIn.size, arranged.size)
    }

    // endregion

    // region formats and overrides

    @Test
    fun rawValuesMatchSwiftAndRoundTrip() {
        assertEquals("archive", ARCHIVE.rawValue)
        assertEquals("transcriptAndImages", TRANSCRIPT_AND_IMAGES.rawValue)
        assertEquals("knowledgeNote", KNOWLEDGE_NOTE.rawValue)
        assertEquals("folder", DeliveryFormat.FOLDER.rawValue)
        for (format in DeliveryFormat.entries) assertEquals(format, DeliveryFormat.fromRawValue(format.rawValue))
        assertNull(DeliveryFormat.fromRawValue("Archive"))
        assertEquals(
            setOf(ARCHIVE, TRANSCRIPT_AND_IMAGES, TRANSCRIPT_ONLY, INLINE_TEXT),
            DeliveryFormat.entries.filter { it.usesIntent }.toSet(),
        )
    }

    @Test
    fun overrideMovesFormatToFrontAndKeepsTheChain() {
        val chatgpt = target("chatgpt").withFormat(TRANSCRIPT_ONLY)
        assertEquals(listOf(TRANSCRIPT_ONLY, ARCHIVE, TRANSCRIPT_AND_IMAGES), chatgpt.formats)
        // A format outside the chain may still be chosen: 元宝 can be sent the original ZIP.
        assertEquals(listOf(ARCHIVE, TRANSCRIPT_ONLY, INLINE_TEXT), target("yuanbao").withFormat(ARCHIVE).formats)
        assertSame(target("folder"), target("folder").withFormat(ARCHIVE))
        assertSame(target("chatgpt"), target("chatgpt").withFormat(KNOWLEDGE_NOTE))
        assertSame(target("chatgpt"), target("chatgpt").withFormat(ARCHIVE))
    }

    @Test
    fun arrangedIgnoresOverrideToAWriterFormat() {
        val arranged = TargetProfile.arranged(
            TargetProfile.builtIn,
            order = emptyList(),
            hidden = emptySet(),
            overrides = mapOf("chatgpt" to "folder", "doubao" to "archive"),
        )
        assertEquals(TargetProfile.builtIn.map { it.id }, arranged.map { it.id })
        assertEquals(ARCHIVE, arranged.first { it.id == "chatgpt" }.format)
        assertEquals(listOf(ARCHIVE, TRANSCRIPT_AND_IMAGES, TRANSCRIPT_ONLY), arranged.first { it.id == "doubao" }.formats)
    }

    @Test
    fun onlyIntentTargetsCanChangeFormat() {
        assertEquals(
            setOf("obsidian", "folder"),
            TargetProfile.builtIn.filterNot { it.canChangeFormat }.map { it.id }.toSet(),
        )
        assertEquals(setOf("obsidian", "folder"), TargetProfile.builtIn.filter { it.isWriter }.map { it.id }.toSet())
    }

    // endregion

    // region the built-in table

    @Test
    fun idsAreUniqueAndEveryIntentChainEndsOnATextRoute() {
        assertEquals(TargetProfile.builtIn.size, TargetProfile.builtIn.map { it.id }.toSet().size)
        for (profile in TargetProfile.builtIn.filter { it.canChangeFormat }) {
            // Rule 2: a ZIP default must be able to fall back to text.
            assertTrue(profile.formats.any { it.needsTranscript }, profile.id)
            assertTrue(profile.formats.all { it.usesIntent }, profile.id)
        }
    }

    @Test
    fun packagesAndActivities() {
        assertEquals("com.openai.chatgpt", target("chatgpt").packageName)
        assertEquals("com.openai.chatgpt.MainActivity", target("chatgpt").sendActivity)
        assertEquals("com.anthropic.claude.deeplink.DeepLinkActivity", target("claude").sendActivity)
        assertEquals("com.google.android.apps.bard.shellapp.BardEntryPointActivity", target("gemini").sendActivity)
        assertEquals("com.tencent.hunyuan.app.chat.biz.openfile.ExternalOpeFileActivity", target("yuanbao").sendActivity)
        assertEquals("com.larus.nova", target("doubao").packageName)
        assertEquals("com.larus.home.impl.OuterShareDeliverActivity", target("doubao").sendActivity)
        assertEquals("com.ss.android.lark.share.impl.systemshare.ShareActivity", target("lark").sendActivity)
        assertEquals("com.yuque.mobile.android.app.share.ContentShareActivity", target("yuque").sendActivity)
        assertEquals("com.miui.notes.ui.activity.IntermediaryActivity", target("minotes").sendActivity)
        assertEquals("com.aliyun.tongyi", target("qwen").packageName)
        assertEquals("com.ucpro.startup.ExternalEntryActivity", target("qwen").sendActivity)
        assertEquals("com.deepseek.chat", target("deepseek").packageName)
        assertEquals("md.obsidian", target("obsidian").packageName)
        for (id in listOf("deepseek", "obsidian", "folder", "other")) assertNull(target(id).sendActivity, id)
        assertNull(target("folder").packageName)
        assertNull(target("other").packageName)
    }

    @Test
    fun declaredMatrixMatchesTheDeviceProbe() {
        fun sent(id: String, action: SendAction) =
            MimeKind.entries.filter { target(id).accepts(action, it) }.toSet()
        val all = MimeKind.entries.toSet()

        assertEquals(all, sent("chatgpt", SendAction.SEND))
        assertEquals(all, sent("chatgpt", SendAction.SEND_MULTIPLE))
        assertEquals(all - MimeKind.OCTET_STREAM, sent("claude", SendAction.SEND))
        assertEquals(all - MimeKind.OCTET_STREAM, sent("claude", SendAction.SEND_MULTIPLE))
        val gemini = setOf(MimeKind.TEXT, MimeKind.PDF, MimeKind.IMAGE, MimeKind.VIDEO)
        assertEquals(gemini, sent("gemini", SendAction.SEND))
        assertEquals(gemini, sent("gemini", SendAction.SEND_MULTIPLE))
        assertEquals(
            setOf(MimeKind.OCTET_STREAM, MimeKind.TEXT, MimeKind.MARKDOWN, MimeKind.PDF, MimeKind.IMAGE),
            sent("yuanbao", SendAction.SEND),
        )
        assertEquals(setOf(MimeKind.ZIP, MimeKind.OCTET_STREAM, MimeKind.PDF), sent("yuanbao", SendAction.SEND_MULTIPLE))
        assertEquals(all - MimeKind.VIDEO, sent("doubao", SendAction.SEND))
        assertEquals(all - MimeKind.VIDEO, sent("doubao", SendAction.SEND_MULTIPLE))
        val qwen = setOf(MimeKind.TEXT, MimeKind.MARKDOWN, MimeKind.PDF, MimeKind.IMAGE)
        assertEquals(qwen, sent("qwen", SendAction.SEND))
        assertEquals(qwen, sent("qwen", SendAction.SEND_MULTIPLE))
        assertEquals(all, sent("lark", SendAction.SEND))
        assertEquals(all, sent("lark", SendAction.SEND_MULTIPLE))
        assertEquals(setOf(MimeKind.TEXT, MimeKind.IMAGE), sent("yuque", SendAction.SEND))
        assertEquals(setOf(MimeKind.IMAGE), sent("yuque", SendAction.SEND_MULTIPLE))
        assertEquals(setOf(MimeKind.TEXT, MimeKind.IMAGE), sent("minotes", SendAction.SEND))
        assertEquals(emptySet<MimeKind>(), sent("minotes", SendAction.SEND_MULTIPLE))

        // A declaration is never more than a declaration.
        for (profile in TargetProfile.builtIn) {
            for (cells in profile.accepts.values) {
                assertTrue(cells.values.all { it.evidence == Evidence.DECLARED }, profile.id)
            }
        }
    }

    @Test
    fun knownNegativeIsNotTheSameAsUnknown() {
        val claude = target("claude")
        assertTrue(claude.refuses(SendAction.SEND, MimeKind.OCTET_STREAM))
        assertFalse(claude.accepts(SendAction.SEND, MimeKind.OCTET_STREAM))
        // Not installed: nothing is known either way.
        for (id in listOf("deepseek", "obsidian", "folder", "other")) {
            val profile = target(id)
            assertNull(profile.reception(SendAction.SEND, MimeKind.ZIP), id)
            assertFalse(profile.accepts(SendAction.SEND, MimeKind.ZIP), id)
            assertFalse(profile.refuses(SendAction.SEND, MimeKind.ZIP), id)
        }
    }

    @Test
    fun defaultFormatsFollowTheRules() {
        for (profile in TargetProfile.builtIn.filter { it.kind == TargetKind.APP && it.formatEvidence == Evidence.DECLARED }) {
            val zip = profile.accepts(SendAction.SEND, MimeKind.ZIP)
            val multiImage = profile.accepts(SendAction.SEND_MULTIPLE, MimeKind.IMAGE)
            when {
                zip -> assertEquals(ARCHIVE, profile.format, profile.id) // rule 2
                multiImage -> assertEquals(TRANSCRIPT_AND_IMAGES, profile.format, profile.id) // rule 3
                else -> assertTrue(profile.format == TRANSCRIPT_ONLY || profile.format == INLINE_TEXT, profile.id)
            }
        }
        // 豆包 declares ZIP but stays on the iOS result until A3.7.
        val doubao = target("doubao")
        assertTrue(doubao.accepts(SendAction.SEND, MimeKind.ZIP))
        assertEquals(TRANSCRIPT_AND_IMAGES, doubao.format)
        assertEquals(Evidence.IOS_ONLY, doubao.formatEvidence)
        assertEquals(Evidence.IOS_ONLY, target("qwen").formatEvidence)
        assertEquals(Evidence.UNTESTED, target("deepseek").formatEvidence)
        assertEquals(Evidence.UNTESTED, target("obsidian").formatEvidence)
    }

    @Test
    fun fallbackChains() {
        assertEquals(listOf(TRANSCRIPT_AND_IMAGES, TRANSCRIPT_ONLY), target("chatgpt").fallbackFormats)
        assertEquals(listOf(TRANSCRIPT_AND_IMAGES, TRANSCRIPT_ONLY), target("claude").fallbackFormats)
        assertEquals(listOf(INLINE_TEXT, TRANSCRIPT_ONLY), target("gemini").fallbackFormats)
        assertEquals(listOf(INLINE_TEXT), target("yuanbao").fallbackFormats)
        assertEquals(listOf(TRANSCRIPT_ONLY), target("doubao").fallbackFormats)
        assertEquals(listOf(INLINE_TEXT), target("yuque").fallbackFormats)
        assertEquals(listOf(TRANSCRIPT_ONLY), target("minotes").fallbackFormats)
        assertEquals(emptyList<DeliveryFormat>(), target("obsidian").fallbackFormats)
    }

    @Test
    fun attachmentLimitsPromptChannelsAndAgents() {
        assertEquals(
            mapOf("yuanbao" to 1, "minotes" to 1),
            TargetProfile.builtIn.filter { it.maxAttachments != null }.associate { it.id to it.maxAttachments },
        )
        assertEquals(
            setOf("doubao", "qwen"),
            TargetProfile.builtIn.filter { it.promptChannel == PromptChannel.CLIPBOARD }.map { it.id }.toSet(),
        )
        assertTrue(TargetProfile.builtIn.none { it.promptChannel == PromptChannel.EXTRA_TEXT })
        assertEquals(
            mapOf(
                "chatgpt" to AgentId.CHATGPT_CODEX,
                "claude" to AgentId.CLAUDE,
                "doubao" to AgentId.DOUBAO,
                "qwen" to AgentId.QWEN_WORK,
            ),
            TargetProfile.builtIn.filter { it.agentId != null }.associate { it.id to it.agentId },
        )
    }

    @Test
    fun onlySystemTargetsAreVerified() {
        assertEquals(
            setOf("folder", "other"),
            TargetProfile.builtIn.filterNot { it.needsDeviceTest }.map { it.id }.toSet(),
        )
        assertFalse(Evidence.VERIFIED.needsDeviceTest)
        assertTrue(Evidence.DECLARED.needsDeviceTest)
        assertTrue(Evidence.UNTESTED.needsDeviceTest)
        assertTrue(Evidence.IOS_ONLY.needsDeviceTest)
    }

    @Test
    fun profileRejectsBadShapes() {
        val base = target("chatgpt")
        assertThrows(IllegalArgumentException::class.java) { base.copy(formats = emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { base.copy(formats = listOf(ARCHIVE, ARCHIVE)) }
        assertThrows(IllegalArgumentException::class.java) { base.copy(maxAttachments = 0) }
        assertThrows(IllegalArgumentException::class.java) { BatchContent(hasArchive = true, imageCount = -1) }
    }

    // endregion

    // region custom targets

    @Test
    fun customTargetThatDeclaresZip() {
        val profile = TargetProfile.custom(
            CustomTargetSpec(
                packageName = "org.localsend.localsend_app",
                label = "LocalSend",
                receivers = listOf(
                    DeclaredReceiver(SendAction.SEND, MimeKind.TEXT, "org.localsend.TextActivity"),
                    DeclaredReceiver(SendAction.SEND, MimeKind.ZIP, "org.localsend.MainActivity"),
                    DeclaredReceiver(SendAction.SEND_MULTIPLE, MimeKind.IMAGE, "org.localsend.MainActivity"),
                ),
            ),
        )
        assertEquals("custom:org.localsend.localsend_app", profile.id)
        assertEquals(TargetKind.CUSTOM_APP, profile.kind)
        assertNull(profile.displayNameKey)
        assertEquals("LocalSend", profile.label)
        assertEquals("org.localsend.MainActivity", profile.sendActivity)
        assertEquals(listOf(ARCHIVE, TRANSCRIPT_AND_IMAGES, TRANSCRIPT_ONLY), profile.formats)
        assertEquals(Evidence.DECLARED, profile.formatEvidence)
        assertNull(profile.maxAttachments)
        assertTrue(profile.accepts(SendAction.SEND, MimeKind.ZIP))
        assertTrue(profile.refuses(SendAction.SEND, MimeKind.PDF))
        assertNull(profile.logo)
        assertNull(profile.agentId)
        assertTrue(profile.canChangeFormat)
    }

    @Test
    fun customTargetWithoutZip() {
        fun spec(vararg receivers: DeclaredReceiver) = CustomTargetSpec("p.k.g", "App", receivers.toList())

        val multiImage = TargetProfile.custom(
            spec(
                DeclaredReceiver(SendAction.SEND, MimeKind.TEXT),
                DeclaredReceiver(SendAction.SEND, MimeKind.IMAGE),
                DeclaredReceiver(SendAction.SEND_MULTIPLE, MimeKind.IMAGE),
            ),
        )
        assertEquals(TRANSCRIPT_AND_IMAGES, multiImage.format)
        assertNull(multiImage.maxAttachments)
        assertNull(multiImage.sendActivity)

        val single = TargetProfile.custom(spec(DeclaredReceiver(SendAction.SEND, MimeKind.TEXT, "p.k.g.Share")))
        assertEquals(listOf(TRANSCRIPT_ONLY, INLINE_TEXT), single.formats)
        assertEquals(1, single.maxAttachments)
        assertEquals("p.k.g.Share", single.sendActivity)

        // ZIP only through SEND_MULTIPLE is not a ZIP route: one archive goes out with SEND.
        val multipleZipOnly = TargetProfile.custom(spec(DeclaredReceiver(SendAction.SEND_MULTIPLE, MimeKind.ZIP)))
        assertEquals(TRANSCRIPT_ONLY, multipleZipOnly.format)
    }

    @Test
    fun customTargetThatDeclaredNothingBehavesLikeTheChooser() {
        val profile = TargetProfile.custom(CustomTargetSpec("p.k.g", "App", emptyList()))
        assertEquals(target("other").formats, profile.formats)
        assertEquals(Evidence.UNTESTED, profile.formatEvidence)
        assertNull(profile.reception(SendAction.SEND, MimeKind.ZIP))
        assertNull(profile.maxAttachments)
    }

    @Test
    fun customTargetsArrangeWithBuiltIns() {
        val custom = TargetProfile.custom(
            CustomTargetSpec("p.k.g", "App", listOf(DeclaredReceiver(SendAction.SEND, MimeKind.ZIP))),
        )
        val arranged = TargetProfile.arranged(
            TargetProfile.builtIn + custom,
            order = listOf("custom:p.k.g"),
            hidden = emptySet(),
            overrides = mapOf("custom:p.k.g" to "transcriptOnly"),
        )
        assertEquals("custom:p.k.g", arranged.first().id)
        assertEquals(TRANSCRIPT_ONLY, arranged.first().format)
    }

    // endregion

    // region choosing a format for a batch

    private val full = BatchContent(hasArchive = true, imageCount = 3, videoCount = 2, fileCount = 1)

    @Test
    fun archiveCarriesEverything() {
        val choice = FormatSelection.select(target("chatgpt"), full)!!
        assertEquals(ARCHIVE, choice.format)
        assertEquals(FormatReason.DEFAULT, choice.reason)
        assertTrue(choice.omitted.isEmpty)
        assertEquals(listOf(TRANSCRIPT_AND_IMAGES, TRANSCRIPT_ONLY, INLINE_TEXT), choice.alternatives)
        assertFalse(choice.canSwitchToArchive)
    }

    @Test
    fun transcriptAndImagesLeavesVideosAndFilesBehind() {
        val choice = FormatSelection.select(target("doubao"), full)!!
        assertEquals(TRANSCRIPT_AND_IMAGES, choice.format)
        assertEquals(Omitted(images = 0, videos = 2, files = 1), choice.omitted)
        assertEquals(3, choice.omitted.total)
        // The user may still send the original ZIP.
        assertTrue(choice.canSwitchToArchive)
    }

    @Test
    fun transcriptOnlyLeavesImagesBehindToo() {
        val choice = FormatSelection.select(target("yuanbao"), full)!!
        assertEquals(TRANSCRIPT_ONLY, choice.format)
        assertEquals(Omitted(images = 3, videos = 2, files = 1), choice.omitted)
        assertEquals(listOf(INLINE_TEXT, ARCHIVE, TRANSCRIPT_AND_IMAGES), choice.alternatives)
    }

    @Test
    fun inlineTextKeepsImagesOnlyWhereTheTargetIsKnownToTakeThem() {
        val minotes = FormatSelection.select(target("minotes"), full)!!
        assertEquals(INLINE_TEXT, minotes.format)
        assertEquals(Omitted(videos = 2, files = 1), minotes.omitted)
        // Nothing is known about the chooser's pick, so images are not promised.
        val other = FormatSelection.select(target("other"), full, override = INLINE_TEXT)!!
        assertEquals(Omitted(images = 3, videos = 2, files = 1), other.omitted)
    }

    @Test
    fun overrideWinsWhenTheBatchCanSupplyIt() {
        val choice = FormatSelection.select(target("doubao"), full, override = ARCHIVE)!!
        assertEquals(ARCHIVE, choice.format)
        assertEquals(FormatReason.OVERRIDE, choice.reason)
        assertTrue(choice.omitted.isEmpty)

        // Overriding to the default is still the user's choice.
        assertEquals(FormatReason.OVERRIDE, FormatSelection.select(target("chatgpt"), full, override = ARCHIVE)!!.reason)
        // An override applied through `arranged` is the profile's default from then on.
        val arranged = target("doubao").withFormat(ARCHIVE)
        assertEquals(FormatReason.DEFAULT, FormatSelection.select(arranged, full)!!.reason)
    }

    @Test
    fun fallsBackWhenThereIsNoArchive() {
        // Loose text and images, no ZIP (plan §2.1 case B).
        val loose = BatchContent(hasArchive = false, imageCount = 2)
        val choice = FormatSelection.select(target("chatgpt"), loose)!!
        assertEquals(TRANSCRIPT_AND_IMAGES, choice.format)
        assertEquals(FormatReason.FALLBACK, choice.reason)
        assertTrue(choice.omitted.isEmpty)
        assertEquals(listOf(TRANSCRIPT_ONLY, INLINE_TEXT), choice.alternatives)

        val overridden = FormatSelection.select(target("doubao"), loose, override = ARCHIVE)!!
        assertEquals(TRANSCRIPT_AND_IMAGES, overridden.format)
        assertEquals(FormatReason.DEFAULT, overridden.reason)
    }

    @Test
    fun unreadableArchiveCanOnlyGoAsItIs() {
        val opaque = BatchContent(hasArchive = true, hasTranscript = false)
        val doubao = FormatSelection.select(target("doubao"), opaque)
        // 豆包's chain has no ZIP; fail closed rather than send nothing.
        assertNull(doubao)
        val forced = FormatSelection.select(target("doubao"), opaque, override = ARCHIVE)!!
        assertEquals(ARCHIVE, forced.format)
        assertEquals(emptyList<DeliveryFormat>(), forced.alternatives)
        assertEquals(ARCHIVE, FormatSelection.select(target("chatgpt"), opaque)!!.format)
        assertNull(FormatSelection.select(target("chatgpt"), BatchContent(hasArchive = false, hasTranscript = false)))
    }

    @Test
    fun writersIgnoreOverridesAndCarryTheArchive() {
        val obsidian = FormatSelection.select(target("obsidian"), full, override = ARCHIVE)!!
        assertEquals(KNOWLEDGE_NOTE, obsidian.format)
        assertEquals(FormatReason.DEFAULT, obsidian.reason)
        assertTrue(obsidian.omitted.isEmpty)
        assertEquals(emptyList<DeliveryFormat>(), obsidian.alternatives)

        val noArchive = BatchContent(hasArchive = false, imageCount = 1, videoCount = 2, fileCount = 3)
        val folder = FormatSelection.select(target("folder"), noArchive)!!
        assertEquals(DeliveryFormat.FOLDER, folder.format)
        assertEquals(Omitted(videos = 2, files = 3), folder.omitted)
        assertNull(FormatSelection.select(target("folder"), BatchContent(hasArchive = false, hasTranscript = false)))
    }

    @Test
    fun writerFormatAsOverrideIsIgnored() {
        val choice = FormatSelection.select(target("chatgpt"), full, override = KNOWLEDGE_NOTE)!!
        assertEquals(ARCHIVE, choice.format)
        assertEquals(FormatReason.DEFAULT, choice.reason)
    }

    // endregion
}
