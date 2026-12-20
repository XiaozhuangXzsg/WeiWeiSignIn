package com.lzu.vvsignin.scheduler

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.lzu.vvsignin.VvApplication
import com.lzu.vvsignin.data.storage.SignLogStatus
import com.lzu.vvsignin.domain.SignRunOutcome
import com.lzu.vvsignin.notify.LocalNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 短生命周期前台执行服务：仅在定时闹钟唤醒后运行数秒，打卡结束立即销毁并释放内存（平时零常驻）。
 * 并在同一唤醒周期内附带 12 小时节流的静默更新/开发者公告检查（0 额外唤醒耗电）。
 */
class SignInRunnerService : Service() {

    companion object {
        const val EXTRA_IS_FALLBACK = "is_fallback"
        private const val WAKE_LOCK_TIMEOUT_MS = 60_000L
        private const val UPDATE_CHECK_INTERVAL_MS = 12L * 3600_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as VvApplication
        val c = app.container
        val triggerKind = intent?.getStringExtra(AlarmScheduler.EXTRA_TRIGGER_KIND) ?: "定时闹钟"
        val retryAttempt = intent?.getIntExtra(AlarmScheduler.EXTRA_RETRY_ATTEMPT, 0) ?: 0
        val isFallback = intent?.getBooleanExtra(EXTRA_IS_FALLBACK, false) ?: false

        val runningNotification = c.localNotifier.buildRunningNotification(triggerKind)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                LocalNotifier.NOTIFY_ID_RUNNER,
                runningNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(LocalNotifier.NOTIFY_ID_RUNNER, runningNotification)
        }

        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        val wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vvsignin:RunnerWakeLock")
        wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)

        scope.launch {
            try {
                val settings = c.store.getSettings()
                val session = c.store.getSession()

                // 先预约次日调度，确保任何异常都不会中断后续每日任务
                if (session.isLoggedIn && settings.autoEnabled) {
                    c.scheduler.scheduleDaily(settings)
                }

                // 兜底闹钟（如 21:20）若今晚已成功签到，直接零请求秒退
                val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                if (isFallback && settings.lastSuccessDate == today) {
                    return@launch
                }

                val outcome = c.engine.runSignIn(triggerKind)

                val scheduledRetry = if (outcome.shouldRetryLater) {
                    c.scheduler.scheduleRetry(retryAttempt + 1)
                } else {
                    false
                }

                val shouldNotify = when (outcome.status) {
                    SignLogStatus.SUCCESS -> settings.notifyOnSuccess
                    SignLogStatus.ALREADY_SIGNED, SignLogStatus.NO_ACTIVE_TASK -> settings.notifyOnSkip
                    SignLogStatus.MANUAL_REQUIRED, SignLogStatus.NEED_SMS, SignLogStatus.NEED_CAS_RELOGIN -> true
                    SignLogStatus.FAILED -> !scheduledRetry
                }

                if (shouldNotify) {
                    val content = if (outcome is SignRunOutcome.Failed && retryAttempt > 0) {
                        "${outcome.summary}（已重试 $retryAttempt 次仍未成功，请前往企业微信查看）"
                    } else {
                        outcome.summary
                    }
                    c.localNotifier.notifyResult(outcome.status, outcome.title, content)
                    c.remoteNotifier.sendIfConfigured(settings, outcome.title, content, outcome.status)
                }

                // 复用本次唤醒窗口静默检查 GitHub 新版本与开发者主动公告（12h 节流，零额外唤醒）
                val now = System.currentTimeMillis()
                if (now - settings.lastUpdateCheckAt >= UPDATE_CHECK_INTERVAL_MS) {
                    c.updateManager.checkForUpdates().onSuccess { info ->
                        c.store.updateSettings { it.copy(lastUpdateCheckAt = now) }
                        if (info.hasUpdate) {
                            c.localNotifier.notifyUpdateOrAnnouncement(
                                title = "薇薇签到发现新版本 v${info.latestVersion}",
                                content = "打开薇薇签到即可一键更新：${info.changelog.lines().firstOrNull().orEmpty()}",
                            )
                        } else if (info.noticeId.isNotBlank() && info.noticeId != settings.lastSeenNoticeId && info.noticeBody.isNotBlank()) {
                            c.store.updateSettings { it.copy(lastSeenNoticeId = info.noticeId) }
                            c.localNotifier.notifyUpdateOrAnnouncement(
                                title = info.noticeTitle.ifBlank { "薇薇签到开发者公告" },
                                content = info.noticeBody,
                            )
                        }
                    }
                }
            } finally {
                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
                stopForegroundCompat()
                stopSelf(startId)
            }
        }

        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(true)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
