package com.lzu.vvsignin.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.lzu.vvsignin.scheduler.AlarmScheduler
import com.lzu.vvsignin.scheduler.SignInRunnerService
import com.lzu.vvsignin.scheduler.startForegroundCompat

abstract class BaseSignInWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        SignInWidgetUpdater.refreshAllAsync(context)
    }

    override fun onEnabled(context: Context) {
        SignInWidgetUpdater.refreshAllAsync(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == SignInWidgetUpdater.ACTION_WIDGET_MANUAL_SIGNIN) {
            Toast.makeText(context.applicationContext, "薇薇签到：正在后台执行一键签到…", Toast.LENGTH_SHORT).show()
            SignInWidgetUpdater.refreshAllAsync(context, isRunning = true)

            // 复用短时前台执行服务突破 BroadcastReceiver 10s 限制，执行完即自动释放内存并刷新小组件
            val serviceIntent = Intent(context, SignInRunnerService::class.java).apply {
                putExtra(AlarmScheduler.EXTRA_TRIGGER_KIND, "桌面小组件")
                putExtra(AlarmScheduler.EXTRA_RETRY_ATTEMPT, 0)
                putExtra(SignInRunnerService.EXTRA_IS_FALLBACK, false)
                putExtra(SignInRunnerService.EXTRA_FORCE_NOTIFY, true)
            }
            startForegroundCompat(context, serviceIntent)
        }
    }
}

/** 1×1 极简单格桌面小组件 */
class SignInWidget1x1Provider : BaseSignInWidgetProvider()

/** 高 1 宽 2（2×1）桌面小组件（带独立一键手动签到按钮） */
class SignInWidget2x1Provider : BaseSignInWidgetProvider()
