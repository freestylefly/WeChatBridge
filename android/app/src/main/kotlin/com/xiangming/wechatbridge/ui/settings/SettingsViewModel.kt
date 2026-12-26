package com.xiangming.wechatbridge.ui.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.core.note.NoteDelivery
import com.xiangming.wechatbridge.data.Preferences
import com.xiangming.wechatbridge.saf.TreeStatus
import com.xiangming.wechatbridge.saf.TreeStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.time.Instant

/** 系统分享面板里的两个入口，对应 Manifest 里的 activity-alias。 */
enum class ShareEntry(val className: String) {
    /** 「存入微信流」。 */
    SAVE("com.xiangming.wechatbridge.receive.SaveAlias"),

    /** 「分批收集到微信流」。 */
    COLLECT("com.xiangming.wechatbridge.receive.CollectAlias"),
    ;

    val other: ShareEntry get() = if (this == SAVE) COLLECT else SAVE
}

/** 入口别名的启用状态；生产实现是 [PackageEntryComponents]。 */
interface EntryComponents {
    fun isEnabled(entry: ShareEntry): Boolean
    fun setEnabled(entry: ShareEntry, enabled: Boolean)
}

class PackageEntryComponents(context: Context) : EntryComponents {
    private val app = context.applicationContext
    private val packageManager = app.packageManager

    private fun component(entry: ShareEntry) = ComponentName(app.packageName, entry.className)

    override fun isEnabled(entry: ShareEntry): Boolean {
        val component = component(entry)
        return when (packageManager.getComponentEnabledSetting(component)) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED,
            -> false
            // 没有覆盖：按 Manifest 声明（默认启用）。
            else -> runCatching {
                @Suppress("DEPRECATION")
                packageManager.getActivityInfo(component, PackageManager.GET_DISABLED_COMPONENTS).enabled
            }.getOrDefault(true)
        }
    }

    override fun setEnabled(entry: ShareEntry, enabled: Boolean) {
        packageManager.setComponentEnabledSetting(
            component(entry),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }
}

/** 「关于」与诊断报告用到的应用信息。 */
data class AppInfo(
    /** null：读不到。 */
    val versionName: String?,
    val versionCode: Long,
    val androidRelease: String,
    val sdkInt: Int,
    val device: String,
) {
    companion object {
        fun read(context: Context): AppInfo {
            val info = runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }.getOrNull()
            return AppInfo(
                versionName = info?.versionName,
                versionCode = info?.let { PackageInfoCompat.getLongVersionCode(it) } ?: 0L,
                androidRelease = Build.VERSION.RELEASE.orEmpty(),
                sdkInt = Build.VERSION.SDK_INT,
                device = listOf(Build.MANUFACTURER, Build.MODEL).filter { !it.isNullOrBlank() }.joinToString(" "),
            )
        }
    }
}

/** 一个保存位置（Obsidian 库 / 默认文件夹）现在的样子。 */
data class FolderState(
    val kind: TargetKind,
    /** null：正在检查（要读文档提供方）。 */
    val status: TreeStatus? = TreeStatus.NOT_CHOSEN,
    /** 已选目录的显示名；未选、失效或读不到时为 null。 */
    val name: String? = null,
    /** 用户输入的子文件夹原样；空表示用默认名。 */
    val subfolder: String = "",
) {
    val chosen: Boolean get() = status != TreeStatus.NOT_CHOSEN
}

/** 一次性提示，由页面翻译成文案。 */
enum class SettingsMessage { LAST_ENTRY, FOLDER_REFUSED, EXPORT_OK, EXPORT_FAILED }

data class SettingsUiState(
    val vault: FolderState = FolderState(TargetKind.VAULT),
    val folder: FolderState = FolderState(TargetKind.FOLDER),
    /** 0：从不清理。 */
    val retentionDays: Int = Preferences.DEFAULT_RETENTION_DAYS,
    val saveEntryEnabled: Boolean = true,
    val collectEntryEnabled: Boolean = true,
    val message: SettingsMessage? = null,
    /** 保留天数等偏好读出来之后为 true；之前显示的是默认值。 */
    val loaded: Boolean = false,
) {
    fun entryEnabled(entry: ShareEntry): Boolean = if (entry == ShareEntry.SAVE) saveEntryEnabled else collectEntryEnabled

    /** 只剩这一个入口开着：它的开关要锁住。 */
    fun isLastEntry(entry: ShareEntry): Boolean = entryEnabled(entry) && !entryEnabled(entry.other)

    fun folder(kind: TargetKind): FolderState = if (kind == TargetKind.VAULT) vault else folder
}

class SettingsViewModel(
    private val preferences: Preferences,
    private val treeStore: TreeStore,
    private val entries: EntryComponents,
    /** `<filesDir>/inbox/diagnostics`：脱敏的导入记录。 */
    private val diagnosticsDirectory: File,
    private val appInfo: AppInfo,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Instant = { Instant.now() },
) : ViewModel() {
    /** 状态与名称要读文档提供方，查询结果连同当时的 uri 一起存，uri 变了就当作过期。 */
    private data class Detail(val uri: Uri?, val status: TreeStatus, val name: String?)

    private val details = MutableStateFlow<Map<TargetKind, Detail>>(emptyMap())
    private val entryStates = MutableStateFlow(readEntries())
    private val message = MutableStateFlow<SettingsMessage?>(null)

    val state: StateFlow<SettingsUiState> = combine(
        treeStore.roots,
        details,
        preferences.retentionDays,
        entryStates,
        message,
    ) { roots, details, retention, entryStates, message ->
        fun folder(kind: TargetKind): FolderState {
            val root = roots.getValue(kind)
            val detail = details[kind]?.takeIf { it.uri == root.uri }
            return FolderState(
                kind = kind,
                status = if (root.uri == null) TreeStatus.NOT_CHOSEN else detail?.status,
                name = detail?.name,
                subfolder = root.subfolder,
            )
        }
        SettingsUiState(
            vault = folder(TargetKind.VAULT),
            folder = folder(TargetKind.FOLDER),
            retentionDays = retention,
            saveEntryEnabled = entryStates.getValue(ShareEntry.SAVE),
            collectEntryEnabled = entryStates.getValue(ShareEntry.COLLECT),
            message = message,
            loaded = true,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        SettingsUiState(
            saveEntryEnabled = entryStates.value.getValue(ShareEntry.SAVE),
            collectEntryEnabled = entryStates.value.getValue(ShareEntry.COLLECT),
        ),
    )

    init {
        refresh()
    }

    /** 回到前台时重查：授权可能在系统设置里被撤销，别名状态也可能被改。 */
    fun refresh() {
        entryStates.value = readEntries()
        viewModelScope.launch {
            val next = withContext(io) {
                TreeStore.KINDS.associateWith { kind ->
                    val uri = treeStore.root(kind).uri
                    val status = treeStore.status(kind)
                    val name = if (status == TreeStatus.GRANTED) treeStore.folderName(kind) else null
                    Detail(uri, status, name)
                }
            }
            details.value = next
        }
    }

    // ---- 保存位置 ----

    /** `OpenDocumentTree` 的结果；null 是用户取消。 */
    fun pickTree(kind: TargetKind, tree: Uri?) {
        if (tree == null) return
        viewModelScope.launch {
            val status = withContext(io) { treeStore.grant(kind, tree) }
            if (status == TreeStatus.LOST) message.value = SettingsMessage.FOLDER_REFUSED
            refresh()
        }
    }

    fun clearTree(kind: TargetKind) {
        viewModelScope.launch {
            withContext(io) { treeStore.clear(kind) }
            refresh()
        }
    }

    /** 输入框每次变化都存；写入时 [TreeStore.Root.effectiveSubfolder] 会去掉首尾空白。 */
    fun setSubfolder(kind: TargetKind, text: String) {
        treeStore.setSubfolder(kind, text)
    }

    // ---- 中转站 ----

    fun setRetentionDays(days: Int) {
        viewModelScope.launch { preferences.setRetentionDays(days) }
    }

    // ---- 分享入口 ----

    /**
     * 启用 / 禁用 [entry] 的别名。要关掉最后一个开着的入口时拒绝（用户会无处可分享），
     * 提示 [SettingsMessage.LAST_ENTRY] 并返回 false。
     */
    fun setEntryEnabled(entry: ShareEntry, enabled: Boolean): Boolean {
        if (!enabled && !entries.isEnabled(entry.other)) {
            message.value = SettingsMessage.LAST_ENTRY
            entryStates.value = readEntries()
            return false
        }
        entries.setEnabled(entry, enabled)
        entryStates.value = readEntries()
        return true
    }

    private fun readEntries(): Map<ShareEntry, Boolean> = ShareEntry.entries.associateWith { entries.isEnabled(it) }

    // ---- 诊断 ----

    /** 把报告写进 [open] 给出的流（`CreateDocument` 的 uri）；null 流或写失败都算失败。 */
    fun exportDiagnostics(open: () -> OutputStream?) {
        viewModelScope.launch {
            val ok = withContext(io) {
                runCatching {
                    val out = open() ?: return@runCatching false
                    out.use { it.write(diagnosticsReport().toByteArray(Charsets.UTF_8)) }
                    true
                }.getOrDefault(false)
            }
            message.value = if (ok) SettingsMessage.EXPORT_OK else SettingsMessage.EXPORT_FAILED
        }
    }

    internal fun diagnosticsReport(): String =
        SettingsDiagnostics.report(appInfo, state.value, diagnosticsDirectory, now())

    fun consumeMessage() {
        message.value = null
    }

    val defaultSubfolder: String get() = NoteDelivery.DEFAULT_FOLDER
}
