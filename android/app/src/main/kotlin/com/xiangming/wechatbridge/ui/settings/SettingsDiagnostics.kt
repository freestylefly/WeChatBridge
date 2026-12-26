package com.xiangming.wechatbridge.ui.settings

import com.xiangming.wechatbridge.core.util.DiagnosticsLog
import java.io.File
import java.time.Instant

/**
 * 导出的诊断文本：版本与设置状态，加上最近的脱敏导入记录（[DiagnosticsLog] 写的 JSON）。
 * 不含聊天内容、文件夹名与完整文件名。标签用英文，报告是给开发者看、可直接贴进 issue 的。
 */
object SettingsDiagnostics {
    fun report(appInfo: AppInfo, state: SettingsUiState, records: File, now: Instant): String = buildString {
        appendLine("WeChatBridge Android diagnostics")
        appendLine("generated: $now")
        appendLine("version: ${appInfo.versionName ?: "?"} (${appInfo.versionCode})")
        appendLine("android: ${appInfo.androidRelease} (sdk ${appInfo.sdkInt})")
        appendLine("device: ${appInfo.device}")
        appendLine("retentionDays: ${state.retentionDays}")
        appendLine("saveEntryEnabled: ${state.saveEntryEnabled}")
        appendLine("collectEntryEnabled: ${state.collectEntryEnabled}")
        appendLine("vault: ${state.vault.status ?: "UNKNOWN"}")
        appendLine("folder: ${state.folder.status ?: "UNKNOWN"}")

        val files = recordFiles(records)
        appendLine("records: ${files.size} (newest first, at most ${DiagnosticsLog.RETAINED_RECORDS})")
        for (file in files) {
            appendLine()
            appendLine("--- ${file.name} ---")
            appendLine(runCatching { file.readText(Charsets.UTF_8).trimEnd() }.getOrDefault("(unreadable)"))
        }
    }

    private fun recordFiles(directory: File): List<File> =
        directory.listFiles { file -> file.isFile && !file.name.startsWith(".") }
            .orEmpty()
            .sortedByDescending { it.lastModified() }
            .take(DiagnosticsLog.RETAINED_RECORDS)
}
