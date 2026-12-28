package com.lzu.vvsignin.scheduler

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.lzu.vvsignin.VvApplication
import com.lzu.vvsignin.data.storage.SignLogStatus
import com.lzu.vvsignin.notify.LocalNotifier
import com.lzu.vvsignin.widget.SignInWidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 短生命周期前台执行服务：仅在定时闹钟或桌面小组件触发后运行数秒，支持多账号串行隔离打卡，
 * 打卡结束后立即释放 WakeLock 与服务（平时零常驻、零占用）。
 */
class SignInRunnerService : Service() {

    companion object {
        const val EXTRA_IS_FALLBACK = "is_fallback"
        const val EXTRA_FORCE_NOTIFY = "force_notify"
        private const val WAKE_LOCK_TIMEOUT_MS = 120_000L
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
        val forceNotify = intent?.getBooleanExtra(EXTRA_FORCE_NOTIFY, false) ?: false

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
                val accounts = c.store.listAccounts()

                // 先预约次日调度，确保任何异常都不会中断后续每日任务
                if (accounts.isNotEmpty() && settings.autoEnabled) {
                    c.scheduler.scheduleDaily(settings)
                }

                SignInWidgetUpdater.refreshAll(applicationContext, isRunning = true)
                val report = c.engine.runSignInForAllEnabled(
                    triggerSource = triggerKind,
                    skipAlreadySignedToday = isFallback,
                )

                // 兜底巡检时如果全部账号今日皆已签过，直接静默退出零打扰
                if (isFallback && report.items.isEmpty() && report.skippedAlreadySignedCount > 0) {
                    return@launch
                }

                val scheduledRetry = if (report.anyRetryable) {
                    c.scheduler.scheduleRetry(retryAttempt + 1)
                } else {
                    false
                }

                // 若发现有账号晚点名时段尚未开始（例如 21:30 才开签），自动预约开签后 90 秒精准补签
                report.earliestUpcomingBeginAtMillis?.let { upcomingAt ->
                    c.scheduler.scheduleUpcomingWindow(upcomingAt)
                }

                val overall = report.overallStatus
                val shouldNotify = forceNotify || when (overall) {
                    SignLogStatus.SUCCESS -> settings.notifyOnSuccess
                    SignLogStatus.ALREADY_SIGNED, SignLogStatus.NO_ACTIVE_TASK -> settings.notifyOnSkip
                    SignLogStatus.MANUAL_REQUIRED, SignLogStatus.NEED_SMS, SignLogStatus.NEED_CAS_RELOGIN -> true
                    SignLogStatus.FAILED -> !scheduledRetry
                }

                if (shouldNotify) {
                    val content = if (overall == SignLogStatus.FAILED && retryAttempt > 0) {
                        "${report.notificationSummary}\n（已重试 $retryAttempt 次仍未成功，请前往企业微信查看）"
                    } else {
                        report.notificationSummary
                    }
                    c.localNotifier.notifyResult(overall, report.notificationTitle, content)
                    c.remoteNotifier.sendIfConfigured(settings, report.notificationTitle, content, overall)
                }

                // 复用本次唤醒窗口静默检查 GitHub 新版本与公告（12h 节流，零额外唤醒）
                val now = System.currentTimeMillis()
                if (now - settings.lastUpdateCheckAt >= UPDATE_CHECK_INTERVAL_MS) {
                    c.updateManager.checkForUpdates().onSuccess { info ->
                        c.store.updateSettings { it.copy(lastUpdateCheckAt = now) }
                        if (info.hasUpdate && info.latestVersion != settings.lastNotifiedUpdateVersion) {
                            c.store.updateSettings { it.copy(lastNotifiedUpdateVersion = info.latestVersion) }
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
                runCatching { SignInWidgetUpdater.refreshAll(applicationContext, isRunning = false) }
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
