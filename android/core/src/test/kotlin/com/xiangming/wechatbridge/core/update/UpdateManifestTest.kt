package com.xiangming.wechatbridge.core.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class UpdateManifestTest {
    @Test
    fun decodesManifestAndOrdersCandidateUrls() {
        val raw = """
            {
              "version": "1.0.0-beta2",
              "versionCode": 2,
              "platform": "android",
              "tag": "v1.0.0-android-beta2",
              "notes": "国内高速更新",
              "fileName": "WeChatBridge-1.0.0-beta2-Android.apk",
              "size": 9876543,
              "sha256": "${"a".repeat(64)}",
              "downloadUrl": "https://cnb.cool/xiangming/WeChatBridge/-/releases/latest/download/WeChatBridge-1.0.0-beta2-Android.apk",
              "fallbackUrls": [
                "https://github.com/freestylefly/WeChatBridge/releases/latest/download/WeChatBridge-1.0.0-beta2-Android.apk"
              ],
              "lanzouUrl": "https://wwbsr.lanzout.com/b0umpq8mj",
              "lanzouPassword": "向明",
              "futureUnknownField": true
            }
        """.trimIndent()

        val manifest = UpdateVersioning.decodeManifest(raw)
        assertEquals("1.0.0-beta2", manifest.version)
        assertEquals(2L, manifest.versionCode)
        assertEquals(2, manifest.candidateDownloadUrls().size)
        assertTrue(manifest.candidateDownloadUrls()[0].startsWith("https://cnb.cool/"))
        assertTrue(manifest.candidateDownloadUrls()[1].startsWith("https://github.com/"))
    }

    @Test
    fun comparesVersionCodeAndSemverPreReleases() {
        assertTrue(UpdateVersioning.isNewer(2, "1.0.0-beta2", 1, "1.0.0-beta1"))
        assertFalse(UpdateVersioning.isNewer(2, "1.0.0-beta2", 2, "1.0.0-beta2"))
        assertFalse(UpdateVersioning.isNewer(1, "1.0.0-beta1", 2, "1.0.0-beta2"))
        // 正式版高于同主版本号的 beta
        assertTrue(UpdateVersioning.isNewer(0, "1.0.0", 0, "1.0.0-beta2"))
        assertTrue(UpdateVersioning.isNewer(0, "1.0.0-beta10", 0, "1.0.0-beta2"))
    }

    @Test
    fun defaultFeedsPutCnbBeforeGithub() {
        val feeds = UpdateVersioning.defaultFeeds("xiangming/WeChatBridge", "freestylefly/WeChatBridge")
        assertEquals(listOf(UpdateChannel.CNB, UpdateChannel.GITHUB), feeds.map { it.channel })
        assertEquals(
            "https://cnb.cool/xiangming/WeChatBridge/-/releases/latest/download/android-latest.json",
            feeds[0].url,
        )
        assertEquals(
            "https://github.com/freestylefly/WeChatBridge/releases/latest/download/android-latest.json",
            feeds[1].url,
        )
    }

    @Test
    fun verifiesSha256Correctly(@TempDir tempDir: File) {
        val apk = File(tempDir, "test.apk").apply { writeText("wechatbridge-apk-payload") }
        val hash = UpdateVersioning.sha256Hex(apk)
        assertEquals(64, hash.length)
        assertTrue(UpdateVersioning.matchesSha256(apk, hash))
        assertTrue(UpdateVersioning.matchesSha256(apk, hash.uppercase()))
        assertFalse(UpdateVersioning.matchesSha256(apk, "0".repeat(64)))
    }
}
