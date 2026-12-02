package com.xiangming.wechatbridge.bubble

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.xiangming.wechatbridge.MainActivity

/**
 * Invisible no-history trampoline used by [BubbleTileService] and [BubbleNotification]
 * so tapping the Quick Settings tile or notification cleanly collapses the system shade
 * on Android 12–16 and opens [BubblePanelWindow] directly over the foreground app.
 */
class BubblePanelTriggerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (OverlayPermission.canDraw(this)) {
            BubbleService.openPanel(this)
        } else {
            runCatching {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
            }
        }
        finish()
        suppressTransition()
    }

    @Suppress("DEPRECATION")
    private fun suppressTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        fun intent(context: Context): Intent =
            Intent(context, BubblePanelTriggerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
