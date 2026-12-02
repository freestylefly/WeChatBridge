package com.xiangming.wechatbridge

import android.app.Application
import com.xiangming.wechatbridge.bubble.BubbleService
import com.xiangming.wechatbridge.notify.CollectNotification

class App : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // 进行中的收集在进程重启后恢复常驻通知，之后通知跟着收集记录走。
        CollectNotification.restore(this)
        // 悬浮球开着且有悬浮窗权限：拉起前台服务（后台启动被系统拒绝时，下次回到前台再试）。
        BubbleService.sync(this)
    }
}
