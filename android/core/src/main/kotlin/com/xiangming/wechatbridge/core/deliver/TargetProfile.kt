package com.xiangming.wechatbridge.core.deliver

import com.xiangming.wechatbridge.core.scene.AgentId

/** The two share actions a target can declare. (Not `core.inbox.ShareAction`, which is about what we receive.) */
enum class SendAction { SEND, SEND_MULTIPLE }

/** The MIME types probed with `query-activities`; [mimeType] is the probe value. */
enum class MimeKind(val mimeType: String) {
    ZIP("application/zip"),
    OCTET_STREAM("application/octet-stream"),
    TEXT("text/plain"),
    MARKDOWN("text/markdown"),
    PDF("application/pdf"),
    IMAGE("image/jpeg"),
    VIDEO("video/mp4"),
}

/** How the scene prompt reaches the target. The clipboard copy is made in every case; this says what the target is expected to read. */
enum class PromptChannel {
    /** `EXTRA_TEXT` is expected to arrive in the input box. */
    EXTRA_TEXT,

    /** The target drops shared text; the user pastes. */
    CLIPBOARD,

    /** Unknown or either: send `EXTRA_TEXT` and rely on the clipboard as backup. */
    BOTH,
}

/** One cell of the capability table: does the target take it, and how do we know. */
data class Reception(val accepts: Boolean, val evidence: Evidence)

/** action × MIME → [Reception]. A missing cell means nothing is known. */
typealias CapabilityMatrix = Map<SendAction, Map<MimeKind, Reception>>

enum class TargetKind {
    /** A built-in app reached with an explicit Intent. */
    APP,

    /** An app the user added by package name. */
    CUSTOM_APP,

    /** The system chooser. */
    CHOOSER,

    /** The Obsidian vault, written through SAF. */
    VAULT,

    /** A folder the user picked, written through SAF. */
    FOLDER,
}

/** Which "pick the app on the next screen" line to show; :app owns the wording. */
enum class PickHint {
    /** Explicit Intent or SAF write: nothing to pick. */
    NONE,

    /** System chooser with no particular app in mind. */
    ANY_APP,

    /** System chooser, and the user should pick this target by name. */
    NAMED_APP,
}

/** What to show before sending. [pastePrompt] is the Swift `pasteHint` line. */
data class SendHint(val pick: PickHint, val pastePrompt: Boolean)

/**
 * One activity that answered `queryIntentActivities` for an action and MIME
 * type. Input for [TargetProfile.custom]; :app runs the query, :core only
 * reads the result.
 */
data class DeclaredReceiver(val action: SendAction, val mime: MimeKind, val activity: String? = null)

/**
 * A user-added app as :app found it. [receivers] must be the complete result
 * of probing every [SendAction] × [MimeKind]: a pair that is absent is taken
 * as "not declared".
 */
data class CustomTargetSpec(
    val packageName: String,
    val label: String,
    val receivers: List<DeclaredReceiver>,
)

/**
 * What one destination can receive. Unlike iOS, Android can hand content to a
 * named app, so the profile also carries where to send (package, activity)
 * and what the target says it takes.
 */
data class TargetProfile(
    /** "chatgpt", "claude", …; a custom target is `custom:<package>`. */
    val id: String,
    /** String-resource key for the name; :app maps it. Null for custom targets, which use [label]. */
    val displayNameKey: String?,
    /** Literal name, for custom targets only (read from the package manager). */
    val label: String? = null,
    val kind: TargetKind,
    /** Packages of the same app (domestic / international builds), preferred first. */
    val packageNames: List<String> = emptyList(),
    /** Fully qualified receiving activity; null means resolve with `setPackage` only. */
    val sendActivity: String? = null,
    val accepts: CapabilityMatrix = emptyMap(),
    /** null = no known limit; 1 = one stream per Intent. */
    val maxAttachments: Int? = null,
    /**
     * True when the target drops images (or refuses the share) if plain text
     * and images are mixed in one `ACTION_SEND_MULTIPLE` wildcard-MIME Intent.
     * [DeliveryPlanner] then sends the transcript file first and images in
     * pure image-MIME group(s) after it.
     */
    val separatesTextAndImages: Boolean = false,
    val promptChannel: PromptChannel = PromptChannel.BOTH,
    /** Priority order: the first is the default, the rest the fallback chain. Never empty. */
    val formats: List<DeliveryFormat>,
    /** What the choice of default format rests on. */
    val formatEvidence: Evidence,
    /** The Agent Skill target this app corresponds to in scenes, if any. */
    val agentId: AgentId? = null,
) {
    init {
        require(formats.isNotEmpty()) { "a target needs at least one format" }
        require(formats.distinct().size == formats.size) { "formats must not repeat" }
        require(maxAttachments == null || maxAttachments >= 1) { "maxAttachments must be positive" }
    }

    /** The default format. */
    val format: DeliveryFormat get() = formats.first()

    /** What the planner falls back to, in order, when the default cannot be sent. */
    val fallbackFormats: List<DeliveryFormat> get() = formats.drop(1)

    val packageName: String? get() = packageNames.firstOrNull()

    /** Only Intent targets can switch format; the two writers are fixed. */
    val canChangeFormat: Boolean get() = format.usesIntent

    /** Obsidian and the folder are written through SAF, not sent. */
    val isWriter: Boolean get() = kind == TargetKind.VAULT || kind == TargetKind.FOLDER

    /** The default format still waits for an Android device test (A3.7). */
    val needsDeviceTest: Boolean get() = formatEvidence.needsDeviceTest

    /** The cell for [action] × [mime]; null when nothing is known. */
    fun reception(action: SendAction, mime: MimeKind): Reception? = accepts[action]?.get(mime)

    /** True only when the cell is known and positive. */
    fun accepts(action: SendAction, mime: MimeKind): Boolean = reception(action, mime)?.accepts == true

    /** True only when the cell is known and negative. */
    fun refuses(action: SendAction, mime: MimeKind): Boolean = reception(action, mime)?.accepts == false

    /** Known to take an image, one at a time or several. */
    val acceptsImages: Boolean
        get() = accepts(SendAction.SEND, MimeKind.IMAGE) || accepts(SendAction.SEND_MULTIPLE, MimeKind.IMAGE)

    /**
     * Asset name of the app's own icon (from `shared/AppLogos`, copied to
     * `res/drawable-nodpi/logo_<id>.png`); null for targets that have none and
     * fall back to a generic icon.
     */
    val logo: String? get() = if (id in LOGO_IDS) "logo_$id" else null

    /** The Swift `dropsSharedText`: the prompt reaches the target only through the clipboard. */
    val dropsSharedText: Boolean get() = promptChannel == PromptChannel.CLIPBOARD

    /**
     * The Swift `hint`. With an explicit Intent there is nothing to pick, so
     * [viaChooser] says whether this send goes through the system chooser
     * (always for "other"; for an app only after the explicit Intent failed).
     */
    fun hint(viaChooser: Boolean = kind == TargetKind.CHOOSER): PickHint = when {
        !format.usesIntent -> PickHint.NONE
        kind == TargetKind.CHOOSER -> PickHint.ANY_APP
        viaChooser -> PickHint.NAMED_APP
        else -> PickHint.NONE
    }

    /**
     * The Swift `sendHint(hasPrompt:)`: the paste line only when there is a
     * prompt the target will not receive. Unlike iOS it does not depend on the
     * pick line, which is usually absent here.
     */
    fun sendHint(hasPrompt: Boolean, viaChooser: Boolean = kind == TargetKind.CHOOSER): SendHint =
        SendHint(hint(viaChooser), pastePrompt = hasPrompt && dropsSharedText && format.usesIntent)

    /**
     * This profile with [format] as its default; the old chain follows as the
     * fallback. Returns the profile unchanged when the target cannot switch
     * or [format] is not an Intent format.
     */
    fun withFormat(format: DeliveryFormat): TargetProfile =
        if (!canChangeFormat || !format.usesIntent || format == this.format) this
        else copy(formats = listOf(format) + formats.filter { it != format })

    companion object {
        private val LOGO_IDS = setOf("chatgpt", "doubao", "qwen", "workbuddy", "claude", "obsidian")

        const val CUSTOM_PREFIX = "custom:"

        /** The built-in table, in default grid order. See `BuiltInTargets`. */
        val builtIn: List<TargetProfile> get() = BuiltInTargets.all

        fun customId(packageName: String): String = CUSTOM_PREFIX + packageName

        /**
         * A profile for an app the user added, from what its intent filters
         * declare. The format follows the same rules as the built-in table:
         * declares ZIP → ZIP with the text routes as fallback; no ZIP but
         * several images → TXT + images; otherwise TXT only. An app that
         * declared nothing we probed is treated like the chooser.
         */
        fun custom(spec: CustomTargetSpec): TargetProfile {
            val declared = spec.receivers.map { it.action to it.mime }.toSet()
            val matrix: CapabilityMatrix = SendAction.entries.associateWith { action ->
                MimeKind.entries.associateWith { mime -> Reception((action to mime) in declared, Evidence.DECLARED) }
            }
            fun has(action: SendAction, mime: MimeKind) = (action to mime) in declared
            val formats = when {
                declared.isEmpty() || has(SendAction.SEND, MimeKind.ZIP) -> listOf(
                    DeliveryFormat.ARCHIVE,
                    DeliveryFormat.TRANSCRIPT_AND_IMAGES,
                    DeliveryFormat.TRANSCRIPT_ONLY,
                )
                has(SendAction.SEND_MULTIPLE, MimeKind.IMAGE) && has(SendAction.SEND, MimeKind.TEXT) ->
                    listOf(DeliveryFormat.TRANSCRIPT_AND_IMAGES, DeliveryFormat.TRANSCRIPT_ONLY, DeliveryFormat.INLINE_TEXT)
                else -> listOf(DeliveryFormat.TRANSCRIPT_ONLY, DeliveryFormat.INLINE_TEXT)
            }
            val probe = when (formats.first()) {
                DeliveryFormat.ARCHIVE -> MimeKind.ZIP
                else -> MimeKind.TEXT
            }
            val activity = spec.receivers.firstOrNull { it.action == SendAction.SEND && it.mime == probe }?.activity
                ?: spec.receivers.firstOrNull { it.action == SendAction.SEND }?.activity
            return TargetProfile(
                id = customId(spec.packageName),
                displayNameKey = null,
                label = spec.label,
                kind = TargetKind.CUSTOM_APP,
                packageNames = listOf(spec.packageName),
                sendActivity = activity,
                accepts = if (declared.isEmpty()) emptyMap() else matrix,
                maxAttachments = if (declared.isNotEmpty() && declared.none { it.first == SendAction.SEND_MULTIPLE }) 1 else null,
                separatesTextAndImages = has(SendAction.SEND_MULTIPLE, MimeKind.IMAGE) && !has(SendAction.SEND_MULTIPLE, MimeKind.TEXT),
                promptChannel = PromptChannel.BOTH,
                formats = formats,
                formatEvidence = if (declared.isEmpty()) Evidence.UNTESTED else Evidence.DECLARED,
            )
        }

        /**
         * The user's view of the list: stored order first (unknown ids keep
         * their built-in place after it), hidden ones removed, format
         * overrides applied, and the last-used target lifted to the front.
         * [overrides] maps target id to [DeliveryFormat.rawValue]; values that
         * are unknown or not Intent formats are ignored, and the two writers
         * keep their format.
         */
        fun arranged(
            profiles: List<TargetProfile>,
            order: List<String>,
            hidden: Set<String>,
            overrides: Map<String, String> = emptyMap(),
            lastUsed: String? = null,
        ): List<TargetProfile> {
            val ordered = order.mapNotNull { id -> profiles.firstOrNull { it.id == id } }.toMutableList()
            ordered += profiles.filter { it.id !in order }
            val visible = ordered.filter { it.id !in hidden }.map { profile ->
                val format = overrides[profile.id]?.let(DeliveryFormat::fromRawValue)
                if (format != null) profile.withFormat(format) else profile
            }.toMutableList()
            if (lastUsed != null) {
                val index = visible.indexOfFirst { it.id == lastUsed }
                if (index >= 0) visible.add(0, visible.removeAt(index))
            }
            return visible
        }
    }
}
