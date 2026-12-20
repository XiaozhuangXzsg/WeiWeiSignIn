package com.lzu.vvsignin.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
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
        const val EXTRA_TRIGGER_KIND = "trigger_kind"
        const val EXTRA_RETRY_ATTEMPT = "retry_attempt"

        private const val REQ_PRIMARY = 3001
        private const val REQ_FALLBACK = 3002
        private const val REQ_RETRY = 3003
        private const val REQ_SHOW_APP = 3009

        private const val WORK_UNIQUE_FALLBACK = "weiwei_daily_fallback_work"
        private const val FALLBACK_OFFSET_MINUTES = 15
        private const val WORK_FALLBACK_OFFSET_MINUTES = 17
        val RETRY_DELAY_MINUTES = intArrayOf(3, 6, 10)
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

    fun cancelAll() {
        alarmManager.cancel(buildAlarmPendingIntent(ACTION_PRIMARY, REQ_PRIMARY, "定时闹钟", 0))
        alarmManager.cancel(buildAlarmPendingIntent(ACTION_FALLBACK, REQ_FALLBACK, "兜底闹钟", 0))
        alarmManager.cancel(buildAlarmPendingIntent(ACTION_RETRY, REQ_RETRY, "失败重试", 1))
        WorkManager.getInstance(context).cancelUniqueWork(WORK_UNIQUE_FALLBACK)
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
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowMillis + 5_000L) {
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
