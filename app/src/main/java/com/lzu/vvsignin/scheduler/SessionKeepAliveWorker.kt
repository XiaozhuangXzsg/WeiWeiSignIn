package com.lzu.vvsignin.scheduler

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.lzu.vvsignin.VvApplication
import com.lzu.vvsignin.data.storage.AuthMode
import com.lzu.vvsignin.domain.AccountHealthResult

/**
 * 极轻量 CAS 会话滑动保活任务（每 3 小时联网窗口触发一次）：
 * - 对每个已启用的零冲突 CAS 账号向 fdm.lzu.edu.cn 发一次 ~300B 只读探活（刷新 MOD_AUTH_CAS 滑动有效期）；
 * - 若 MOD_AUTH_CAS 恰好失效，自动触发后台无头 WebView 走官方 302 链无感换新；
 * - 全程静默不发打扰通知，全天总运行时间 ~1 秒，耗电几乎不可观测。
 */
class SessionKeepAliveWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VvApplication ?: return Result.success()
        val c = app.container
        val casAccounts = c.store.listAccounts().filter {
            it.isLoggedIn && it.autoEnabled && it.authMode == AuthMode.CAS_WEB_ZERO_CONFLICT
        }
        if (casAccounts.isEmpty()) return Result.success()

        val now = System.currentTimeMillis()
        for (acc in casAccounts) {
            val health = c.engine.checkAccountHealth(acc.id)
            val isNetFlake = health is AccountHealthResult.Unhealthy && health.isNetwork
            if (!isNetFlake) {
                c.store.updateAccountHealth(acc.id, now, health.isHealthy, health.summary)
            }
        }
        return Result.success()
    }
}
