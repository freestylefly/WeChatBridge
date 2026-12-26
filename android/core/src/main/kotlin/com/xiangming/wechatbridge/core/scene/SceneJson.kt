package com.xiangming.wechatbridge.core.scene

import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.BreakIterator
import java.time.Instant

/**
 * JSON entry points for everything scenes persist or exchange. Field names
 * and defaults follow Swift's `Codable` output so files move between the
 * Mac, iOS and Android apps unchanged.
 *
 * Decoding failures throw [SerializationException] (including malformed
 * JSON); nothing is partially applied.
 */
object SceneJson {
    private val compact = Json
    private val pretty = Json { prettyPrint = true }

    /** A scene file holds either one package or an array of them (as iOS accepts). */
    fun decodePackages(text: String): List<ScenePackage> {
        val element = compact.parseToJsonElement(text)
        return if (element is JsonArray) element.map(ScenePackage::fromJson) else listOf(ScenePackage.fromJson(element))
    }

    /** Pretty-printed with sorted keys, like `ScenePackage.encoder()`. */
    fun encodePackages(packages: List<ScenePackage>): String =
        pretty.encodeToString(JsonElement.serializer(), sorted(JsonArray(packages.map { it.toJson() })))

    fun encodePackage(scenePackage: ScenePackage): String =
        pretty.encodeToString(JsonElement.serializer(), sorted(scenePackage.toJson()))

    fun decodeSettings(text: String, sceneText: SceneText = SceneText.ZhHans): SceneSettings =
        SceneSettings.fromJson(compact.parseToJsonElement(text), sceneText)

    fun encodeSettings(settings: SceneSettings): String =
        compact.encodeToString(JsonElement.serializer(), settings.toJson())

    /** `group-memories.json`: normalized group name to memory. */
    fun decodeMemories(text: String): Map<String, GroupMemory> =
        compact.decodeFromString(MapSerializer(String.serializer(), GroupMemory.serializer()), text)

    fun encodeMemories(memories: Map<String, GroupMemory>): String =
        compact.encodeToString(MapSerializer(String.serializer(), GroupMemory.serializer()), memories.toSortedMap())

    private fun sorted(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.toSortedMap().mapValues { sorted(it.value) })
        is JsonArray -> JsonArray(element.map(::sorted))
        else -> element
    }
}

// ---- Swift `KeyedDecodingContainer` semantics over a JsonObject ----

internal fun JsonElement.asObject(type: String): JsonObject =
    this as? JsonObject ?: throw SerializationException("$type: expected a JSON object")

/** `decodeIfPresent`: a missing key and an explicit null both mean absent. */
private fun JsonObject.present(key: String): JsonElement? = this[key]?.takeUnless { it is JsonNull }

private fun mismatch(key: String, expected: String): Nothing =
    throw SerializationException("\"$key\": expected $expected")

private fun missing(key: String): Nothing = throw SerializationException("\"$key\": missing")

private fun JsonElement.string(key: String): String =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content ?: mismatch(key, "a string")

internal fun JsonObject.string(key: String): String = (present(key) ?: missing(key)).string(key)

internal fun JsonObject.stringOrNull(key: String): String? = present(key)?.string(key)

internal fun JsonObject.boolOrNull(key: String): Boolean? {
    val value = present(key) ?: return null
    val primitive = (value as? JsonPrimitive)?.takeUnless { it.isString } ?: mismatch(key, "a boolean")
    return when (primitive.content) {
        "true" -> true
        "false" -> false
        else -> mismatch(key, "a boolean")
    }
}

private fun JsonObject.doubleOrNull(key: String): Double? {
    val value = present(key) ?: return null
    val primitive = (value as? JsonPrimitive)?.takeUnless { it.isString } ?: mismatch(key, "a number")
    if (primitive.content == "true" || primitive.content == "false") mismatch(key, "a number")
    return primitive.content.toDoubleOrNull()?.takeIf { it.isFinite() } ?: mismatch(key, "a number")
}

internal fun JsonObject.intOrNull(key: String): Int? {
    val value = doubleOrNull(key) ?: return null
    if (value != Math.floor(value) || value < Int.MIN_VALUE || value > Int.MAX_VALUE) mismatch(key, "an integer")
    return value.toInt()
}

internal fun JsonObject.arrayOrNull(key: String): JsonArray? {
    val value = present(key) ?: return null
    return value as? JsonArray ?: mismatch(key, "an array")
}

internal fun JsonObject.stringsOrNull(key: String): List<String>? = arrayOrNull(key)?.map { it.string(key) }

/** Unknown agent names fail the whole decode, as Swift's enum decoding does. */
internal fun JsonObject.agentsOrNull(key: String): List<AgentId>? = stringsOrNull(key)?.map {
    AgentId.fromRawValue(it) ?: throw SerializationException("\"$key\": unknown agent \"$it\"")
}

/** Seconds between 1970-01-01 and Foundation's reference date, 2001-01-01. */
private const val REFERENCE_DATE_EPOCH_SECONDS = 978_307_200L

/**
 * Swift's default `Date` coding (`deferredToDate`): a number of seconds since
 * 2001-01-01T00:00:00Z. Both the Mac and iOS apps store group memories with a
 * plain `JSONEncoder`, so this is the on-disk format.
 */
internal fun JsonObject.dateOrNull(key: String): Instant? {
    val seconds = doubleOrNull(key) ?: return null
    val whole = Math.floor(seconds)
    // A Double carries roughly 100 ns at today's magnitudes; round to
    // microseconds so millisecond instants survive a round trip exactly.
    val micros = Math.round((seconds - whole) * 1_000_000)
    return try {
        Instant.ofEpochSecond(whole.toLong() + REFERENCE_DATE_EPOCH_SECONDS, micros * 1_000)
    } catch (e: java.time.DateTimeException) {
        mismatch(key, "a date in range")
    } catch (e: ArithmeticException) {
        mismatch(key, "a date in range")
    }
}

internal fun Instant.toReferenceDateJson(): JsonPrimitive =
    JsonPrimitive((epochSecond - REFERENCE_DATE_EPOCH_SECONDS).toDouble() + nano / 1e9)

internal fun strings(values: Iterable<String>): JsonArray = JsonArray(values.map(::JsonPrimitive))

// ---- Foundation string semantics ----

/**
 * Foundation's `.whitespacesAndNewlines`: Unicode separators plus the
 * control characters U+0009–U+000D and U+0085 (Kotlin's `trim` misses some
 * of these, such as U+00A0).
 */
internal fun String.trimFoundationWhitespace(): String =
    trim { it in '\u0009'..'\u000D' || it == '\u0085' || Character.isSpaceChar(it) }

/** Swift's `String.count`: user-perceived characters, not UTF-16 units. */
internal fun graphemeCount(text: String): Int {
    if (text.isEmpty()) return 0
    val iterator = BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
    iterator.setText(text)
    var count = 0
    while (iterator.next() != BreakIterator.DONE) count++
    return count
}
