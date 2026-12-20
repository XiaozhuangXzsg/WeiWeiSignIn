package com.lzu.vvsignin.scheduler

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.lzu.vvsignin.VvApplication
import com.lzu.vvsignin.notify.LocalNotifier

/**
 * 极简可选常驻守护服务：默认完全关闭（0 内存、0 耗电）；
 * 仅在极端严苛老机型用户手动开启设置里的「老机型常驻守护开关」时启动。
 */
class KeepAliveService : Service() {

    companion object {
        const val EXTRA_NEXT_TEXT = "next_text"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as VvApplication
        val nextText = intent?.getStringExtra(EXTRA_NEXT_TEXT).orEmpty().ifBlank { "每晚定时执行" }
        val notification = app.container.localNotifier.buildKeepAliveNotification(nextText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                LocalNotifier.NOTIFY_ID_KEEPALIVE,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(LocalNotifier.NOTIFY_ID_KEEPALIVE, notification)
        }
        return START_STICKY
    }
}
