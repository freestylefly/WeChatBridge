package com.xiangming.wechatbridge.deliver

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.core.content.getSystemService

/**
 * Puts the scene prompt on the clipboard before a send, as the backup for
 * targets that drop `EXTRA_TEXT` (android-plan §3.5).
 *
 * From Android 13 the system shows its own "copied" confirmation; showing a
 * Toast as well would say it twice, so callers check [Copied.systemConfirms]
 * and only confirm themselves below 33.
 */
class PromptClipboard(context: Context) {
    private val appContext = context.applicationContext

    sealed interface Result {
        data class Copied(val systemConfirms: Boolean) : Result

        /** Blank prompt: nothing to copy, clipboard left alone. */
        data object NothingToCopy : Result

        /** No clipboard service, or it threw (some ROMs restrict background access). */
        data object Failed : Result
    }

    fun copy(prompt: String?): Result {
        if (prompt.isNullOrBlank()) return Result.NothingToCopy
        val clipboard = appContext.getSystemService<ClipboardManager>() ?: return Result.Failed
        return try {
            clipboard.setPrimaryClip(ClipData.newPlainText(LABEL, prompt))
            Result.Copied(systemConfirms = systemConfirmsCopy)
        } catch (_: RuntimeException) {
            Result.Failed
        }
    }

    companion object {
        const val LABEL = "WeChatBridge prompt"

        /** Android 13+ shows a clipboard confirmation of its own. */
        val systemConfirmsCopy: Boolean get() = Build.VERSION.SDK_INT >= 33
    }
}
