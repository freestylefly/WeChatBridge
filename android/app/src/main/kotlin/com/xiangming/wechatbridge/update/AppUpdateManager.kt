package com.xiangming.wechatbridge.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.xiangming.wechatbridge.BuildConfig
import com.xiangming.wechatbridge.core.update.UpdateChannel
import com.xiangming.wechatbridge.core.update.UpdateFeed
import com.xiangming.wechatbridge.core.update.UpdateManifest
import com.xiangming.wechatbridge.core.update.UpdateVersioning
import com.xiangming.wechatbridge.ui.settings.AppInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val manifest: UpdateManifest, val channel: UpdateChannel) : UpdateState
    data class Downloading(val manifest: UpdateManifest, val progress: Float) : UpdateState
    data class Verifying(val manifest: UpdateManifest) : UpdateState
    data class ReadyToInstall(val manifest: UpdateManifest, val apkFile: File) : UpdateState
    data class Error(
        val reason: UpdateErrorKind,
        val detail: String? = null,
        val fallbackUrl: String = UpdateVersioning.DEFAULT_LANZOU_URL,
        val lanzouPassword: String = UpdateVersioning.DEFAULT_LANZOU_PASSWORD,
    ) : UpdateState
}

enum class UpdateErrorKind {
    CHECK_FAILED,
    DOWNLOAD_FAILED,
    SHA256_MISMATCH,
    INSTALL_FAILED,
}

enum class InstallLaunchResult {
    LAUNCHED,
    NEED_UNKNOWN_SOURCES_PERMISSION,
    FAILED,
}

/**
 * Android 端三通道自动更新管理器：
 * 1. 主通道：腾讯 cnb.cool Release（国内直连免梯子，读取 `android-latest.json`）
 * 2. 兜底通道 1：GitHub Releases（主通道异常时自动切换）
 * 3. 兜底通道 2：蓝奏云网页（均不可达时提供直链 + 提取码）
 *
 * 仅用于应用更新检测与 APK 下载，绝不上传任何聊天记录或本地文件。
 */
class AppUpdateManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val feeds: List<UpdateFeed> = UpdateVersioning.defaultFeeds(cnbRepo = BuildConfig.UPDATE_CNB_REPO),
    private val appInfoProvider: () -> AppInfo = { AppInfo.read(context) },
    private val textFetcher: (String) -> String = ::defaultFetchText,
    private val fileDownloader: (String, File, (Float) -> Unit) -> Unit = ::defaultDownloadFile,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private var downloadChannel = UpdateChannel.CNB
    private var activeJob: Job? = null

    /** 应用启动时静默检查（每 24 小时最多一次；网络失败保持静默不打扰用户）。 */
    fun checkInBackgroundIfDue() {
        if (isBusy()) return
        when (_state.value) {
            UpdateState.Idle, UpdateState.UpToDate, is UpdateState.Error -> Unit
            else -> return
        }
        val last = prefs.getLong(KEY_LAST_AUTO_CHECK, 0L)
        if (last > 0 && nowMs() - last in 0 until AUTO_CHECK_INTERVAL_MS) return
        prefs.edit().putLong(KEY_LAST_AUTO_CHECK, nowMs()).apply()
        checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean = true) {
        if (isBusy()) return
        activeJob = scope.launch {
            if (manual) _state.value = UpdateState.Checking
            val info = appInfoProvider()
            val result = withContext(io) { fetchFromFeeds() }
            when (result) {
                is FetchResult.Success -> {
                    val m = result.manifest
                    val newer = UpdateVersioning.isNewer(
                        remoteVersionCode = m.versionCode,
                        remoteVersionName = m.version,
                        currentVersionCode = info.versionCode,
                        currentVersionName = info.versionName,
                    )
                    if (newer) {
                        _state.value = UpdateState.Available(m, result.channel)
                    } else if (manual || _state.value is UpdateState.Error) {
                        _state.value = UpdateState.UpToDate
                    }
                }
                is FetchResult.Failed -> {
                    if (manual) {
                        _state.value = UpdateState.Error(
                            reason = UpdateErrorKind.CHECK_FAILED,
                            detail = result.message,
                        )
                    }
                }
            }
        }
    }

    fun startDownload(manifest: UpdateManifest) {
        if (isBusy()) return
        activeJob = scope.launch {
            val urls = manifest.candidateDownloadUrls()
            if (urls.isEmpty()) {
                _state.value = UpdateState.Error(
                    reason = UpdateErrorKind.DOWNLOAD_FAILED,
                    fallbackUrl = manifest.lanzouUrl ?: UpdateVersioning.DEFAULT_LANZOU_URL,
                    lanzouPassword = manifest.lanzouPassword ?: UpdateVersioning.DEFAULT_LANZOU_PASSWORD,
                )
                return@launch
            }

            downloadChannel = (_state.value as? UpdateState.Available)?.channel ?: UpdateChannel.CNB
            _state.value = UpdateState.Downloading(manifest, 0f)
            val updatesDir = UpdateFileProvider.updatesDir(context)
            // 清理旧缓存 APK，避免重复占空间。
            updatesDir.listFiles()?.forEach { old -> runCatching { old.delete() } }

            val safeName = manifest.fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }
            val targetApk = File(updatesDir, safeName)
            val partFile = File(updatesDir, java.util.UUID.randomUUID().toString() + ".part")

            var lastError: String? = null
            var downloaded = false
            for (url in urls) {
                try {
                    withContext(io) {
                        if (partFile.exists()) partFile.delete()
                        val downloadContext = coroutineContext
                        fileDownloader(url, partFile) { progress ->
                            downloadContext.ensureActive()
                            _state.value = UpdateState.Downloading(manifest, progress.coerceIn(0f, 1f))
                        }
                    }
                    downloaded = true
                    break
                } catch (ce: CancellationException) {
                    runCatching { partFile.delete() }
                    throw ce
                } catch (t: Throwable) {
                    runCatching { partFile.delete() }
                    lastError = t.message
                }
            }

            if (!downloaded) {
                _state.value = UpdateState.Error(
                    reason = UpdateErrorKind.DOWNLOAD_FAILED,
                    detail = lastError,
                    fallbackUrl = manifest.lanzouUrl ?: UpdateVersioning.DEFAULT_LANZOU_URL,
                    lanzouPassword = manifest.lanzouPassword ?: UpdateVersioning.DEFAULT_LANZOU_PASSWORD,
                )
                return@launch
            }

            _state.value = UpdateState.Verifying(manifest)
            val verified = withContext(io) {
                runCatching { UpdateVersioning.matchesSha256(partFile, manifest.sha256) }.getOrDefault(false)
            }
            if (!verified) {
                runCatching { partFile.delete() }
                _state.value = UpdateState.Error(
                    reason = UpdateErrorKind.SHA256_MISMATCH,
                    fallbackUrl = manifest.lanzouUrl ?: UpdateVersioning.DEFAULT_LANZOU_URL,
                    lanzouPassword = manifest.lanzouPassword ?: UpdateVersioning.DEFAULT_LANZOU_PASSWORD,
                )
                return@launch
            }

            if (targetApk.exists()) targetApk.delete()
            if (!partFile.renameTo(targetApk)) {
                partFile.delete()
                _state.value = UpdateState.Error(UpdateErrorKind.DOWNLOAD_FAILED)
                return@launch
            }
            _state.value = UpdateState.ReadyToInstall(manifest, targetApk)
        }
    }

    fun cancelDownload() {
        val current = _state.value as? UpdateState.Downloading ?: return
        activeJob?.cancel()
        activeJob = null
        _state.value = UpdateState.Available(current.manifest, downloadChannel)
    }

    fun launchInstaller(activityContext: Context, apkFile: File): InstallLaunchResult {
        val ready = _state.value as? UpdateState.ReadyToInstall ?: return InstallLaunchResult.FAILED
        val info = activityContext.packageManager.getPackageArchiveInfo(apkFile.path, 0)
        if (ready.apkFile != apkFile || info == null || info.packageName != activityContext.packageName ||
            (ready.manifest.versionCode > 0 &&
                androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info) != ready.manifest.versionCode)
        ) {
            _state.value = UpdateState.Error(UpdateErrorKind.INSTALL_FAILED)
            return InstallLaunchResult.FAILED
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activityContext.packageManager.canRequestPackageInstalls()
        ) {
            return InstallLaunchResult.NEED_UNKNOWN_SOURCES_PERMISSION
        }
        return runCatching {
            val contentUri = UpdateFileProvider.uriFor(activityContext, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, APK_MIME)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activityContext.startActivity(intent)
            InstallLaunchResult.LAUNCHED
        }.getOrElse { InstallLaunchResult.FAILED }
    }

    fun openUnknownSourcesSettings(activityContext: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activityContext.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { activityContext.startActivity(intent) }
        }
    }

    private fun isBusy(): Boolean = activeJob?.isActive == true || when (_state.value) {
        is UpdateState.Checking, is UpdateState.Downloading, is UpdateState.Verifying -> true
        else -> false
    }

    private sealed interface FetchResult {
        data class Success(val manifest: UpdateManifest, val channel: UpdateChannel) : FetchResult
        data class Failed(val message: String?) : FetchResult
    }

    private fun fetchFromFeeds(): FetchResult {
        var lastError: String? = null
        for (feed in feeds) {
            try {
                val raw = textFetcher(feed.url)
                val manifest = UpdateVersioning.decodeManifest(raw)
                return FetchResult.Success(manifest, feed.channel)
            } catch (t: Throwable) {
                lastError = t.message
            }
        }
        return FetchResult.Failed(lastError)
    }

    companion object {
        private const val PREFS_NAME = "wechatbridge_update_prefs"
        private const val KEY_LAST_AUTO_CHECK = "last_auto_check_ms"
        private const val AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
        private const val APK_MIME = "application/vnd.android.package-archive"

        private fun defaultFetchText(urlString: String): String {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 12_000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("User-Agent", "WeChatBridge-Android/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Cache-Control", "no-cache")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) throw IOException("HTTP $code")
                return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }

        private fun defaultDownloadFile(urlString: String, dest: File, onProgress: (Float) -> Unit) {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("User-Agent", "WeChatBridge-Android/${BuildConfig.VERSION_NAME}")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) throw IOException("HTTP $code")
                val total = conn.contentLengthLong
                val buf = ByteArray(64 * 1024)
                var received = 0L
                var lastPct = -1
                conn.inputStream.use { input ->
                    dest.outputStream().use { out ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            received += n
                            if (total > 0L) {
                                val pct = ((received * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct / 100f)
                                }
                            }
                        }
                    }
                }
                onProgress(1f)
            } finally {
                conn.disconnect()
            }
        }
    }
}
