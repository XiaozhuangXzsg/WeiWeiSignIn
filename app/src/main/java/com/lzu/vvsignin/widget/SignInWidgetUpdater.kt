package com.lzu.vvsignin.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.RemoteViews
import com.lzu.vvsignin.MainActivity
import com.lzu.vvsignin.R
import com.lzu.vvsignin.VvApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 桌面小组件统一刷新与系统「一键添加到桌面」工具。
 */
object SignInWidgetUpdater {

    const val ACTION_WIDGET_MANUAL_SIGNIN = "com.lzu.vvsignin.ACTION_WIDGET_MANUAL_SIGNIN"

    fun refreshAllAsync(context: Context, isRunning: Boolean = false) {
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            refreshAll(appContext, isRunning)
        }
    }

    suspend fun refreshAll(context: Context, isRunning: Boolean = false) {
        val appContext = context.applicationContext
        val app = appContext as? VvApplication ?: return
        val manager = AppWidgetManager.getInstance(appContext)
        val ids1x1 = manager.getAppWidgetIds(ComponentName(appContext, SignInWidget1x1Provider::class.java))
        val ids2x1 = manager.getAppWidgetIds(ComponentName(appContext, SignInWidget2x1Provider::class.java))
        if (ids1x1.isEmpty() && ids2x1.isEmpty()) return

        val accounts = app.container.store.listAccounts()
        val settings = app.container.store.getSettings()
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val latestTodayStatus = app.container.historyStore.entries.value
            .firstOrNull { entry ->
                SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(entry.timestampMillis)) == today
            }?.status

        val state = WidgetStateCalculator.computeForAccounts(
            accounts = accounts,
            todayDate = today,
            scheduleTime = settings.formattedScheduleTime,
            isRunning = isRunning,
            latestTodayStatus = latestTodayStatus,
        )

        if (ids1x1.isNotEmpty()) {
            val views1x1 = build1x1Views(appContext, state)
            ids1x1.forEach { id -> manager.updateAppWidget(id, views1x1) }
        }
        if (ids2x1.isNotEmpty()) {
            val views2x1 = build2x1Views(appContext, state)
            ids2x1.forEach { id -> manager.updateAppWidget(id, views2x1) }
        }
    }

    /** 唤起系统「添加到桌面」弹窗（Android 8.0+ 支持；部分定制桌面不支持时返回 false 引导手动长按添加） */
    fun requestPinWidget(context: Context, is2x1: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val manager = AppWidgetManager.getInstance(context)
        if (!manager.isRequestPinAppWidgetSupported) return false
        val provider = ComponentName(
            context,
            if (is2x1) SignInWidget2x1Provider::class.java else SignInWidget1x1Provider::class.java,
        )
        return runCatching {
            manager.requestPinAppWidget(provider, null, null)
        }.getOrDefault(false)
    }

    private fun build1x1Views(context: Context, state: WidgetDisplayState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_signin_1x1)
        views.setTextViewText(R.id.widget_status_1x1, state.label1x1)
        views.setInt(R.id.widget_avatar_ring_1x1, "setBackgroundResource", ringDrawable(state.mode))
        views.setInt(R.id.widget_status_1x1, "setBackgroundResource", buttonDrawable(state.mode))

        val clickPending = if (state.click1x1TriggersSignIn) {
            signInPendingIntent(context, requestCode = 4101, providerClass = SignInWidget1x1Provider::class.java)
        } else {
            openAppPendingIntent(context, requestCode = 4102)
        }
        views.setOnClickPendingIntent(R.id.widget_root_1x1, clickPending)
        return views
    }

    private fun build2x1Views(context: Context, state: WidgetDisplayState): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_signin_2x1)
        views.setTextViewText(R.id.widget_title_2x1, state.title2x1)
        views.setTextViewText(R.id.widget_subtitle_2x1, state.subtitle2x1)
        views.setTextViewText(R.id.widget_action_btn_2x1, state.actionLabel2x1)
        views.setInt(R.id.widget_avatar_ring_2x1, "setBackgroundResource", ringDrawable(state.mode))
        views.setInt(R.id.widget_action_btn_2x1, "setBackgroundResource", buttonDrawable(state.mode))

        // 左侧头像与状态区：始终打开「薇薇签到」查看详情与日志
        views.setOnClickPendingIntent(R.id.widget_info_area_2x1, openAppPendingIntent(context, requestCode = 4201))

        // 右侧独立胶囊按钮：一键手动签到（未登录或需人工时直达 App）
        val actionPending = if (state.action2x1TriggersSignIn) {
            signInPendingIntent(context, requestCode = 4202, providerClass = SignInWidget2x1Provider::class.java)
        } else {
            openAppPendingIntent(context, requestCode = 4203)
        }
        views.setOnClickPendingIntent(R.id.widget_action_btn_2x1, actionPending)
        return views
    }

    private fun ringDrawable(mode: WidgetVisualMode): Int = when (mode) {
        WidgetVisualMode.SIGNED_TODAY -> R.drawable.bg_widget_ring_signed
        else -> R.drawable.bg_widget_ring_pending
    }

    private fun buttonDrawable(mode: WidgetVisualMode): Int = when (mode) {
        WidgetVisualMode.SIGNED_TODAY -> R.drawable.bg_widget_btn_signed
        WidgetVisualMode.NEED_ATTENTION -> R.drawable.bg_widget_btn_alert
        else -> R.drawable.bg_widget_btn_primary
    }

    private fun openAppPendingIntent(context: Context, requestCode: Int): PendingIntent {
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

    private fun signInPendingIntent(
        context: Context,
        requestCode: Int,
        providerClass: Class<*>,
    ): PendingIntent {
        val intent = Intent(context, providerClass).apply {
            action = ACTION_WIDGET_MANUAL_SIGNIN
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
