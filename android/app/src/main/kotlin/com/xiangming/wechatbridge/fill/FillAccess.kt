package com.xiangming.wechatbridge.fill

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.xiangming.wechatbridge.R

/** Whether 「一键填入」 can run, and the system pages that turn it on. */
object FillAccess {
    enum class State {
        /** Turned on and connected: [FillAccessibilityService.running] is there. */
        READY,

        /** Turned on in settings, but the service is not connected (killed, or still starting). */
        NOT_RUNNING,

        OFF,
    }

    fun state(context: Context): State = when {
        FillAccessibilityService.running != null -> State.READY
        isEnabled(context) -> State.NOT_RUNNING
        else -> State.OFF
    }

    fun isEnabled(context: Context): Boolean {
        val setting = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull()
        return FillServiceSetting.contains(setting, context.packageName, FillAccessibilityService::class.java.name)
    }

    /**
     * Android 13+ blocks turning on accessibility for a sideloaded app until
     * 「允许受限设置」 is allowed on its app details page (⋮ menu).
     */
    val mayBeRestricted: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun openAccessibilitySettings(context: Context): Boolean =
        tryStart(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    fun openAppDetails(context: Context): Boolean =
        tryStart(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName)))

    private fun tryStart(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

/** The toast for each [FillOutcome]. */
object FillMessages {
    fun toast(outcome: FillOutcome): Int = when (outcome) {
        FillOutcome.FILLED -> R.string.fill_done
        FillOutcome.TRUNCATED -> R.string.fill_truncated
        FillOutcome.PASTED -> R.string.fill_pasted
        FillOutcome.COPIED_ONLY -> R.string.fill_copied_only
        FillOutcome.NO_TARGET -> R.string.fill_no_target
        FillOutcome.FAILED -> R.string.fill_failed
    }
}
