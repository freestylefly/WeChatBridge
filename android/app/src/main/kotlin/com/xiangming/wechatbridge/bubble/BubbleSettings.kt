package com.xiangming.wechatbridge.bubble

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The bubble switch and where the bubble rests, in plain SharedPreferences:
 * the share receiver and `App.onCreate` read them synchronously, before any
 * coroutine could load DataStore. Device-local, like the overlay permission.
 */
class BubbleSettings(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE),
    )

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))

    /** The user's switch; whether the bubble can show also needs the overlay permission. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    val isEnabled: Boolean get() = _enabled.value

    fun setEnabled(value: Boolean) {
        prefs.edit { putBoolean(KEY_ENABLED, value) }
        _enabled.value = value
    }

    private val _autoHideWhenEmpty = MutableStateFlow(prefs.getBoolean(KEY_AUTO_HIDE_EMPTY, true))

    /** Hide the slim edge handle when staged count == 0; service keeps listening. Default ON. */
    val autoHideWhenEmpty: StateFlow<Boolean> = _autoHideWhenEmpty.asStateFlow()

    val isAutoHideWhenEmpty: Boolean get() = _autoHideWhenEmpty.value

    fun setAutoHideWhenEmpty(value: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO_HIDE_EMPTY, value) }
        _autoHideWhenEmpty.value = value
    }

    private val _zeroOverlayMode = MutableStateFlow(prefs.getBoolean(KEY_ZERO_OVERLAY, false))

    /** Never show the edge handle; open the staged panel via Quick Settings Tile or notification. Default OFF. */
    val zeroOverlayMode: StateFlow<Boolean> = _zeroOverlayMode.asStateFlow()

    val isZeroOverlayMode: Boolean get() = _zeroOverlayMode.value

    fun setZeroOverlayMode(value: Boolean) {
        prefs.edit { putBoolean(KEY_ZERO_OVERLAY, value) }
        _zeroOverlayMode.value = value
    }

    var placement: BubblePlacement
        get() {
            val edge = when (prefs.getString(KEY_EDGE, null)) {
                EDGE_LEFT -> BubbleEdge.LEFT
                EDGE_RIGHT -> BubbleEdge.RIGHT
                else -> BubblePlacement.DEFAULT.edge
            }
            val y = prefs.getFloat(KEY_Y, BubblePlacement.DEFAULT.yFraction)
            return BubblePlacement(edge, if (y.isNaN()) BubblePlacement.DEFAULT.yFraction else y.coerceIn(0f, 1f))
        }
        set(value) {
            prefs.edit {
                putString(KEY_EDGE, if (value.edge == BubbleEdge.LEFT) EDGE_LEFT else EDGE_RIGHT)
                putFloat(KEY_Y, value.yFraction.coerceIn(0f, 1f))
            }
        }

    companion object {
        const val FILE_NAME = "bubble"
        const val KEY_ENABLED = "enabled"
        const val KEY_AUTO_HIDE_EMPTY = "auto_hide_empty"
        const val KEY_ZERO_OVERLAY = "zero_overlay"
        const val KEY_EDGE = "edge"
        const val KEY_Y = "y_fraction"
        private const val EDGE_LEFT = "left"
        private const val EDGE_RIGHT = "right"
    }
}

/** 「显示在其他应用上层」 and the Xiaomi extras. */
object OverlayPermission {
    fun canDraw(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** The system page for this app's overlay permission. */
    fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))

    val isXiaomi: Boolean get() = BubbleToggle.isXiaomi(Build.MANUFACTURER, Build.BRAND)

    /**
     * MIUI / HyperOS 「应用权限」 page (其他权限 → 后台弹出界面 / 显示悬浮窗). A private
     * page that may be missing or locked down, so it falls back to the app's
     * system details page. Returns whether anything opened.
     */
    fun openXiaomiPermissions(context: Context): Boolean {
        val miui = Intent("miui.intent.action.APP_PERM_EDITOR")
            .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
            .putExtra("extra_pkgname", context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStart(context, miui)) return true
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return tryStart(context, details)
    }

    private fun tryStart(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
