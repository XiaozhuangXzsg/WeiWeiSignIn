package com.lzu.vvsignin.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.lzu.vvsignin.MainActivity
import com.lzu.vvsignin.R
import com.lzu.vvsignin.data.storage.SignLogStatus

/**
 * 本地系统分级通知（全面兼容 Android 7.0 ~ 15 / API 24~35）：
 * - channel_runner: 21:05 执行期间的 3~15 秒短时前台服务通知，签完立刻撤销；
 * - channel_keepalive: 仅极端老机型手动开启常驻保活时使用，默认绝不出现；
 * - channel_signin_ok: 签到成功 / 已签通知；
 * - channel_signin_alert: 失败 / 风控 / 需重登强提醒通知（含一键跳转企业微信按钮）；
 * - channel_update: GitHub 新版本与开发者主动公告通知。
 */
class LocalNotifier(private val context: Context) {

    companion object {
        const val CHANNEL_RUNNER = "vv_runner_silent"
        const val CHANNEL_KEEPALIVE = "vv_keepalive_min"
        const val CHANNEL_OK = "vv_signin_ok"
        const val CHANNEL_ALERT = "vv_signin_alert"
        const val CHANNEL_UPDATE = "vv_update_notice"

        const val NOTIFY_ID_RUNNER = 1001
        const val NOTIFY_ID_KEEPALIVE = 1002
        private const val NOTIFY_ID_RESULT = 2001
        private const val NOTIFY_ID_UPDATE = 2002
        private const val WECOM_PACKAGE = "com.tencent.wework"
    }

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val runner = NotificationChannel(
            CHANNEL_RUNNER,
            "后台签到执行中（短时）",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "仅在每晚签到执行的数秒内短暂显示，结束后自动消失"
            setShowBadge(false)
        }

        val keepAlive = NotificationChannel(
            CHANNEL_KEEPALIVE,
            "老机型常驻守护（默认关闭）",
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = "仅在手动开启极端防杀常驻开关时显示，最低打扰"
            setShowBadge(false)
        }

        val ok = NotificationChannel(
            CHANNEL_OK,
            "晚点名签到结果",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "每天自动晚点名签到成功或已签状态通知"
        }

        val alert = NotificationChannel(
            CHANNEL_ALERT,
            "签到异常与人工介入提醒",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "遇到风控验证、CAS 会话过期或多次失败时的强提醒"
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        val update = NotificationChannel(
            CHANNEL_UPDATE,
            "版本更新与开发者公告",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "薇薇签到新版本或兰大数学院 zza 主动推送公告"
        }

        nm.createNotificationChannels(listOf(runner, keepAlive, ok, alert, update))
    }

    fun buildRunningNotification(triggerLabel: String): Notification {
        ensureChannels()
        return NotificationCompat.Builder(context, CHANNEL_RUNNER)
            .setSmallIcon(R.drawable.ic_stat_signin)
            .setContentTitle("薇薇签到正在执行晚点名")
            .setContentText("触发来源：$triggerLabel，完成后自动退出释放内存")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    fun buildKeepAliveNotification(nextTriggerText: String): Notification {
        ensureChannels()
        val openAppPending = createOpenAppPendingIntent(105)
        return NotificationCompat.Builder(context, CHANNEL_KEEPALIVE)
            .setSmallIcon(R.drawable.ic_stat_signin)
            .setContentTitle("薇薇签到 · 晚点名守护中")
            .setContentText("下次自动打卡：$nextTriggerText")
            .setContentIntent(openAppPending)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    fun notifyResult(
        status: SignLogStatus,
        title: String,
        content: String,
    ) {
        if (!canPostNotification()) return
        ensureChannels()

        val isAlert = status == SignLogStatus.FAILED ||
            status == SignLogStatus.MANUAL_REQUIRED ||
            status == SignLogStatus.NEED_SMS ||
            status == SignLogStatus.NEED_CAS_RELOGIN

        val channelId = if (isAlert) CHANNEL_ALERT else CHANNEL_OK
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_signin)
            .setContentTitle(title)
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setContentIntent(createOpenAppPendingIntent(101))
            .setAutoCancel(true)
            .setPriority(if (isAlert) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (status == SignLogStatus.MANUAL_REQUIRED || status == SignLogStatus.FAILED) {
            val wecomLaunch = context.packageManager.getLaunchIntentForPackage(WECOM_PACKAGE)
            if (wecomLaunch != null) {
                wecomLaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val wecomPending = PendingIntent.getActivity(
                    context,
                    102,
                    wecomLaunch,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                builder.addAction(0, "打开企业微信", wecomPending)
            }
        }

        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFY_ID_RESULT, builder.build())
        }
    }

    fun notifyUpdateOrAnnouncement(title: String, content: String) {
        if (!canPostNotification()) return
        ensureChannels()
        val builder = NotificationCompat.Builder(context, CHANNEL_UPDATE)
            .setSmallIcon(R.drawable.ic_stat_signin)
            .setContentTitle(title)
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setContentIntent(createOpenAppPendingIntent(103))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFY_ID_UPDATE, builder.build())
        }
    }

    private fun canPostNotification(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    private fun createOpenAppPendingIntent(requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
