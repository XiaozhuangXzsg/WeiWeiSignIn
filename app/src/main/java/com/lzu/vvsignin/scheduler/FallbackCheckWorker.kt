package com.lzu.vvsignin.scheduler

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.lzu.vvsignin.VvApplication
import com.lzu.vvsignin.data.storage.SignLogStatus
import com.lzu.vvsignin.widget.SignInWidgetUpdater

/**
 * 第 2 层保活：WorkManager SQLite 持久化每日兜底巡检（支持多账号精准补签）。
 * 若所有已启用账号当日皆已签过，零网络请求秒退；否则仅对未签账号补签。
 */
class FallbackCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_TRIGGER_SOURCE = "trigger_source"
        const val KEY_SKIP_SIGNED = "skip_signed"
    }

    override suspend fun doWork(): Result {
        val app = applicationContext as? VvApplication ?: return Result.success()
        val c = app.container
        val accounts = c.store.listAccounts()
        val settings = c.store.getSettings()
        if (accounts.isEmpty() || !settings.autoEnabled) return Result.success()

        c.scheduler.scheduleDaily(settings)

        val source = inputData.getString(KEY_TRIGGER_SOURCE) ?: "WorkManager兜底"
        val skipSigned = inputData.getBoolean(KEY_SKIP_SIGNED, true)

        SignInWidgetUpdater.refreshAll(applicationContext, isRunning = true)
        val report = c.engine.runSignInForAllEnabled(
            triggerSource = source,
            skipAlreadySignedToday = skipSigned,
        )
        SignInWidgetUpdater.refreshAll(applicationContext, isRunning = false)

        report.earliestUpcomingBeginAtMillis?.let { upcomingAt ->
            c.scheduler.scheduleUpcomingWindow(upcomingAt)
        }

        if (report.items.isEmpty()) return Result.success()

        val overall = report.overallStatus
        val shouldNotify = when (overall) {
            SignLogStatus.SUCCESS -> settings.notifyOnSuccess
            SignLogStatus.ALREADY_SIGNED, SignLogStatus.NO_ACTIVE_TASK -> settings.notifyOnSkip
            SignLogStatus.MANUAL_REQUIRED, SignLogStatus.NEED_SMS, SignLogStatus.NEED_CAS_RELOGIN, SignLogStatus.FAILED -> true
        }
        if (shouldNotify) {
            c.localNotifier.notifyResult(overall, report.notificationTitle, report.notificationSummary)
            c.remoteNotifier.sendIfConfigured(settings, report.notificationTitle, report.notificationSummary, overall)
        }
        return Result.success()
    }
}
