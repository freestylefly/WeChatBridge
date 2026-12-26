package com.xiangming.wechatbridge.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 测试用的简体中文文案，对应 Swift 的 zh-Hans `L10n`；`:core` 本身不含这些文案。 */
internal object ZhHistoryStrings : HistoryStrings {
    override fun nameWithMore(firstName: String, count: Int) = "$firstName 等 $count 个"
    override fun today() = "今天"
    override fun yesterday() = "昨天"
    override fun todayAt(time: String) = "今天 $time"
    override fun oneFile() = "1 个文件"
    override fun fileCount(count: Int) = "$count 个文件"
    override fun sentTo(name: String) = "发给 $name"
    override fun monthDay(date: LocalDate, includeYear: Boolean) =
        (if (includeYear) "${date.year}年" else "") + "${date.monthValue}月${date.dayOfMonth}日"
    override fun clockTime(time: LocalTime) = "%02d:%02d".format(time.hour, time.minute)
}

/** 状态菜单没有第二行也不会自己截断，所以 「最近记录」 一行说什么是在这里决定的。 */
class HistoryLabelTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val strings = ZhHistoryStrings

    @Test
    fun aSingleFileIsNamedByItself() {
        val batch = makeBatch(names = listOf("聊天记录.zip"))
        assertEquals("聊天记录.zip", HistoryLabel.name(batch, strings))
    }

    @Test
    fun moreThanOneFileCountsTheRest() {
        val batch = makeBatch(names = listOf("聊天记录.zip", "b.zip", "c.zip"))
        assertEquals("聊天记录.zip 等 3 个", HistoryLabel.name(batch, strings))
    }

    @Test
    fun aLongNameIsCutInTheMiddleSoTheExtensionSurvives() {
        val long = "长".repeat(40) + ".zip"
        val name = HistoryLabel.name(makeBatch(names = listOf(long)), strings, limit = HistoryLabel.MENU_NAME_LIMIT)

        assertEquals(HistoryLabel.MENU_NAME_LIMIT, Text.graphemes(name).size)
        assertTrue(name.endsWith(".zip"), "the extension is what tells two exports apart")
        assertTrue(name.startsWith("长长长"))
        assertTrue(name.contains("…"))
    }

    @Test
    fun aNameInsideTheLimitIsLeftAlone() {
        val batch = makeBatch(names = listOf("a.zip"))
        assertEquals("a.zip", HistoryLabel.name(batch, strings, limit = HistoryLabel.MENU_NAME_LIMIT))
    }

    @Test
    fun theHistoryPanePrefersGroupOverSceneAndFilename() {
        val batch = makeBatch(names = listOf("Zip归档.zip"), chatName = "Q搜索", sceneName = "客户复盘")

        assertEquals("Q搜索", HistoryLabel.paneTitle(batch, strings))
        assertTrue(HistoryLabel.paneSubtitle(batch, strings).startsWith("客户复盘 · 1 个文件 · 16"))
    }

    @Test
    fun theHistoryPaneFallsBackToTheFilenameWithoutContext() {
        val batch = makeBatch(names = listOf("聊天记录.zip"), chatName = " ", sceneName = null)

        assertEquals("聊天记录.zip", HistoryLabel.paneTitle(batch, strings))
        assertTrue(HistoryLabel.paneSubtitle(batch, strings).startsWith("16"))
    }

    @Test
    fun aFileWithAGroupButNoSceneKeepsItsFilenameInTheSubtitle() {
        val batch = makeBatch(names = listOf("活动方案.pdf"), chatName = "市场活动讨论群", sceneName = null)

        assertEquals("市场活动讨论群", HistoryLabel.paneTitle(batch, strings))
        assertTrue(HistoryLabel.paneSubtitle(batch, strings).startsWith("活动方案.pdf · 16"))
    }

    @Test
    fun searchCoversGroupSceneFilenameAndDestination() {
        val batch = makeBatch(
            names = listOf("客户清单.xlsx"),
            entryTitle = "发送到自定义",
            targetDisplayName = "自定义",
            targetName = "Numbers",
            chatName = "产品研发群",
            sceneName = "需求整理",
        )

        assertTrue(HistoryLabel.matches(batch, "研发 需求", strings))
        assertTrue(HistoryLabel.matches(batch, "清单 numbers", strings))
        assertFalse(HistoryLabel.matches(batch, "市场", strings))
    }

    @Test
    fun historySectionsNameTodayYesterdayAndOlderDates() {
        val today = date(9, 20, 22, 16)
        val yesterday = date(9, 19, 18, 0)
        val older = date(9, 18, 10, 0)

        assertEquals("今天", HistoryLabel.sectionTitle(today, today, strings, zone))
        assertEquals("昨天", HistoryLabel.sectionTitle(yesterday, today, strings, zone))
        assertEquals("9月18日", HistoryLabel.sectionTitle(older, today, strings, zone))
    }

    /** 菜单栏自己的时钟就在这一行上方两厘米处，所以只有不是今天时日期才值得占地方。 */
    @Test
    fun todayIsTheClockAloneInTheMenu() {
        val at = date(9, 5, 14, 32)
        assertEquals("14:32", HistoryLabel.timestamp(at, at, namesToday = false, strings = strings, zone = zone))
    }

    @Test
    fun theHistoryPaneSpellsTodayOut() {
        val at = date(9, 5, 14, 32)
        assertEquals("今天 14:32", HistoryLabel.timestamp(at, at, namesToday = true, strings = strings, zone = zone))
        assertEquals("14:32", HistoryLabel.clockTime(at, strings, zone))
    }

    @Test
    fun anyOtherDayCarriesItsDate() {
        val at = date(9, 4, 14, 32)
        val now = date(9, 5, 9, 0)
        // 昨天虽然只过去 19 小时，但已经是另一天；用缩写月，避免读成分数。
        assertEquals("9月4日 14:32", HistoryLabel.timestamp(at, now, namesToday = false, strings = strings, zone = zone))
        assertEquals("9月4日 14:32", HistoryLabel.timestamp(at, now, namesToday = true, strings = strings, zone = zone))
    }

    @Test
    fun aMenuRowNamesTheFilesTheEntryAndTheTime() {
        val at = date(9, 5, 14, 32)
        val batch = makeBatch(names = listOf("聊天记录.zip", "b.zip", "c.zip"), createdAt = at)

        assertEquals("聊天记录.zip 等 3 个 · 发给 Claude · 14:32", HistoryLabel.menuTitle(batch, at, strings, zone))
    }

    @Test
    fun anEmptyBatchDoesNotLeaveADanglingSeparator() {
        val at = date(9, 5, 14, 32)
        val batch = makeBatch(names = emptyList(), createdAt = at, entryTitle = "复制到剪贴板", targetDisplayName = "剪贴板")

        assertEquals("复制到剪贴板 · 14:32", HistoryLabel.menuTitle(batch, at, strings, zone))
    }

    // ---- Kotlin 侧补充 ----

    @Test
    fun sectionTitleAddsTheYearOutsideTheCurrentYear() {
        val now = date(9, 20, 12, 0)
        val lastYear = ZonedDateTime.of(2025, 12, 31, 10, 0, 0, 0, zone).toInstant()
        assertEquals("2025年12月31日", HistoryLabel.sectionTitle(lastYear, now, strings, zone))
    }

    @Test
    fun dayBoundariesFollowTheGivenZoneNotUtc() {
        // 上海 00:30 的 UTC 仍是前一天，但在上海就是今天。
        val now = date(9, 5, 0, 30)
        val earlier = date(9, 5, 0, 5)
        assertEquals("今天", HistoryLabel.sectionTitle(earlier, now, strings, zone))
        assertEquals("00:05", HistoryLabel.timestamp(earlier, now, namesToday = false, strings = strings, zone = zone))
    }

    @Test
    fun customTargetNamesTheDestination() {
        val batch = makeBatch(names = listOf("a.zip"), entryTitle = "发送到自定义", targetName = "Numbers")
        assertEquals("发给 Numbers", HistoryLabel.destination(batch, strings))
        assertEquals("Numbers", HistoryLabel.destinationName(batch))
        val plain = makeBatch(names = listOf("a.zip"))
        assertEquals("发给 Claude", HistoryLabel.destination(plain, strings))
        assertEquals("Claude", HistoryLabel.destinationName(plain))
    }

    @Test
    fun emptyQueryMatchesEverythingAndSearchIgnoresCaseAndDiacritics() {
        val batch = makeBatch(names = listOf("Café Menu.PDF"))
        assertTrue(HistoryLabel.matches(batch, "   ", strings))
        assertTrue(HistoryLabel.matches(batch, "cafe menu", strings))
        assertTrue(HistoryLabel.matches(batch, "CAFÉ", strings))
    }

    @Test
    fun middleTruncationCountsCharactersNotCodeUnits() {
        val emoji = "\uD83D\uDE00"
        val text = emoji.repeat(10)
        val cut = HistoryLabel.middleTruncated(text, 5)
        assertEquals(emoji.repeat(2) + "…" + emoji.repeat(2), cut)
        assertEquals("abc", HistoryLabel.middleTruncated("abc", 1))
    }

    // ---- Fixtures ----

    private fun makeBatch(
        names: List<String>,
        createdAt: Instant = Instant.now(),
        entryTitle: String = "发给 Claude",
        targetDisplayName: String = "Claude",
        targetName: String? = null,
        chatName: String? = null,
        sceneName: String? = null,
    ) = HistoryBatch(
        createdAt = createdAt,
        itemNames = names,
        byteCount = 16L * names.size,
        entryTitle = entryTitle,
        targetDisplayName = targetDisplayName,
        targetName = targetName,
        chatName = chatName,
        sceneName = sceneName,
    )

    private fun date(month: Int, day: Int, hour: Int, minute: Int): Instant =
        ZonedDateTime.of(2026, month, day, hour, minute, 0, 0, zone).toInstant()
}
