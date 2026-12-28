package com.lzu.vvsignin.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.lzu.vvsignin.MainActivity
import com.lzu.vvsignin.data.storage.AppSettings
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 三层极低功耗系统级调度器（平时 0 常驻进程 / 0 占用）：
 * 1) AlarmManager.setAlarmClock 主闹钟（默认 21:05，内核 RTC 唤醒，划掉多任务仍生效）；
 * 2) AlarmManager 次级兜底闹钟（+15 分钟，已签零请求秒退）；
 * 3) WorkManager SQLite 持久化兜底巡检（+17 分钟，抗强清理与重启）。
 */
class AlarmScheduler(private val context: Context) {

    companion object {
        const val ACTION_PRIMARY = "com.lzu.vvsignin.ACTION_SIGNIN_PRIMARY"
        const val ACTION_FALLBACK = "com.lzu.vvsignin.ACTION_SIGNIN_FALLBACK"
        const val ACTION_RETRY = "com.lzu.vvsignin.ACTION_SIGNIN_RETRY"
        const val ACTION_UPCOMING = "com.lzu.vvsignin.ACTION_SIGNIN_UPCOMING"
        const val ACTION_CAS_KEEPALIVE = "com.lzu.vvsignin.ACTION_CAS_KEEPALIVE"
        const val EXTRA_TRIGGER_KIND = "trigger_kind"
        const val EXTRA_RETRY_ATTEMPT = "retry_attempt"

        private const val REQ_PRIMARY = 3001
        private const val REQ_FALLBACK = 3002
        private const val REQ_RETRY = 3003
        private const val REQ_CAS_KEEPALIVE = 3004
        private const val REQ_UPCOMING = 3005
        private const val REQ_SHOW_APP = 3009
        const val CAS_KEEPALIVE_INTERVAL_MINUTES = 55L
        const val UPCOMING_OFFSET_MS = 90_000L

        private const val WORK_UNIQUE_FALLBACK = "weiwei_daily_fallback_work"
        private const val WORK_UNIQUE_UPCOMING = "weiwei_upcoming_window_work"
        private const val WORK_UNIQUE_DAILY_MAINT = "weiwei_daily_maintenance_work"
        private const val WORK_UNIQUE_SESSION_KEEPALIVE = "weiwei_cas_session_keepalive_work"
        private const val FALLBACK_OFFSET_MINUTES = 15
        private const val WORK_FALLBACK_OFFSET_MINUTES = 17
        val RETRY_DELAY_MINUTES = intArrayOf(3, 6, 10)

        /** 发现今日晚点名未到时段（如 21:30 开签）时，计算自动顺延到开签后 90 秒的精准补签时刻 */
        fun computeUpcomingTriggerAtMillis(beginAtMillis: Long, nowMillis: Long): Long? {
            if (beginAtMillis <= nowMillis) return null
            // 仅顺延 6 小时以内的当日待签时段，避免异常数据误排
            if (beginAtMillis - nowMillis > 6L * 3600_000L) return null
            return beginAtMillis + UPCOMING_OFFSET_MS
        }

        /** 纯函数计算距离下一次自动打卡的剩余毫秒数（纯 JVM 可单测） */
        fun computeCountdownMillis(hour: Int, minute: Int, nowMillis: Long): Long {
            val target = nextOccurrenceMillisStatic(hour, minute, nowMillis)
            return (target - nowMillis).coerceAtLeast(0L)
        }

        /** 将剩余毫秒数格式化为直观倒计时文本（如 02小时 15分 08秒） */
        fun formatCountdown(remainingMillis: Long): String {
            val totalSeconds = (remainingMillis / 1000L).coerceAtLeast(0L)
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return "%02d小时 %02d分 %02d秒".format(hours, minutes, seconds)
        }

        private fun nextOccurrenceMillisStatic(hour: Int, minute: Int, nowMillis: Long): Long {
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMillis
                set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
                set(Calendar.MINUTE, minute.coerceIn(0, 59))
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (cal.timeInMillis <= nowMillis + 1_000L) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
            return cal.timeInMillis
        }
    }

    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    fun canScheduleExact(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()

    fun scheduleDaily(settings: AppSettings) {
        if (!settings.autoEnabled) {
            cancelAll()
            return
        }
        val now = System.currentTimeMillis()
        val jitterMs = if (settings.randomJitterSeconds > 0) {
            Random.nextLong(0L, settings.randomJitterSeconds * 1000L + 1L)
        } else {
            0L
        }

        val baseNext = nextOccurrenceMillis(settings.scheduleHour, settings.scheduleMinute, now)
        val primaryAt = baseNext + jitterMs
        scheduleExact(
            triggerAtMillis = primaryAt,
            pendingIntent = buildAlarmPendingIntent(ACTION_PRIMARY, REQ_PRIMARY, "定时闹钟", 0),
        )

        val fallbackBase = Calendar.getInstance().apply {
            timeInMillis = baseNext
            add(Calendar.MINUTE, FALLBACK_OFFSET_MINUTES)
        }.timeInMillis
        val fallbackAt = if (fallbackBase <= now + 5_000L) fallbackBase + 86_400_000L else fallbackBase
        scheduleExact(
            triggerAtMillis = fallbackAt,
            pendingIntent = buildAlarmPendingIntent(ACTION_FALLBACK, REQ_FALLBACK, "兜底闹钟", 0),
        )

        // 第 2 层：WorkManager SQLite 持久化兜底巡检
        val workTarget = Calendar.getInstance().apply {
            timeInMillis = baseNext
            add(Calendar.MINUTE, WORK_FALLBACK_OFFSET_MINUTES)
        }.timeInMillis
        val workDelayMs = (if (workTarget <= now + 10_000L) workTarget + 86_400_000L else workTarget) - now
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val workRequest = OneTimeWorkRequestBuilder<FallbackCheckWorker>()
            .setInitialDelay(workDelayMs.coerceAtLeast(10_000L), TimeUnit.MILLISECONDS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_UNIQUE_FALLBACK,
            ExistingWorkPolicy.REPLACE,
            workRequest,
        )

        // 可选老机型极端常驻模式（默认关闭 = 0 占用）
        syncKeepAliveService(settings)
        ensureDailyMaintenanceScheduled()
    }

    /**
     * 注册每天一次的极低功耗后台维护任务（WorkManager PeriodicWork，联网时由系统合并调度）：
     * 1) 静默检查 GitHub 新版本与开发者公告，有更新立即推送；
     * 2) 静默检测账号会话健康状态，若失效提前告警。
     */
    fun ensureDailyMaintenanceScheduled() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<DailyMaintenanceWorker>(24, TimeUnit.HOURS, 2, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_UNIQUE_DAILY_MAINT,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )

        // 每 45 分钟 WorkManager 兜底保活（防进程强杀后链式闹钟丢失）
        val keepAliveReq = PeriodicWorkRequestBuilder<SessionKeepAliveWorker>(45, TimeUnit.MINUTES, 15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_UNIQUE_SESSION_KEEPALIVE,
            ExistingPeriodicWorkPolicy.UPDATE,
            keepAliveReq,
        )

        // 主保活：75 分钟 AlarmManager.setExactAndAllowWhileIdle 精准唤醒（无闹钟图标，彻底绕开 ColorOS JobScheduler 3~5h 延迟）
        scheduleNextCasKeepAlive()
    }

    /**
     * 预约下一次 75 分钟精准轻量 CAS 双保活闹钟（无状态栏闹钟图标，Doze 白名单下夜间亦可准点唤醒，
     * 把 SSO 续命稳稳压在兰大 CAS 2 小时空闲超时窗口以内）。
     */
    fun scheduleNextCasKeepAlive(delayMinutes: Long = CAS_KEEPALIVE_INTERVAL_MINUTES) {
        val triggerAt = System.currentTimeMillis() + delayMinutes.coerceAtLeast(15L) * 60_000L
        val pi = buildAlarmPendingIntent(ACTION_CAS_KEEPALIVE, REQ_CAS_KEEPALIVE, "CAS精准保活", 0)
        if (canScheduleExact()) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    fun cancelCasKeepAlive() {
        alarmManager.cancel(buildAlarmPendingIntent(ACTION_CAS_KEEPALIVE, REQ_CAS_KEEPALIVE, "CAS精准保活", 0))
    }

    fun syncKeepAliveService(settings: AppSettings) {
        val intent = Intent(context, KeepAliveService::class.java)
        if (settings.autoEnabled && settings.extremeKeepAlive) {
            intent.putExtra(KeepAliveService.EXTRA_NEXT_TEXT, formatNextTriggerLabel(settings))
            startForegroundCompat(context, intent)
        } else {
            runCatching { context.stopService(intent) }
        }
    }

    fun scheduleRetry(nextAttempt: Int): Boolean {
        if (nextAttempt <= 0 || nextAttempt > RETRY_DELAY_MINUTES.size) return false
        val delayMin = RETRY_DELAY_MINUTES[nextAttempt - 1]
        val triggerAt = System.currentTimeMillis() + delayMin * 60_000L
        scheduleExact(
            triggerAtMillis = triggerAt,
            pendingIntent = buildAlarmPendingIntent(
                action = ACTION_RETRY,
                requestCode = REQ_RETRY,
                triggerKind = "失败重试 #$nextAttempt",
                retryAttempt = nextAttempt,
            ),
        )
        return true
    }

    fun scheduleUpcomingWindow(beginAtMillis: Long): Boolean {
        val now = System.currentTimeMillis()
        val triggerAt = computeUpcomingTriggerAtMillis(beginAtMillis, now) ?: return false
        scheduleExact(
            triggerAtMillis = triggerAt,
            pendingIntent = buildAlarmPendingIntent(
                action = ACTION_UPCOMING,
                requestCode = REQ_UPCOMING,
                triggerKind = "开签时段顺延补签",
                retryAttempt = 0,
            ),
        )
        val delayMs = (triggerAt - now + 120_000L).coerceAtLeast(30_000L)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val workRequest = OneTimeWorkRequestBuilder<FallbackCheckWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_UNIQUE_UPCOMING,
            ExistingWorkPolicy.REPLACE,
            workRequest,
        )
        return true
    }

    fun cancelAll() {
        alarmManager.cancel(buildAlarmPendingIntent(ACTION_PRIMARY, REQ_PRIMARY, "定时闹钟", 0))
        alarmManager.cancel(buildAlarmPendingIntent(ACTION_FALLBACK, REQ_FALLBACK, "兜底闹钟", 0))
        alarmManager.cancel(buildAlarmPendingIntent(ACTION_RETRY, REQ_RETRY, "失败重试", 1))
        alarmManager.cancel(buildAlarmPendingIntent(ACTION_UPCOMING, REQ_UPCOMING, "开签时段顺延补签", 0))
        cancelCasKeepAlive()
        WorkManager.getInstance(context).cancelUniqueWork(WORK_UNIQUE_FALLBACK)
        WorkManager.getInstance(context).cancelUniqueWork(WORK_UNIQUE_UPCOMING)
        runCatching { context.stopService(Intent(context, KeepAliveService::class.java)) }
    }

    fun formatNextTriggerLabel(settings: AppSettings): String {
        if (!settings.autoEnabled) return "已暂停自动打卡"
        val now = System.currentTimeMillis()
        val next = nextOccurrenceMillis(settings.scheduleHour, settings.scheduleMinute, now)
        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))
        val targetDay = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(next))
        val prefix = if (todayStr == targetDay) "今晚" else "明日"
        val jitterHint = if (settings.randomJitterSeconds > 0) "（+${settings.randomJitterSeconds}s内随机）" else ""
        return "$prefix ${settings.formattedScheduleTime}$jitterHint"
    }

    private fun scheduleExact(triggerAtMillis: Long, pendingIntent: PendingIntent) {
        if (canScheduleExact()) {
            val showIntent = PendingIntent.getActivity(
                context,
                REQ_SHOW_APP,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent),
                pendingIntent,
            )
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
        }
    }

    private fun buildAlarmPendingIntent(
        action: String,
        requestCode: Int,
        triggerKind: String,
        retryAttempt: Int,
    ): PendingIntent {
        val intent = Intent(context, SignInAlarmReceiver::class.java).apply {
            this.action = action
            putExtra(EXTRA_TRIGGER_KIND, triggerKind)
            putExtra(EXTRA_RETRY_ATTEMPT, retryAttempt)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun nextOccurrenceMillis(hour: Int, minute: Int, nowMillis: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        // 与前端倒计时保持完全一致的 1 秒边界，避免到点前 2~5 秒同步调度时误跳至次日
        if (cal.timeInMillis <= nowMillis + 1_000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }
}

fun startForegroundCompat(context: Context, intent: Intent) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent)
    } else {
        context.startService(intent)
    }
}
