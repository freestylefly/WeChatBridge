package com.xiangming.wechatbridge.deliver

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import com.xiangming.wechatbridge.core.deliver.CustomTargetSpec
import com.xiangming.wechatbridge.core.deliver.DeclaredReceiver
import com.xiangming.wechatbridge.core.deliver.MimeKind
import com.xiangming.wechatbridge.core.deliver.SendAction
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.core.deliver.TargetProfile

/** Where an Intent target stands on this device. */
sealed interface Resolution {
    /**
     * Installed. [activity] is the declared [TargetProfile.sendActivity] when the
     * package still has it, otherwise the first activity that answers
     * `SEND` with the full MIME wildcard in the package, or null when none does (then only
     * `setPackage` or the chooser can work).
     */
    data class Installed(val packageName: String, val activity: String?, val declaredActivityFound: Boolean) : Resolution

    /** None of [packageNames] is installed (or visible: see `<queries>` in the manifest). */
    data class NotInstalled(val packageNames: List<String>) : Resolution

    /** The chooser, or a SAF writer: nothing to resolve. */
    data object NotAnApp : Resolution
}

/** An installed app that takes shares, for the "add an app" list (A3.6). */
data class ShareableApp(val packageName: String, val label: String)

/**
 * Package lookups for delivery. Never needs `QUERY_ALL_PACKAGES`: the manifest
 * `<queries>` names every built-in package and the `SEND` / `SEND_MULTIPLE`
 * intents, which is exactly what these queries ask about.
 */
class TargetResolver(context: Context) {
    private val appContext = context.applicationContext
    private val pm: PackageManager = appContext.packageManager

    fun isInstalled(packageName: String): Boolean = try {
        packageInfo(packageName)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** The first installed package of [profile], with its receiving activity. */
    fun resolve(profile: TargetProfile): Resolution {
        if (profile.kind == TargetKind.CHOOSER || profile.isWriter || profile.packageNames.isEmpty()) {
            return Resolution.NotAnApp
        }
        return resolve(profile.packageNames, profile.sendActivity)
    }

    fun resolve(packageNames: List<String>, sendActivity: String?): Resolution {
        val pkg = packageNames.firstOrNull(::isInstalled) ?: return Resolution.NotInstalled(packageNames)
        val receivers = sendReceivers(pkg)
        val declared = sendActivity?.takeIf { it in receivers }
        return Resolution.Installed(pkg, declared ?: receivers.firstOrNull(), declaredActivityFound = declared != null)
    }

    /** Activity class names in [packageName] that answer `SEND` or `SEND_MULTIPLE` with any MIME. */
    fun sendReceivers(packageName: String): List<String> =
        SendAction.entries.flatMap { action ->
            query(Intent(action.intentAction).setType("*/*").setPackage(packageName))
        }.mapNotNull { it.activityInfo?.name }.distinct()

    /** Class names of the activities that take [intent] (narrow it with `setPackage` first). */
    fun matchingActivities(intent: Intent): List<String> =
        query(intent).mapNotNull { it.activityInfo?.name }.distinct()

    /**
     * What [packageName] declares for every [SendAction] × [MimeKind]: the
     * complete probe [TargetProfile.custom] expects. Null when not installed.
     */
    fun customSpec(packageName: String): CustomTargetSpec? {
        if (!isInstalled(packageName)) return null
        val receivers = SendAction.entries.flatMap { action ->
            MimeKind.entries.mapNotNull { mime ->
                val hit = query(Intent(action.intentAction).setType(mime.mimeType).setPackage(packageName)).firstOrNull()
                hit?.let { DeclaredReceiver(action, mime, it.activityInfo?.name) }
            }
        }
        return CustomTargetSpec(packageName, label(packageName) ?: packageName, receivers)
    }

    /** Every other installed app that takes `SEND` or `SEND_MULTIPLE`, sorted by label. */
    fun shareableApps(): List<ShareableApp> =
        SendAction.entries.flatMap { query(Intent(it.intentAction).setType("*/*")) }
            .mapNotNull { it.activityInfo?.packageName }
            .distinct()
            .filter { it != appContext.packageName }
            .map { ShareableApp(it, label(it) ?: it) }
            .sortedBy { it.label.lowercase() }

    fun label(packageName: String): String? = runCatching {
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrNull()

    private fun packageInfo(packageName: String) =
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, 0)
        }

    private fun query(intent: Intent): List<ResolveInfo> =
        if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }
}

/** The framework action string for a [SendAction]. */
val SendAction.intentAction: String
    get() = when (this) {
        SendAction.SEND -> Intent.ACTION_SEND
        SendAction.SEND_MULTIPLE -> Intent.ACTION_SEND_MULTIPLE
    }
