package com.lzu.vvsignin.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.lzu.vvsignin.VvApplication
import com.lzu.vvsignin.data.storage.AuthMode
import com.lzu.vvsignin.domain.AccountHealthResult
import com.lzu.vvsignin.widget.SignInWidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 接收 AlarmManager 定时唤醒广播：
 * - ACTION_PRIMARY / ACTION_FALLBACK / ACTION_RETRY：拉起短时前台服务执行晚点名；
 * - ACTION_CAS_KEEPALIVE：每 75 分钟静默执行 CAS 双保活（0 通知打扰，带短时 WakeLock 防息屏中断，8.5s 广播防 ANR）。
 */
class SignInAlarmReceiver : BroadcastReceiver() {

    companion object {
        private val keepAliveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private const val KEEPALIVE_WAKELOCK_MS = 35_000L
        private const val BROADCAST_GRACE_MS = 8_500L
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AlarmScheduler.ACTION_CAS_KEEPALIVE) {
            handleCasKeepAlive(context)
            return
        }

        val triggerKind = intent.getStringExtra(AlarmScheduler.EXTRA_TRIGGER_KIND) ?: "定时闹钟"
        val retryAttempt = intent.getIntExtra(AlarmScheduler.EXTRA_RETRY_ATTEMPT, 0)
        val isFallback = intent.action == AlarmScheduler.ACTION_FALLBACK

        val serviceIntent = Intent(context, SignInRunnerService::class.java).apply {
            putExtra(AlarmScheduler.EXTRA_TRIGGER_KIND, triggerKind)
            putExtra(AlarmScheduler.EXTRA_RETRY_ATTEMPT, retryAttempt)
            putExtra(SignInRunnerService.EXTRA_IS_FALLBACK, isFallback)
        }
        startForegroundCompat(context, serviceIntent)
    }

    private fun handleCasKeepAlive(context: Context) {
        val app = context.applicationContext as? VvApplication ?: return
        val c = app.container

        // 第一时间续约下一次 75 分钟精准保活，确保链式永不断裂
        c.scheduler.scheduleNextCasKeepAlive()

        val pending = goAsync()
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vvsignin:CasKeepAliveLock")
        wakeLock?.acquire(KEEPALIVE_WAKELOCK_MS)

        val workJob = keepAliveScope.launch {
            try {
                val settings = c.store.getSettings()
                if (!settings.autoEnabled) return@launch
                val casAccounts = c.store.listAccounts().filter {
                    it.isLoggedIn && it.autoEnabled && it.authMode == AuthMode.CAS_WEB_ZERO_CONFLICT
                }
                if (casAccounts.isEmpty()) return@launch

                val now = System.currentTimeMillis()
                for (acc in casAccounts) {
                    val health = c.engine.keepAliveCasAccount(acc.id)
                    val isNetFlake = health is AccountHealthResult.Unhealthy && health.isNetwork
                    if (!isNetFlake) {
                        c.store.updateAccountHealth(acc.id, now, health.isHealthy, health.summary)
                    }
                }
                SignInWidgetUpdater.refreshAll(context.applicationContext, isRunning = false)
            } finally {
                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
            }
        }

        // 广播窗口最多等待 8.5s 后优雅 finish() 绝不触发 10s ANR；若慢网未完成则由 WakeLock 护送协程自然结束
        keepAliveScope.launch {
            try {
                withTimeoutOrNull(BROADCAST_GRACE_MS) { workJob.join() }
            } finally {
                runCatching { pending.finish() }
            }
        }
    }
}
