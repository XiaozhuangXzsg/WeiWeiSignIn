package com.lzu.vvsignin.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 接收 AlarmManager 定时唤醒广播，兼容 Android 7.0 ~ 15 拉起短时服务执行晚点名。
 */
class SignInAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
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
}
