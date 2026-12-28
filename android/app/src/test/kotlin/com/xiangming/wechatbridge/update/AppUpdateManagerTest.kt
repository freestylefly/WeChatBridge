package com.xiangming.wechatbridge.update

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.xiangming.wechatbridge.core.update.UpdateChannel
import com.xiangming.wechatbridge.core.update.UpdateFeed
import com.xiangming.wechatbridge.core.update.UpdateManifest
import com.xiangming.wechatbridge.core.update.UpdateVersioning
import com.xiangming.wechatbridge.ui.settings.AppInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppUpdateManagerTest {
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    private fun manifestJson(version: String = "1.0.0-beta3", versionCode: Long = 3L, sha256: String = "a".repeat(64)) = """
        {
          "version": "$version",
          "versionCode": $versionCode,
          "platform": "android",
          "notes": "国内高速更新测试",
          "fileName": "WeChatBridge-$version-Android.apk",
          "size": 1024,
          "sha256": "$sha256",
          "downloadUrl": "https://cnb.cool/xiangming/WeChatBridge/-/releases/latest/download/app.apk",
          "fallbackUrls": ["https://github.com/freestylefly/WeChatBridge/releases/latest/download/app.apk"],
          "lanzouUrl": "https://wwbsr.lanzout.com/b0umpq8mj",
          "lanzouPassword": "向明"
        }
    """.trimIndent()

    @Test
    fun dailyCheckSurvivesManualCheckAndSkipsInvalidFeed() {
        var time = 100_000_000L
        var requests = 0
        val manager = AppUpdateManager(
            context = app,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            nowMs = { time },
            appInfoProvider = { AppInfo("1.0.0-beta3", 3L, "14", 34, "Test") },
            textFetcher = {
                requests++
                if (requests % 2 == 1) manifestJson(sha256 = "bad") else manifestJson()
            },
            io = Dispatchers.Unconfined,
        )
        manager.checkInBackgroundIfDue()
        manager.checkInBackgroundIfDue()
        assertEquals(2, requests)
        manager.checkForUpdates()
        assertEquals(UpdateState.UpToDate, manager.state.value)
        time += 86_400_000L
        manager.checkInBackgroundIfDue()
        assertEquals(6, requests)
    }

    @Test
    fun primaryCnbFeedDetectsUpdate() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val requested = mutableListOf<String>()
        val mgr = AppUpdateManager(
            context = app,
            scope = scope,
            feeds = listOf(
                UpdateFeed(UpdateChannel.CNB, "https://cnb.cool/test/android-latest.json"),
                UpdateFeed(UpdateChannel.GITHUB, "https://github.com/test/android-latest.json"),
            ),
            appInfoProvider = { AppInfo("1.0.0-beta2", 2L, "14", 34, "Test") },
            textFetcher = { url ->
                requested += url
                manifestJson()
            },
            io = Dispatchers.Unconfined,
        )

        mgr.checkForUpdates(manual = true)
        val state = withTimeout(5_000) { mgr.state.first { it is UpdateState.Available } } as UpdateState.Available
        assertEquals(listOf("https://cnb.cool/test/android-latest.json"), requested)
        assertEquals(UpdateChannel.CNB, state.channel)
        assertEquals("1.0.0-beta3", state.manifest.version)
    }

    @Test
    fun cnbFailureFallsBackToGitHub() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val requested = mutableListOf<String>()
        val mgr = AppUpdateManager(
            context = app,
            scope = scope,
            feeds = listOf(
                UpdateFeed(UpdateChannel.CNB, "https://cnb.cool/test/android-latest.json"),
                UpdateFeed(UpdateChannel.GITHUB, "https://github.com/test/android-latest.json"),
            ),
            appInfoProvider = { AppInfo("1.0.0-beta2", 2L, "14", 34, "Test") },
            textFetcher = { url ->
                requested += url
                if (url.contains("cnb.cool")) throw IOException("HTTP 404")
                manifestJson()
            },
            io = Dispatchers.Unconfined,
        )

        mgr.checkForUpdates(manual = true)
        val state = withTimeout(5_000) { mgr.state.first { it is UpdateState.Available } } as UpdateState.Available
        assertEquals(2, requested.size)
        assertEquals(UpdateChannel.GITHUB, state.channel)
    }

    @Test
    fun downloadFallsBackAndVerifiesSha256() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val payload = "verified-apk-bytes".toByteArray()
        val tmp = File.createTempFile("hash", ".apk").apply { writeBytes(payload); deleteOnExit() }
        val expectedSha = UpdateVersioning.sha256Hex(tmp)
        val manifest = UpdateManifest(
            version = "1.0.0-beta3",
            versionCode = 3L,
            fileName = "WeChatBridge-1.0.0-beta3-Android.apk",
            size = payload.size.toLong(),
            sha256 = expectedSha,
            downloadUrl = "https://cnb.cool/primary.apk",
            fallbackUrls = listOf("https://github.com/fallback.apk"),
        )

        val tried = mutableListOf<String>()
        val mgr = AppUpdateManager(
            context = app,
            scope = scope,
            fileDownloader = { url, dest, onProgress ->
                tried += url
                if (url.contains("cnb.cool")) throw IOException("502")
                dest.writeBytes(payload)
                onProgress(1f)
            },
            io = Dispatchers.Unconfined,
        )

        mgr.startDownload(manifest)
        val state = withTimeout(5_000) { mgr.state.first { it is UpdateState.ReadyToInstall } } as UpdateState.ReadyToInstall
        assertEquals(listOf("https://cnb.cool/primary.apk", "https://github.com/fallback.apk"), tried)
        assertTrue(state.apkFile.isFile)
    }

    @Test
    fun sha256MismatchRejectsApk() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val manifest = UpdateManifest(
            version = "1.0.0-beta3",
            versionCode = 3L,
            fileName = "tampered.apk",
            size = 10L,
            sha256 = "0".repeat(64),
            downloadUrl = "https://cnb.cool/tampered.apk",
        )
        val mgr = AppUpdateManager(
            context = app,
            scope = scope,
            fileDownloader = { _, dest, onProgress ->
                dest.writeText("tampered-data")
                onProgress(1f)
            },
            io = Dispatchers.Unconfined,
        )

        mgr.startDownload(manifest)
        val state = withTimeout(5_000) { mgr.state.first { it is UpdateState.Error } } as UpdateState.Error
        assertEquals(UpdateErrorKind.SHA256_MISMATCH, state.reason)
    }
}
