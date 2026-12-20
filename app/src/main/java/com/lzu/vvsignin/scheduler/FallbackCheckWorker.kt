package com.lzu.vvsignin.scheduler

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.lzu.vvsignin.VvApplication
import com.lzu.vvsignin.data.storage.SignLogStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 第 2 层保活：WorkManager SQLite 持久化每日兜底巡检。
 * 若主闹钟在 21:05 已完成签到，直接零网络请求秒退（几乎 0 耗电）；
 * 若主闹钟被极端 ROM 丢弃，则由本 Worker 自动补签并重排明日调度。
 */
class FallbackCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VvApplication ?: return Result.success()
        val c = app.container
        val session = c.store.getSession()
        val settings = c.store.getSettings()
        if (!session.isLoggedIn || !settings.autoEnabled) return Result.success()

        // 顺手重排明日调度，形成闭环自愈
        c.scheduler.scheduleDaily(settings)

        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        if (settings.lastSuccessDate == today) {
            return Result.success()
        }

        val outcome = c.engine.runSignIn("WorkManager兜底")
        val shouldNotify = when (outcome.status) {
            SignLogStatus.SUCCESS -> settings.notifyOnSuccess
            SignLogStatus.ALREADY_SIGNED, SignLogStatus.NO_ACTIVE_TASK -> settings.notifyOnSkip
            SignLogStatus.MANUAL_REQUIRED, SignLogStatus.NEED_SMS, SignLogStatus.NEED_CAS_RELOGIN, SignLogStatus.FAILED -> true
        }
        if (shouldNotify) {
            c.localNotifier.notifyResult(outcome.status, outcome.title, outcome.summary)
            c.remoteNotifier.sendIfConfigured(settings, outcome.title, outcome.summary, outcome.status)
        }
        return Result.success()
    }
}
