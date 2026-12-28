package com.xiangming.wechatbridge

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.xiangming.wechatbridge.bubble.BubbleService
import com.xiangming.wechatbridge.notify.CollectNotification
import com.xiangming.wechatbridge.notify.QuickDeliverNotification
import com.xiangming.wechatbridge.receive.ActivityDropPermissions
import com.xiangming.wechatbridge.receive.DeliverLaunch
import com.xiangming.wechatbridge.receive.DropReceiver
import com.xiangming.wechatbridge.ui.drop.DropHost
import com.xiangming.wechatbridge.ui.drop.LocalDropHost
import com.xiangming.wechatbridge.ui.theme.WeChatBridgeTheme

class MainActivity : ComponentActivity() {
    /** A 「投给上次目标」 request not yet acted on; cleared once AppNav has navigated. */
    private val pendingLaunch = mutableStateOf<DeliverLaunch?>(null)

    /**
     * Drops from other apps (small window, split screen). Scoped to this
     * Activity: the URI grants end with it, so a copy still running when it is
     * destroyed is cancelled and its staging discarded.
     */
    private val dropHost: DropHost by lazy {
        val container = (application as App).container
        DropHost(
            receiver = DropReceiver(
                importer = container.uriImporter,
                scope = lifecycleScope,
                reload = container.relayStore::reload,
                joinCollection = container.relayStore::joinCollection,
                onCollected = { CollectNotification.sync(application, container.relayStore) },
            ),
            permissions = ActivityDropPermissions(this),
            context = this,
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as App).container
        // A recreated Activity has its back stack restored; the request was handled already.
        if (savedInstanceState == null) pendingLaunch.value = DeliverLaunch.parse(intent)?.let(::consume)
        // Pick up batches received while away; commit a pending delete before
        // the process can be killed, or it would come back.
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                container.relayStore.refresh()
                // In front now, so a bubble start the system refused from the background goes through.
                BubbleService.sync(this@MainActivity)
                // 每天最多静默检查一次新版本（不弹打断窗口，发现更新在设置页提示）。
                container.updateManager.checkInBackgroundIfDue()
            }
            override fun onStop(owner: LifecycleOwner) = container.relayStore.flushDeletion()
        })
        setContent {
            WeChatBridgeTheme {
                // 首装先走引导；读偏好要一点时间，读完前只画背景，免得中转站闪一下。
                // 带着投递请求进来（通知、收据卡）时直接去投递，不拦引导。
                val onboardingDone by produceState<Boolean?>(null) {
                    value = runCatching { container.preferences.current().onboardingDone }.getOrDefault(true)
                }
                when (val done = onboardingDone) {
                    null -> Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {}
                    else -> CompositionLocalProvider(LocalDropHost provides dropHost) {
                        AppNav(
                            container = container,
                            startDestination = remember {
                                if (done || pendingLaunch.value != null) Routes.RELAY else Routes.ONBOARDING
                            },
                            launch = pendingLaunch.value,
                            onLaunchConsumed = { pendingLaunch.value = null },
                        )
                    }
                }
            }
        }
    }

    /** singleTask: a receipt tap while the app is open arrives here. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        DeliverLaunch.parse(intent)?.let { pendingLaunch.value = consume(it) }
    }

    /**
     * Dismisses the quick-deliver notification and marks the batches used. A
     * relaunch from recents (nothing first-time) opens the panel without
     * preselecting the target, so it never sends twice.
     */
    private fun consume(launch: DeliverLaunch): DeliverLaunch {
        val fresh = QuickDeliverNotification.onLaunched(this, launch)
        return if (fresh.isEmpty() && launch.targetId != null) launch.copy(targetId = null) else launch
    }
}
