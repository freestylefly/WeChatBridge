package com.xiangming.wechatbridge

import android.content.Context
import android.webkit.MimeTypeMap
import androidx.core.content.pm.PackageInfoCompat
import com.xiangming.wechatbridge.bubble.BubbleSettings
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.data.Preferences
import com.xiangming.wechatbridge.data.RelayStore
import com.xiangming.wechatbridge.data.SceneStore
import com.xiangming.wechatbridge.data.SummaryCache
import com.xiangming.wechatbridge.receive.UriImporter
import com.xiangming.wechatbridge.saf.TreeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import java.io.File
import com.xiangming.wechatbridge.deliver.Dispatch
import com.xiangming.wechatbridge.deliver.IntentDispatch
import com.xiangming.wechatbridge.deliver.IntentDispatcher
import com.xiangming.wechatbridge.deliver.PromptClipboard
import com.xiangming.wechatbridge.deliver.TargetResolver
import com.xiangming.wechatbridge.update.AppUpdateManager

/**
 * 手写依赖容器（不引入 Hilt / KSP）。
 *
 * 槽位由骨架任务 A0.2 一次预留；后续任务只在自己负责的槽位里填实现，
 * 需要新增槽位时向主线执行者提出（见 android-plan §5.8）。
 */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    /** Process-lifetime scope for work that must outlive screens (store loads, the undo timer). */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // data/ —— RelayStore：中转站批次读写（A2.1）。首次取用时加载并按保留天数清理一次。
    val relayStore: RelayStore by lazy {
        RelayStore(
            inbox = inbox,
            relayFilesRoot = File(appContext.cacheDir, "Relay"),
            deliveriesDirectory = File(appContext.cacheDir, "deliveries"),
            scope = appScope,
            summaryCache = summaryCache,
        ).also { store -> store.start { preferences.retentionDays.first() } }
    }

    // data/ —— Preferences：DataStore 偏好（目标顺序、隐藏、格式覆盖、最近目标、保留天数、引导）（A2.1）
    val preferences: Preferences by lazy { Preferences.create(appContext) }

    // data/ —— SummaryCache：卡片摘要缓存（与 iOS 一致，放在批次目录的 relay-cache.json）（A2.1）
    val summaryCache: SummaryCache by lazy { SummaryCache() }

    // receive/ —— Inbox：<filesDir>/inbox（staging / ready / diagnostics，android-plan §3.3）（A1.10）
    val inbox: Inbox by lazy { Inbox(File(appContext.filesDir, "inbox")) }

    // receive/ —— UriImporter：接收分享并写入 staging（A1.10）
    val uriImporter: UriImporter by lazy {
        UriImporter(
            inbox = inbox,
            buildVersion = buildVersion(),
            extensionLookup = { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) },
        )
    }

    /** versionCode, like iOS CFBundleVersion in diagnostics; "?" when unreadable. */
    private fun buildVersion(): String = runCatching {
        @Suppress("DEPRECATION")
        val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        PackageInfoCompat.getLongVersionCode(info).toString()
    }.getOrDefault("?")

    // deliver/ —— TargetResolver / IntentDispatcher：投递目标与 Intent 发送（A3.x）
    val targetResolver: TargetResolver by lazy { TargetResolver(appContext) }
    val intentDispatcher: IntentDispatcher by lazy { IntentDispatcher(targetResolver) }
    val promptClipboard: PromptClipboard by lazy { PromptClipboard(appContext) }

    /** What DeliverViewModel sends through; replaceable in tests (A3.4). */
    val dispatch: Dispatch by lazy { IntentDispatch(intentDispatcher) }

    // saf/ —— TreeStore：Obsidian 库与默认文件夹的 SAF 目录、持久授权与失效检测（A4.1）
    // 读写走 ContentResolver：调用方在 IO 线程上用。
    val treeStore: TreeStore by lazy { TreeStore.create(appContext) }

    // scene/ —— 场景与群记忆存储（<filesDir>/scenes.json、group-memories.json，JSON 与 iOS 一致）（A3.4）
    // 首次读文件发生在第一次调用时；调用方在 IO 线程上用。
    val sceneStore: SceneStore by lazy { SceneStore(appContext.filesDir) }

    // bubble/ —— 悬浮球开关与位置（SharedPreferences，接收入口和 App 启动时同步读）
    val bubbleSettings: BubbleSettings by lazy { BubbleSettings(appContext) }

    // update/ —— 应用内三通道自动更新（cnb.cool 主通道 -> GitHub Releases -> 蓝奏云兜底）
    val updateManager: AppUpdateManager by lazy { AppUpdateManager(appContext, appScope) }
}
