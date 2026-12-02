package com.xiangming.wechatbridge.core.scene

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.Normalizer
import java.time.Instant
import java.util.Locale

/**
 * What the app remembers about one group: which scenes the user bound to it,
 * what was used last, how far the last summary reached, and who speaks there
 * (the fingerprint used to recognize the group again without its name).
 *
 * Stored in a map keyed by [GroupName.normalize] of the display name.
 */
@Serializable(with = GroupMemorySerializer::class)
class GroupMemory(
    val displayName: String,
    boundSceneIDs: List<String> = emptyList(),
    val lastSceneID: String? = null,
    val lastSummaryAt: Instant? = null,
    senders: Set<String> = emptySet(),
    val updatedAt: Instant = Instant.now(),
) {
    /** Non-empty, without duplicates, in the order given. */
    val boundSceneIDs: List<String> = boundSceneIDs.filter { it.isNotEmpty() }.distinct()

    /** Sender names as they appear in transcripts; iteration order is insertion order. */
    val senders: Set<String> = LinkedHashSet(senders)

    fun copy(
        displayName: String = this.displayName,
        boundSceneIDs: List<String> = this.boundSceneIDs,
        lastSceneID: String? = this.lastSceneID,
        lastSummaryAt: Instant? = this.lastSummaryAt,
        senders: Set<String> = this.senders,
        updatedAt: Instant = this.updatedAt,
    ): GroupMemory = GroupMemory(displayName, boundSceneIDs, lastSceneID, lastSummaryAt, senders, updatedAt)

    /** Null fields are omitted; dates are seconds since 2001-01-01 (Swift's default `Date` coding). */
    fun toJson(): JsonObject {
        val fields = linkedMapOf<String, JsonElement>(
            "displayName" to JsonPrimitive(displayName),
            "boundSceneIDs" to strings(boundSceneIDs),
        )
        lastSceneID?.let { fields["lastSceneID"] = JsonPrimitive(it) }
        lastSummaryAt?.let { fields["lastSummaryAt"] = it.toReferenceDateJson() }
        fields["senders"] = strings(senders)
        fields["updatedAt"] = updatedAt.toReferenceDateJson()
        return JsonObject(fields)
    }

    override fun equals(other: Any?): Boolean = other is GroupMemory &&
        other.displayName == displayName && other.boundSceneIDs == boundSceneIDs &&
        other.lastSceneID == lastSceneID && other.lastSummaryAt == lastSummaryAt &&
        other.senders == senders && other.updatedAt == updatedAt

    override fun hashCode(): Int =
        listOf(displayName, boundSceneIDs, lastSceneID, lastSummaryAt, senders, updatedAt).hashCode()

    override fun toString(): String =
        "GroupMemory(displayName=$displayName, boundSceneIDs=$boundSceneIDs, lastSceneID=$lastSceneID, " +
            "lastSummaryAt=$lastSummaryAt, senders=$senders, updatedAt=$updatedAt)"

    companion object {
        const val MAX_SENDERS = 200

        fun fromJson(element: JsonElement, now: Instant = Instant.now()): GroupMemory {
            val json = element.asObject("GroupMemory")
            val displayName = json.string("displayName")
            // `boundSceneID` is the single-binding field of older versions.
            val bound = json.stringsOrNull("boundSceneIDs")
                ?: json.stringOrNull("boundSceneID")?.let { listOf(it) }
                ?: emptyList()
            return GroupMemory(
                displayName = displayName,
                boundSceneIDs = bound,
                lastSceneID = json.stringOrNull("lastSceneID"),
                lastSummaryAt = json.dateOrNull("lastSummaryAt"),
                senders = json.stringsOrNull("senders")?.let { LinkedHashSet(it) } ?: emptySet(),
                updatedAt = json.dateOrNull("updatedAt") ?: now,
            )
        }

        /**
         * The memory after one delivery: records the scene used, moves the
         * summary boundary forward only, and adds the speakers seen. At most
         * [MAX_SENDERS] names are kept, earliest remembered first.
         */
        fun advancing(
            existing: GroupMemory?,
            displayName: String,
            sceneID: String,
            senders: Set<String>,
            end: Instant?,
            at: Instant = Instant.now(),
        ): GroupMemory {
            val memory = existing ?: GroupMemory(displayName = displayName, updatedAt = at)
            val boundary = memory.lastSummaryAt
            val merged = LinkedHashSet(memory.senders).apply { addAll(senders) }
            return memory.copy(
                lastSceneID = sceneID,
                lastSummaryAt = if (end != null && (boundary == null || end > boundary)) end else boundary,
                senders = if (merged.size > MAX_SENDERS) merged.take(MAX_SENDERS).toCollection(LinkedHashSet()) else merged,
                updatedAt = at,
            )
        }
    }
}

internal object GroupMemorySerializer : JsonObjectSerializer<GroupMemory>("GroupMemory") {
    override fun fromJson(element: JsonElement) = GroupMemory.fromJson(element)
    override fun toJson(value: GroupMemory) = value.toJson()
}

object GroupName {
    private val combiningMarks = Regex("\\p{Mn}+")

    /**
     * The key a group or sender is remembered under: trimmed, then compared
     * without regard to case or diacritics (Swift folds with
     * `.caseInsensitive` and `.diacriticInsensitive`).
     */
    fun normalize(raw: String): String {
        val trimmed = raw.trimFoundationWhitespace()
        val stripped = combiningMarks.replace(Normalizer.normalize(trimmed, Normalizer.Form.NFD), "")
        // Upper then lower approximates full case folding (ß and ss compare equal).
        return Normalizer.normalize(stripped.uppercase(Locale.ROOT).lowercase(Locale.ROOT), Normalizer.Form.NFC)
    }

    fun normalizeSender(raw: String): String = normalize(raw)
}

/**
 * Reads a group name and member count out of title-bar text. Android has no
 * title OCR, so nothing calls this on the main path; it is kept for manual
 * entry ("华东客户群 (128)" pasted by the user) and parity with the Mac app.
 */
object GroupTitleParser {
    data class Title(val name: String, val memberCount: Int?)

    // ICU semantics: `\s` covers Unicode separators and `\d` any decimal digit.
    private val counted = Regex("""[（(][\t\n\u000C\r\p{Z}]*(\p{Nd}{1,5})[\t\n\u000C\r\p{Z}]*[)）][\t\n\u000C\r\p{Z}]*$""")

    fun parse(lines: List<String>): Title? {
        val candidates = lines.map { it.trimFoundationWhitespace() }.filter { it.isNotEmpty() }

        // A group title usually carries a member count. Prefer that over
        // unrelated text from elsewhere in the same title strip.
        for (line in candidates) {
            val match = counted.find(line) ?: continue
            val digits = match.groupValues[1]
            // Swift's `Int(_:)` reads ASCII digits only.
            if (!digits.all { it in '0'..'9' }) continue
            val name = line.substring(0, match.range.first).trimFoundationWhitespace()
            if (name.isNotEmpty()) return Title(name, digits.toInt())
        }
        var best: String? = null
        var bestLength = 0
        for (line in candidates) {
            val length = graphemeCount(line)
            if (best == null || length > bestLength) {
                best = line
                bestLength = length
            }
        }
        return best?.let { Title(it, null) }
    }
}
