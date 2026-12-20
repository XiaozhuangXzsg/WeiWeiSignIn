package com.lzu.vvsignin.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.lzu.vvsignin.VvApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 手机重启、修改时间/时区或应用覆盖安装后自动重新注册每日晚点名闹钟。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext as? VvApplication ?: run {
            pending.finish()
            return
        }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val accounts = app.container.store.listAccounts()
                val settings = app.container.store.getSettings()
                app.container.scheduler.ensureDailyMaintenanceScheduled()
                if (accounts.isNotEmpty() && settings.autoEnabled) {
                    app.container.scheduler.scheduleDaily(settings)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
