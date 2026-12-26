package com.xiangming.wechatbridge.core.util

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.stream.Collectors

/**
 * 宿主实际交给我们什么的脱敏记录（对应 Swift `ImportDiagnostics.swift`）。
 *
 * 不存文件内容，也不存完整文件名——只存扩展名，这样报告可以直接贴进 issue 而不泄露聊天标题。
 * JSON 字段名与 Swift `Codable` 完全一致（日期为 ISO-8601 到秒、`batchID` 为大写 UUID、值为 nil 的字段省略），
 * 便于跨端互通。
 */

/** 文件可见名字的来源（Swift `NameSource`，raw value 即 JSON 值）。 */
@Serializable
enum class NameSource {
    @SerialName("suggested") SUGGESTED,
    @SerialName("fileURL") FILE_URL,
    @SerialName("temporaryFile") TEMPORARY_FILE,
}

/**
 * 一个附件的诊断。[loadStrategy] 是 Swift `LoadStrategy` 的 raw value（`fileRepresentation` / `fileURL`），
 * 其枚举定义属于批次清单（A1.4 一侧），这里按字符串透传以免重复定义。
 */
@Serializable
data class AttachmentDiagnostic(
    val itemIndex: Int,
    val attachmentIndex: Int,
    val registeredTypeIdentifiers: List<String>,
    val hasSuggestedName: Boolean,
    val suggestedNameExtension: String? = null,
    val nameSource: NameSource? = null,
    val selectedTypeIdentifier: String? = null,
    val loadStrategy: String? = null,
    val byteCount: Long? = null,
    val failure: String? = null,
)

/**
 * 一次导入的诊断。[action] 是 Swift `ShareAction` 的 raw value（如 `codex`、`clipboard`），
 * 按字符串透传，理由同 [AttachmentDiagnostic.loadStrategy]。
 * 属性按字母序声明，与 Swift 的 `.sortedKeys` 输出顺序一致。
 */
@Serializable
data class ImportDiagnostics(
    val action: String,
    val attachments: List<AttachmentDiagnostic>,
    @Serializable(with = UpperCaseUuidSerializer::class) val batchID: UUID,
    @Serializable(with = Iso8601SecondsSerializer::class) val createdAt: Instant,
    /** 产生记录的扩展构建版本；不说明来自哪个构建的现场报告无从处理。 */
    val extensionVersion: String? = null,
    val inputItemCount: Int,
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val succeeded: Boolean,
) {
    /** 编码为 JSON；失败返回 null（尽力而为，与 Swift 的 `try?` 一致）。 */
    fun encoded(): String? = try {
        JSON.encodeToString(serializer(), this)
    } catch (_: Exception) {
        null
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val FILE_NAME = "diagnostics.json"

        @OptIn(ExperimentalSerializationApi::class)
        internal val JSON = Json {
            prettyPrint = true
            encodeDefaults = true
            explicitNulls = false
            ignoreUnknownKeys = true
        }

        /** 解码 [encoded] 的输出（或 Swift 端写出的同格式 JSON）；格式不对时返回 null。 */
        fun decode(json: String): ImportDiagnostics? = try {
            JSON.decodeFromString(serializer(), json)
        } catch (_: Exception) {
            null
        }
    }
}

/** Swift `UUID.uuidString` 是大写；解码时大小写都接受。 */
object UpperCaseUuidSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("UpperCaseUuid", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.toString().uppercase())
    override fun deserialize(decoder: Decoder): UUID = UUID.fromString(decoder.decodeString())
}

/** Swift `.iso8601` 日期策略：`yyyy-MM-dd'T'HH:mm:ss'Z'`，不带小数秒。 */
object Iso8601SecondsSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("Iso8601Seconds", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) =
        encoder.encodeString(value.truncatedTo(ChronoUnit.SECONDS).toString())

    override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}

/**
 * 一小圈脱敏的导入记录（对应 Swift `DiagnosticsLog`）。
 *
 * 成功的批次自带 `diagnostics.json`，但被拒绝的分享不会留下任何批次——而拒绝恰恰是事后需要找回
 * 已注册类型标识的场景。数量封顶，避免一个从不打开的 App 无限堆积记录。
 */
object DiagnosticsLog {
    const val RETAINED_RECORDS = 20

    /** 把 [diagnostics] 记入 [directory]（对应 Swift 的 `inbox.diagnostics`），然后修剪到最近 [RETAINED_RECORDS] 条。尽力而为，从不抛出。 */
    fun record(diagnostics: ImportDiagnostics, directory: Path) {
        val payload = diagnostics.encoded() ?: return
        try {
            Files.createDirectories(directory)
            val name = "${if (diagnostics.succeeded) "ok" else "failed"}-${diagnostics.batchID.toString().uppercase()}.json"
            writeAtomically(payload.toByteArray(Charsets.UTF_8), directory.resolve(name))
        } catch (_: Exception) {
            // 尽力而为：诊断写不进去不能让导入失败。
        }
        prune(directory)
    }

    /** 保留修改时间最新的 [RETAINED_RECORDS] 个文件（跳过以 "." 开头的隐藏文件），删除其余。 */
    internal fun prune(directory: Path) {
        val files = try {
            Files.list(directory).use { stream ->
                stream.filter { !it.fileName.toString().startsWith(".") }.collect(Collectors.toList())
            }
        } catch (_: Exception) {
            return
        }
        if (files.size <= RETAINED_RECORDS) return

        val sorted = files.sortedByDescending { modifiedAt(it) }
        for (stale in sorted.drop(RETAINED_RECORDS)) {
            try {
                Files.deleteIfExists(stale)
            } catch (_: Exception) {
            }
        }
    }

    private fun modifiedAt(path: Path): FileTime =
        try {
            Files.getLastModifiedTime(path)
        } catch (_: Exception) {
            FileTime.fromMillis(Long.MIN_VALUE / 1_000_000)
        }

    /** 先写同目录隐藏临时文件再原子改名，崩溃时不会留下写了一半的记录。 */
    private fun writeAtomically(bytes: ByteArray, target: Path) {
        val temp = target.resolveSibling(".${target.fileName}.tmp")
        try {
            Files.write(temp, bytes)
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: IOException) {
            Files.deleteIfExists(temp)
            throw error
        }
    }
}
