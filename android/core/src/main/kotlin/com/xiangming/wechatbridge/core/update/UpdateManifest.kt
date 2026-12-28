package com.xiangming.wechatbridge.core.update

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * 腾讯 cnb.cool Release（主通道）与 GitHub Releases（兜底通道）共用的 Android 更新清单。
 *
 * 与 macOS / Windows 保持同构 JSON 格式，客户端按主通道 -> GitHub 兜底 -> 蓝奏云兜底的顺序解析，
 * 并在安装前强制校验 APK 的 SHA-256。
 */
@Serializable
data class UpdateManifest(
    val version: String,
    val versionCode: Long = 0L,
    val platform: String = "android",
    val tag: String? = null,
    val publishedAt: String? = null,
    val notes: String? = null,
    val fileName: String,
    val size: Long = 0L,
    val sha256: String,
    val downloadUrl: String,
    val fallbackUrls: List<String> = emptyList(),
    val lanzouUrl: String? = null,
    val lanzouPassword: String? = null,
) {
    /** 去重后的下载地址列表：主通道（cnb.cool）在前，兜底通道（GitHub 等）在后。 */
    fun candidateDownloadUrls(): List<String> = buildList {
        val primary = downloadUrl.trim()
        if (primary.startsWith("https://")) add(primary)
        for (raw in fallbackUrls) {
            val u = raw.trim()
            if (u.startsWith("https://") && u !in this) {
                add(u)
            }
        }
    }
}

enum class UpdateChannel { CNB, GITHUB }

data class UpdateFeed(
    val channel: UpdateChannel,
    val url: String,
)

object UpdateVersioning {
    const val DEFAULT_CNB_REPO = "xiangming-ai/WeChatBridge"
    const val DEFAULT_GITHUB_REPO = "freestylefly/WeChatBridge"
    const val MANIFEST_FILE_NAME = "android-latest.json"
    const val DEFAULT_LANZOU_URL = "https://wwbsr.lanzout.com/b0umpq8mj"
    const val DEFAULT_LANZOU_PASSWORD = "向明"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun defaultFeeds(
        cnbRepo: String = DEFAULT_CNB_REPO,
        githubRepo: String = DEFAULT_GITHUB_REPO,
    ): List<UpdateFeed> {
        val cleanCnb = cnbRepo.trim().ifEmpty { DEFAULT_CNB_REPO }
        val cleanGh = githubRepo.trim().ifEmpty { DEFAULT_GITHUB_REPO }
        return listOf(
            UpdateFeed(
                channel = UpdateChannel.CNB,
                url = "https://cnb.cool/$cleanCnb/-/releases/latest/download/$MANIFEST_FILE_NAME",
            ),
            UpdateFeed(
                channel = UpdateChannel.GITHUB,
                url = "https://github.com/$cleanGh/releases/latest/download/$MANIFEST_FILE_NAME",
            ),
        )
    }

    fun decodeManifest(raw: String): UpdateManifest {
        val manifest = json.decodeFromString(UpdateManifest.serializer(), raw)
        require(manifest.platform.equals("android", ignoreCase = true))
        require(manifest.sha256.trim().matches(Regex("[a-fA-F0-9]{64}")))
        require(manifest.lanzouUrl == null || manifest.lanzouUrl.startsWith("https://"))
        require(manifest.version.isNotBlank()) { "manifest version is blank" }
        require(manifest.fileName.isNotBlank()) { "manifest fileName is blank" }
        require(manifest.candidateDownloadUrls().isNotEmpty()) { "manifest has no valid downloadUrl" }
        return manifest
    }

    /**
     * 判断远端版本是否高于当前安装版本。
     * 优先比较正整数 `versionCode`（与 Android 系统升级约束一致）；若清单未提供 `versionCode`，则按语义版本比较。
     */
    fun isNewer(
        remoteVersionCode: Long,
        remoteVersionName: String,
        currentVersionCode: Long,
        currentVersionName: String?,
    ): Boolean {
        if (remoteVersionCode > 0L && currentVersionCode > 0L) {
            if (remoteVersionCode != currentVersionCode) {
                return remoteVersionCode > currentVersionCode
            }
        }
        val current = currentVersionName?.trim().orEmpty()
        if (current.isEmpty()) return remoteVersionCode > currentVersionCode
        return compareVersionNames(remoteVersionName, current) > 0
    }

    internal fun compareVersionNames(lhs: String, rhs: String): Int {
        val a = parseSemver(lhs)
        val b = parseSemver(rhs)
        val maxNums = maxOf(a.numbers.size, b.numbers.size)
        for (i in 0 until maxNums) {
            val av = a.numbers.getOrElse(i) { 0 }
            val bv = b.numbers.getOrElse(i) { 0 }
            if (av != bv) return av.compareTo(bv)
        }
        // 同主版本号：正式版（无预发布后缀）高于 beta/rc；均有后缀时比较后缀数字或字典序。
        if (a.preRelease == null && b.preRelease == null) return 0
        if (a.preRelease == null) return 1
        if (b.preRelease == null) return -1
        val aNum = a.preReleaseNumber
        val bNum = b.preReleaseNumber
        if (a.preReleasePrefix == b.preReleasePrefix && aNum != null && bNum != null) {
            return aNum.compareTo(bNum)
        }
        return a.preRelease.compareTo(b.preRelease)
    }

    private data class ParsedVersion(
        val numbers: List<Int>,
        val preRelease: String?,
        val preReleasePrefix: String?,
        val preReleaseNumber: Int?,
    )

    private fun parseSemver(raw: String): ParsedVersion {
        val trimmed = raw.trim().removePrefix("v").removePrefix("V")
        val dashIdx = trimmed.indexOf('-')
        val core = if (dashIdx >= 0) trimmed.substring(0, dashIdx) else trimmed
        val pre = if (dashIdx >= 0) trimmed.substring(dashIdx + 1).lowercase().ifBlank { null } else null
        val nums = core.split('.').mapNotNull { it.toIntOrNull() }
        val preMatch = pre?.let { Regex("^([a-z]+)[._-]?(\\d+)$").matchEntire(it) }
        return ParsedVersion(
            numbers = nums,
            preRelease = pre,
            preReleasePrefix = preMatch?.groupValues?.get(1),
            preReleaseNumber = preMatch?.groupValues?.get(2)?.toIntOrNull(),
        )
    }

    fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun matchesSha256(file: File, expectedHex: String): Boolean {
        val expected = expectedHex.trim().lowercase()
        if (expected.length != 64 || !expected.all { it in '0'..'9' || it in 'a'..'f' }) return false
        return sha256Hex(file) == expected
    }
}
