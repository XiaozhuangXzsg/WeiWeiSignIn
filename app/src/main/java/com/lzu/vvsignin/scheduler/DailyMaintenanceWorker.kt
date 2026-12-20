package com.lzu.vvsignin.scheduler

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.lzu.vvsignin.VvApplication
import com.lzu.vvsignin.data.storage.SignLogStatus
import com.lzu.vvsignin.domain.AccountHealthResult
import com.lzu.vvsignin.widget.SignInWidgetUpdater

/**
 * 每日低功耗静默维护任务（WorkManager 24h 周期，联网时由系统合并调度）：
 * 1) 静默扫描 GitHub 新版本与开发者公告，发现新版本去重推送；
 * 2) 逐一静默检测全部已添加账号的会话健康状态（自动无感续期），若任意账号彻底失效则提前点名预警。
 */
class DailyMaintenanceWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VvApplication ?: return Result.success()
        val c = app.container
        val now = System.currentTimeMillis()

        // 1. 每日静默检查 GitHub 更新与主动推送公告
        runCatching {
            val settings = c.store.getSettings()
            c.updateManager.checkForUpdates().onSuccess { info ->
                c.store.updateSettings { it.copy(lastUpdateCheckAt = now) }
                if (info.hasUpdate && info.latestVersion != settings.lastNotifiedUpdateVersion) {
                    c.store.updateSettings { it.copy(lastNotifiedUpdateVersion = info.latestVersion) }
                    c.localNotifier.notifyUpdateOrAnnouncement(
                        title = "薇薇签到有新版本 v${info.latestVersion}",
                        content = "点击打开即可一键更新：${info.changelog.lines().firstOrNull().orEmpty()}",
                    )
                } else if (
                    info.noticeId.isNotBlank() &&
                    info.noticeId != settings.lastSeenNoticeId &&
                    info.noticeBody.isNotBlank()
                ) {
                    c.store.updateSettings { it.copy(lastSeenNoticeId = info.noticeId) }
                    c.localNotifier.notifyUpdateOrAnnouncement(
                        title = info.noticeTitle.ifBlank { "薇薇签到开发者公告" },
                        content = info.noticeBody,
                    )
                }
            }
        }

        // 2. 逐一静默检测所有已添加账号的健康状态
        val accounts = c.store.listAccounts()
        if (accounts.isNotEmpty()) {
            val healthList = c.engine.checkAllAccountsHealth()
            val unhealthy = healthList.filter { (_, res) ->
                !res.isHealthy && !(res is AccountHealthResult.Unhealthy && res.isNetwork)
            }
            if (unhealthy.isNotEmpty()) {
                val settings = c.store.getSettings()
                val firstAlertStatus = when (unhealthy.first().second) {
                    is AccountHealthResult.NeedCasRelogin -> SignLogStatus.NEED_CAS_RELOGIN
                    is AccountHealthResult.NeedSms -> SignLogStatus.NEED_SMS
                    else -> SignLogStatus.FAILED
                }
                val title = if (unhealthy.size == 1) {
                    "${unhealthy.first().first.displayName} 账号状态异常"
                } else {
                    "${unhealthy.size} 个账号状态异常，请提前处理"
                }
                val content = unhealthy.joinToString("\n") { (acc, res) ->
                    "${acc.displayName}：${res.summary}"
                } + "\n（建议在 ${settings.formattedScheduleTime} 自动打卡前打开薇薇签到重新授权）"

                c.localNotifier.notifyResult(firstAlertStatus, title, content)
                c.remoteNotifier.sendIfConfigured(settings, title, content, firstAlertStatus)
            }
            SignInWidgetUpdater.refreshAll(applicationContext, isRunning = false)
        }

        return Result.success()
    }
}
