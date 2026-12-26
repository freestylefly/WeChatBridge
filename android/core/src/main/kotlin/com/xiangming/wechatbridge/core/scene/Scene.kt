package com.xiangming.wechatbridge.core.scene

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/**
 * One locally stored scene. The package-only metadata stays on the scene so
 * exporting it is lossless, while [enabled] remains a local decision.
 */
@Serializable(with = WeChatSceneSerializer::class)
data class WeChatScene(
    /** Swift's `UUID().uuidString` is upper case. */
    val id: String = UUID.randomUUID().toString().uppercase(),
    val name: String,
    val summary: String = "",
    val instruction: String,
    val outputSpec: String,
    val keywords: List<String> = emptyList(),
    val enabled: Boolean = false,
    val packageVersion: String = "1.0.0",
    val author: String = "",
    val applicability: String = "",
    val requiredSkillIDs: List<String> = emptyList(),
    val compatibleAgents: List<AgentId> = AgentId.allCases,
    val isOfficial: Boolean = false,
) {
    /**
     * Every skill the scene depends on: inline `{{skill:id}}` references in
     * the prompt first, then declared ids not referenced inline.
     */
    val effectiveSkillIDs: List<String>
        get() = (SkillReference.parse(instruction) + SkillReference.parse(outputSpec) + requiredSkillIDs).distinct()

    fun toJson(): JsonObject = JsonObject(
        linkedMapOf(
            "id" to JsonPrimitive(id),
            "name" to JsonPrimitive(name),
            "summary" to JsonPrimitive(summary),
            "instruction" to JsonPrimitive(instruction),
            "outputSpec" to JsonPrimitive(outputSpec),
            "keywords" to strings(keywords),
            "enabled" to JsonPrimitive(enabled),
            "packageVersion" to JsonPrimitive(packageVersion),
            "author" to JsonPrimitive(author),
            "applicability" to JsonPrimitive(applicability),
            "requiredSkillIDs" to strings(requiredSkillIDs),
            "compatibleAgents" to strings(compatibleAgents.map { it.rawValue }),
            "isOfficial" to JsonPrimitive(isOfficial),
        ),
    )

    companion object {
        const val OFFICIAL_ID_PREFIX = "wechatflow."

        fun fromJson(element: JsonElement): WeChatScene {
            val json = element.asObject("WeChatScene")
            val id = json.string("id")
            return WeChatScene(
                id = id,
                name = json.string("name"),
                summary = json.stringOrNull("summary") ?: "",
                instruction = json.string("instruction"),
                outputSpec = json.string("outputSpec"),
                keywords = json.stringsOrNull("keywords") ?: emptyList(),
                enabled = json.boolOrNull("enabled") ?: false,
                packageVersion = json.stringOrNull("packageVersion") ?: "1.0.0",
                author = json.stringOrNull("author") ?: "",
                applicability = json.stringOrNull("applicability") ?: "",
                requiredSkillIDs = json.stringsOrNull("requiredSkillIDs") ?: emptyList(),
                compatibleAgents = json.agentsOrNull("compatibleAgents") ?: AgentId.allCases,
                isOfficial = json.boolOrNull("isOfficial") ?: id.startsWith(OFFICIAL_ID_PREFIX),
            )
        }
    }
}

/**
 * The public, article-distributable form. It deliberately excludes local
 * switches and group bindings so importing a newer package cannot overwrite
 * the user's choices.
 */
@Serializable(with = ScenePackageSerializer::class)
data class ScenePackage(
    val schemaVersion: Int,
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val applicability: String,
    val keywords: List<String>,
    val instruction: String,
    val outputSpec: String,
    val requiredSkillIDs: List<String>,
    val compatibleAgents: List<AgentId>,
    val isOfficial: Boolean,
) {
    constructor(scene: WeChatScene, schemaVersion: Int = CURRENT_SCHEMA_VERSION) : this(
        schemaVersion = schemaVersion,
        id = scene.id,
        name = scene.name,
        version = scene.packageVersion,
        author = scene.author,
        applicability = scene.applicability,
        keywords = scene.keywords,
        instruction = scene.instruction,
        outputSpec = scene.outputSpec,
        requiredSkillIDs = scene.effectiveSkillIDs,
        compatibleAgents = scene.compatibleAgents,
        isOfficial = scene.isOfficial,
    )

    /** The scene this package installs; always switched off. */
    val scene: WeChatScene
        get() = WeChatScene(
            id = id,
            name = name,
            summary = applicability,
            instruction = instruction,
            outputSpec = outputSpec,
            keywords = keywords,
            enabled = false,
            packageVersion = version,
            author = author,
            applicability = applicability,
            requiredSkillIDs = requiredSkillIDs,
            compatibleAgents = compatibleAgents,
            isOfficial = isOfficial,
        )

    fun toJson(): JsonObject = JsonObject(
        linkedMapOf(
            "schemaVersion" to JsonPrimitive(schemaVersion),
            "id" to JsonPrimitive(id),
            "name" to JsonPrimitive(name),
            "version" to JsonPrimitive(version),
            "author" to JsonPrimitive(author),
            "applicability" to JsonPrimitive(applicability),
            "keywords" to strings(keywords),
            "instruction" to JsonPrimitive(instruction),
            "outputSpec" to JsonPrimitive(outputSpec),
            "requiredSkillIDs" to strings(requiredSkillIDs),
            "compatibleAgents" to strings(compatibleAgents.map { it.rawValue }),
            "isOfficial" to JsonPrimitive(isOfficial),
        ),
    )

    companion object {
        /** 3 adds inline `{{skill:id}}` references inside the prompt text. */
        const val CURRENT_SCHEMA_VERSION = 3

        fun fromJson(element: JsonElement): ScenePackage {
            val json = element.asObject("ScenePackage")
            return ScenePackage(
                schemaVersion = json.intOrNull("schemaVersion") ?: 1,
                id = json.string("id"),
                name = json.string("name"),
                version = json.string("version"),
                author = json.stringOrNull("author") ?: "",
                applicability = json.stringOrNull("applicability") ?: "",
                keywords = json.stringsOrNull("keywords") ?: emptyList(),
                instruction = json.string("instruction"),
                outputSpec = json.stringOrNull("outputSpec") ?: "",
                requiredSkillIDs = json.stringsOrNull("requiredSkillIDs") ?: emptyList(),
                compatibleAgents = json.agentsOrNull("compatibleAgents") ?: AgentId.allCases,
                isOfficial = json.boolOrNull("isOfficial") ?: false,
            )
        }
    }
}

/**
 * Dotted numeric versions are enough for editorial packages and give a
 * deterministic update rule without taking a SemVer dependency.
 */
class SceneVersion private constructor(val components: List<Long>) : Comparable<SceneVersion> {
    override fun compareTo(other: SceneVersion): Int {
        for (index in 0 until maxOf(components.size, other.components.size)) {
            val left = components.getOrElse(index) { 0 }
            val right = other.components.getOrElse(index) { 0 }
            if (left != right) return left.compareTo(right)
        }
        return 0
    }

    override fun equals(other: Any?): Boolean = other is SceneVersion && other.components == components
    override fun hashCode(): Int = components.hashCode()
    override fun toString(): String = components.joinToString(".")

    companion object {
        /** Null unless every dot-separated part is a non-empty run of ASCII digits that fits 64 bits. */
        fun parse(raw: String): SceneVersion? {
            val values = mutableListOf<Long>()
            for (part in raw.split(".")) {
                if (part.isEmpty() || !part.all { it in '0'..'9' }) return null
                values += part.toLongOrNull() ?: return null
            }
            while (values.size > 1 && values.last() == 0L) values.removeAt(values.size - 1)
            return SceneVersion(values)
        }
    }
}

// ---- kotlinx.serialization adapters (JSON only) ----

internal abstract class JsonObjectSerializer<T>(name: String) : KSerializer<T> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("com.xiangming.wechatbridge.core.scene.$name")

    protected abstract fun fromJson(element: JsonElement): T
    protected abstract fun toJson(value: T): JsonElement

    override fun deserialize(decoder: Decoder): T {
        val json = decoder as? JsonDecoder ?: throw SerializationException("${descriptor.serialName} is JSON only")
        return fromJson(json.decodeJsonElement())
    }

    override fun serialize(encoder: Encoder, value: T) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("${descriptor.serialName} is JSON only")
        json.encodeJsonElement(toJson(value))
    }
}

internal object WeChatSceneSerializer : JsonObjectSerializer<WeChatScene>("WeChatScene") {
    override fun fromJson(element: JsonElement) = WeChatScene.fromJson(element)
    override fun toJson(value: WeChatScene) = value.toJson()
}

internal object ScenePackageSerializer : JsonObjectSerializer<ScenePackage>("ScenePackage") {
    override fun fromJson(element: JsonElement) = ScenePackage.fromJson(element)
    override fun toJson(value: ScenePackage) = value.toJson()
}
