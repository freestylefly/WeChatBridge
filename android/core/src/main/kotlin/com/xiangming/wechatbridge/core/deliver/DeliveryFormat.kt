package com.xiangming.wechatbridge.core.deliver

/**
 * The shape of what is handed to a target. Port of the Swift `DeliveryFormat`
 * with the two extra Android routes. [rawValue] is the string stored in
 * preferences for a per-target override; the four shared with iOS keep the
 * Swift raw values. Labels are a UI concern and live in :app.
 */
enum class DeliveryFormat(val rawValue: String) {
    /** The original WeChat ZIP, untouched. */
    ARCHIVE("archive"),

    /** `聊天记录.txt` plus the images unpacked from the archive. */
    TRANSCRIPT_AND_IMAGES("transcriptAndImages"),

    /** `聊天记录.txt` alone, as a file. */
    TRANSCRIPT_ONLY("transcriptOnly"),

    /**
     * The transcript as `EXTRA_TEXT` instead of a file; images ride along as
     * streams only where the target is known to take them.
     */
    INLINE_TEXT("inlineText"),

    /** A Markdown note and the archive, written into the Obsidian vault. */
    KNOWLEDGE_NOTE("knowledgeNote"),

    /** The same note shape, written into a folder the user picked. */
    FOLDER("folder"),
    ;

    /**
     * Whether this format leaves through a share Intent (the Swift
     * `usesShareSheet`). The two writers go through SAF instead.
     */
    val usesIntent: Boolean get() = this != KNOWLEDGE_NOTE && this != FOLDER

    /** Whether the format needs the transcript text rather than the ZIP. */
    val needsTranscript: Boolean
        get() = this == TRANSCRIPT_AND_IMAGES || this == TRANSCRIPT_ONLY || this == INLINE_TEXT

    companion object {
        /** Swift's `DeliveryFormat(rawValue:)`: exact, case-sensitive. */
        fun fromRawValue(raw: String): DeliveryFormat? = entries.firstOrNull { it.rawValue == raw }
    }
}

/**
 * What a batch (one share, or several merged) holds, as far as choosing a
 * format is concerned. Counts are of files unpacked from the archive or
 * received loose.
 */
data class BatchContent(
    /** The original ZIP is still on disk and can be sent as it is. */
    val hasArchive: Boolean,
    val imageCount: Int = 0,
    val videoCount: Int = 0,
    /** Attachments that are neither image nor video. */
    val fileCount: Int = 0,
    /** A transcript text could be read. False for an archive we cannot parse. */
    val hasTranscript: Boolean = true,
) {
    init {
        require(imageCount >= 0 && videoCount >= 0 && fileCount >= 0) { "counts must not be negative" }
    }
}

/** What the chosen format leaves behind; the preview lists it. */
data class Omitted(val images: Int = 0, val videos: Int = 0, val files: Int = 0) {
    val total: Int get() = images + videos + files
    val isEmpty: Boolean get() = total == 0
}

/** Why [FormatSelection.select] landed on its format. */
enum class FormatReason {
    /** The user's override for this target. */
    OVERRIDE,

    /** The target's own default. */
    DEFAULT,

    /** A later entry of the fallback chain; an earlier one could not be built from this batch. */
    FALLBACK,
}

data class FormatChoice(
    val format: DeliveryFormat,
    val reason: FormatReason,
    val omitted: Omitted,
    /**
     * Other Intent formats this batch could be sent in, in the target's chain
     * order first. Empty for the SAF writers, which cannot switch.
     */
    val alternatives: List<DeliveryFormat>,
) {
    /** The preview offers "send the original ZIP instead" when something is left out. */
    val canSwitchToArchive: Boolean get() = DeliveryFormat.ARCHIVE in alternatives
}

/**
 * Chooses the format for one batch and one target. Pure: no files are touched
 * and nothing is grouped; that is the planner's job (A3.2).
 */
object FormatSelection {
    /**
     * Candidates are tried in order: [override] (if the target may change
     * format and the override is an Intent format), then the target's chain.
     * The first one this batch can supply wins. Returns null when none can,
     * e.g. an unreadable archive that is no longer on disk, so the caller
     * fails closed instead of sending an empty package.
     */
    fun select(profile: TargetProfile, content: BatchContent, override: DeliveryFormat? = null): FormatChoice? {
        val effectiveOverride = override?.takeIf { profile.canChangeFormat && it.usesIntent }
        val candidates = (listOfNotNull(effectiveOverride) + profile.formats).distinct()
        val index = candidates.indexOfFirst { feasible(it, content) }
        if (index < 0) return null
        val format = candidates[index]
        val reason = when {
            format == effectiveOverride -> FormatReason.OVERRIDE
            format == profile.format -> FormatReason.DEFAULT
            else -> FormatReason.FALLBACK
        }
        val alternatives = if (profile.canChangeFormat) {
            (profile.formats + DeliveryFormat.entries)
                .distinct()
                .filter { it.usesIntent && it != format && feasible(it, content) }
        } else {
            emptyList()
        }
        return FormatChoice(format, reason, omitted(format, profile, content), alternatives)
    }

    /** Whether the batch holds what [format] is made of. */
    fun feasible(format: DeliveryFormat, content: BatchContent): Boolean = when (format) {
        DeliveryFormat.ARCHIVE -> content.hasArchive
        DeliveryFormat.TRANSCRIPT_AND_IMAGES,
        DeliveryFormat.TRANSCRIPT_ONLY,
        DeliveryFormat.INLINE_TEXT -> content.hasTranscript
        // The note embeds the transcript; the archive is copied next to it.
        DeliveryFormat.KNOWLEDGE_NOTE,
        DeliveryFormat.FOLDER -> content.hasTranscript || content.hasArchive
    }

    /**
     * What [format] does not carry. The ZIP and the two writers carry
     * everything that is in the archive. Without the archive the writers have
     * only the note and its images to write. Videos and other files never
     * travel on the text routes (plan §3.6).
     */
    fun omitted(format: DeliveryFormat, profile: TargetProfile, content: BatchContent): Omitted = when (format) {
        DeliveryFormat.ARCHIVE -> Omitted()
        DeliveryFormat.KNOWLEDGE_NOTE,
        DeliveryFormat.FOLDER ->
            if (content.hasArchive) Omitted() else Omitted(videos = content.videoCount, files = content.fileCount)
        DeliveryFormat.TRANSCRIPT_AND_IMAGES ->
            Omitted(videos = content.videoCount, files = content.fileCount)
        DeliveryFormat.TRANSCRIPT_ONLY ->
            Omitted(images = content.imageCount, videos = content.videoCount, files = content.fileCount)
        DeliveryFormat.INLINE_TEXT -> Omitted(
            images = if (profile.acceptsImages) 0 else content.imageCount,
            videos = content.videoCount,
            files = content.fileCount,
        )
    }
}
