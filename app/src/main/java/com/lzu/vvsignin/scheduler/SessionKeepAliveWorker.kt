package com.lzu.vvsignin.scheduler

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.lzu.vvsignin.VvApplication
import com.lzu.vvsignin.data.storage.AuthMode
import com.lzu.vvsignin.domain.AccountHealthResult

/**
 * 极轻量 CAS 会话双层保活任务（每 45 分钟联网窗口由系统合并触发一次）：
 * - 对每个已启用的零冲突 CAS 账号向 fdm.lzu.edu.cn 发一次 ~300B 只读探活（刷新 MOD_AUTH_CAS 滑动有效期）；
 * - 每 4 小时主动走一次无头 WebView 轻触 sso.lzu.edu.cn 维持 CASTGC 活跃，若 fdm 失效则自动无感换新；
 * - 临时超时/弱网波动绝不误报掉账号；全程静默不发打扰通知，全天总运行时间 <4 秒，耗电几乎不可观测。
 */
class SessionKeepAliveWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VvApplication ?: return Result.success()
        val c = app.container
        // 作为兜底 Worker，同步续约 75 分钟精准保活闹钟，双保险防断链
        if (c.store.getSettings().autoEnabled) {
            c.scheduler.scheduleNextCasKeepAlive()
        }
        val casAccounts = c.store.listAccounts().filter {
            it.isLoggedIn && it.autoEnabled && it.authMode == AuthMode.CAS_WEB_ZERO_CONFLICT
        }
        if (casAccounts.isEmpty()) return Result.success()

        val now = System.currentTimeMillis()
        for (acc in casAccounts) {
            val health = c.engine.keepAliveCasAccount(acc.id)
            val isNetFlake = health is AccountHealthResult.Unhealthy && health.isNetwork
            if (!isNetFlake) {
                c.store.updateAccountHealth(acc.id, now, health.isHealthy, health.summary)
            }
        }
        return Result.success()
    }
}
