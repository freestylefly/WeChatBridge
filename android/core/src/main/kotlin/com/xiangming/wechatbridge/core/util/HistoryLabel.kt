package com.xiangming.wechatbridge.core.util

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/**
 * 记录里一批文件所需的最小信息（对应 Swift `ReadyBatch` 中 [HistoryLabel] 用到的字段）。
 *
 * `:core` 不依赖具体的批次类型：由 `:app` / 收件箱层把自己的批次映射成它。
 * [entryTitle] 与 [targetDisplayName] 对应 Swift 的 `ShareAction.entryTitle` / `.targetDisplayName`，
 * 是已本地化的文案，由调用方提供。
 */
data class HistoryBatch(
    val createdAt: Instant,
    val itemNames: List<String>,
    val byteCount: Long,
    val entryTitle: String,
    val targetDisplayName: String,
    val targetName: String? = null,
    val chatName: String? = null,
    val sceneName: String? = null,
)

/**
 * [HistoryLabel] 用到的全部本地化文案与区域化日期格式，对应 Swift 的 `L10n` 键：
 * `%@ 等 %d 个`、`今天`、`昨天`、`今天 %@`、`1 个文件`、`%d 个文件`、`发给 %@`，以及按区域生成的日期/时间。
 * `:core` 不硬编码任何一种语言；`:app` 用字符串资源实现。
 */
interface HistoryStrings {
    /** 「聊天记录.zip 等 3 个」：[firstName] 是（可能已截断的）首个文件名，[count] 是文件总数（> 1）。 */
    fun nameWithMore(firstName: String, count: Int): String
    fun today(): String
    fun yesterday(): String
    /** 「今天 14:32」。 */
    fun todayAt(time: String): String
    fun oneFile(): String
    fun fileCount(count: Int): String
    /** 「发给 Claude」。 */
    fun sentTo(name: String): String
    /** 缩写月 + 日，如 「9月4日」；[includeYear] 为 true 时带年份。不要用纯数字月（"9/4" 紧挨时钟会像分数）。 */
    fun monthDay(date: LocalDate, includeYear: Boolean): String
    /** 时钟时间，如 「14:32」。 */
    fun clockTime(time: LocalTime): String
    /** 文件大小；默认与 macOS 一致的 [ByteFormat]，需要本地化 「bytes」 时覆盖。 */
    fun byteCount(count: Long): String = ByteFormat.string(count)
}

/**
 * 一批文件在历史列表两处的命名：状态菜单的 「最近记录」 子菜单，和设置里的 「记录」 面板。
 * 纯字符串拼装，对应 Swift `HistoryLabel`。本地化文案经 [HistoryStrings] 注入。
 */
object HistoryLabel {
    /** 菜单一行能容纳的文件名长度（字符数）。 */
    const val MENU_NAME_LIMIT = 28

    private const val SEPARATOR = " · "

    /** 「聊天记录.zip」或「聊天记录.zip 等 3 个」。[limit] 从中间截断文件名，以保留扩展名。 */
    fun name(batch: HistoryBatch, strings: HistoryStrings, limit: Int? = null): String {
        val first = batch.itemNames.firstOrNull() ?: return ""
        val name = if (limit != null) middleTruncated(first, limit) else first
        if (batch.itemNames.size <= 1) return name
        return strings.nameWithMore(name, batch.itemNames.size)
    }

    /** 一行 「记录」 的主标题：群名最强，其次场景，最后是文件名。 */
    fun paneTitle(batch: HistoryBatch, strings: HistoryStrings): String =
        clean(batch.chatName) ?: clean(batch.sceneName) ?: name(batch, strings)

    /** 辅助行：场景或文件，然后是占用的磁盘大小。目的地显示在结果旁边，这里不重复。 */
    fun paneSubtitle(batch: HistoryBatch, strings: HistoryStrings): String {
        val parts = mutableListOf<String>()
        val chatName = clean(batch.chatName)
        val sceneName = clean(batch.sceneName)
        val title = paneTitle(batch, strings)

        if (sceneName != null && title != sceneName) {
            parts.add(sceneName)
            parts.add(fileCount(batch, strings))
        } else if (sceneName != null) {
            parts.add(fileCount(batch, strings))
        } else if (chatName != null) {
            if (batch.itemNames.size > 1) {
                parts.add(fileCount(batch, strings))
            } else {
                batch.itemNames.firstOrNull()?.let { parts.add(it) }
            }
        } else if (batch.itemNames.size > 1) {
            parts.add(fileCount(batch, strings))
        }

        parts.add(strings.byteCount(batch.byteCount))
        return parts.filter { it.isNotEmpty() }.joinToString(SEPARATOR)
    }

    /** 收到最近一次尝试的 App 名（不带动词）。 */
    fun destinationName(batch: HistoryBatch): String =
        clean(batch.targetName) ?: batch.targetDisplayName

    /**
     * 用户在一条记录上能看到的任何事实，是否匹配每个以空白分隔的搜索词（忽略大小写与变音符号）。
     * 同时查标题、副标题和底层元数据，让搜索框说到做到。
     */
    fun matches(batch: HistoryBatch, query: String, strings: HistoryStrings): Boolean {
        val terms = normalizeSearch(query)
            .split { it.isWhitespace() || Character.isSpaceChar(it) }
        if (terms.isEmpty()) return true

        val searchable = listOfNotNull(
            paneTitle(batch, strings),
            paneSubtitle(batch, strings),
            batch.chatName,
            batch.sceneName,
            batch.targetName,
            batch.entryTitle,
            batch.targetDisplayName,
        ) + batch.itemNames
        val haystack = normalizeSearch(searchable.joinToString("\n"))
        return terms.all { haystack.contains(it) }
    }

    /** 某一天记录上方的小标题：今天 / 昨天 / 「9月18日」（非当年再带年份）。 */
    fun sectionTitle(date: Instant, now: Instant, strings: HistoryStrings, zone: ZoneId): String {
        val day = date.atZone(zone).toLocalDate()
        val today = now.atZone(zone).toLocalDate()
        if (day == today) return strings.today()
        if (day == today.minusDays(1)) return strings.yesterday()
        return strings.monthDay(day, includeYear = day.year != today.year)
    }

    /**
     * 今天只显示 「14:32」，其他日子显示 「9月4日 14:32」；[namesToday] 为 true 时今天写成 「今天 14:32」
     * （菜单上方就是系统时钟，设置面板没有）。
     */
    fun timestamp(
        date: Instant,
        now: Instant,
        namesToday: Boolean,
        strings: HistoryStrings,
        zone: ZoneId,
    ): String {
        val local = date.atZone(zone)
        val time = strings.clockTime(local.toLocalTime())
        if (local.toLocalDate() == now.atZone(zone).toLocalDate()) {
            return if (namesToday) strings.todayAt(time) else time
        }
        return "${strings.monthDay(local.toLocalDate(), includeYear = false)} $time"
    }

    /** 只有时钟，用于已经在日期小标题下的行。 */
    fun clockTime(date: Instant, strings: HistoryStrings, zone: ZoneId): String =
        strings.clockTime(date.atZone(zone).toLocalTime())

    /**
     * 这批文件去了哪里。「发送到自定义」 是入口名而不是目的地，所以记录了目标名的批次要点名。
     */
    fun destination(batch: HistoryBatch, strings: HistoryStrings): String {
        val name = batch.targetName
        if (name.isNullOrEmpty()) return batch.entryTitle
        return strings.sentTo(name)
    }

    /** 一行 「最近记录」：「聊天记录.zip 等 3 个 · 发给 Claude · 14:32」。 */
    fun menuTitle(batch: HistoryBatch, now: Instant, strings: HistoryStrings, zone: ZoneId): String =
        listOf(
            name(batch, strings, limit = MENU_NAME_LIMIT),
            destination(batch, strings),
            timestamp(batch.createdAt, now, namesToday = false, strings = strings, zone = zone),
        ).filter { it.isNotEmpty() }.joinToString(SEPARATOR)

    /** 按字符（字素簇）而非字节计数：这是显示宽度问题，一个汉字不管占几个字节都是一个字形。 */
    internal fun middleTruncated(text: String, limit: Int): String {
        if (limit <= 1) return text
        val characters = Text.graphemes(text)
        if (characters.size <= limit) return text
        val keep = limit - 1
        val tail = keep / 2
        return characters.take(keep - tail).joinToString("") + "…" +
            characters.takeLast(tail).joinToString("")
    }

    private fun fileCount(batch: HistoryBatch, strings: HistoryStrings): String =
        if (batch.itemNames.size == 1) strings.oneFile() else strings.fileCount(batch.itemNames.size)

    private fun clean(value: String?): String? {
        if (value == null) return null
        val trimmed = Text.trimmed(value)
        return trimmed.ifEmpty { null }
    }

    private fun normalizeSearch(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            .lowercase(Locale.ROOT)

    private inline fun String.split(isSeparator: (Char) -> Boolean): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in this) {
            if (isSeparator(ch)) {
                if (current.isNotEmpty()) result.add(current.toString()).also { current.clear() }
            } else {
                current.append(ch)
            }
        }
        if (current.isNotEmpty()) result.add(current.toString())
        return result
    }
}
