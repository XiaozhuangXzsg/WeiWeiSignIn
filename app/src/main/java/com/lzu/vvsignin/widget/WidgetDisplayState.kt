package com.lzu.vvsignin.widget

import com.lzu.vvsignin.data.storage.AuthSession
import com.lzu.vvsignin.data.storage.SignLogStatus

enum class WidgetVisualMode {
    SIGNED_TODAY,
    PENDING,
    RUNNING,
    NOT_LOGGED_IN,
    NEED_ATTENTION,
}

data class WidgetDisplayState(
    val mode: WidgetVisualMode,
    val label1x1: String,
    val title2x1: String,
    val subtitle2x1: String,
    val actionLabel2x1: String,
    /** 1×1 智能单热区：true = 点击直接后台一键签到；false = 点击打开 App */
    val click1x1TriggersSignIn: Boolean,
    /** 高1宽2右侧按钮：true = 点击直接后台一键签到；false = 点击打开 App */
    val action2x1TriggersSignIn: Boolean,
)

/**
 * 纯函数计算 1×1 与高 1 宽 2 桌面小组件显示状态与点击动作（兼容单账号与多账号汇总）。
 */
object WidgetStateCalculator {

    fun computeForAccounts(
        accounts: List<AuthSession>,
        todayDate: String,
        scheduleTime: String,
        isRunning: Boolean,
        latestTodayStatus: SignLogStatus?,
    ): WidgetDisplayState {
        if (accounts.isEmpty()) {
            return compute(false, "", "", todayDate, scheduleTime, isRunning, latestTodayStatus)
        }
        if (accounts.size == 1) {
            val acc = accounts.first()
            return compute(
                isLoggedIn = acc.isLoggedIn,
                lastSuccessDate = acc.lastSuccessDate,
                lastSuccessTime = acc.lastSuccessTime,
                todayDate = todayDate,
                scheduleTime = scheduleTime,
                isRunning = isRunning,
                latestTodayStatus = latestTodayStatus,
            )
        }

        if (isRunning) {
            return WidgetDisplayState(
                mode = WidgetVisualMode.RUNNING,
                label1x1 = "签到中…",
                title2x1 = "多账号签到中…",
                subtitle2x1 = "共 ${accounts.size} 个隔离账号",
                actionLabel2x1 = "签到中…",
                click1x1TriggersSignIn = false,
                action2x1TriggersSignIn = false,
            )
        }

        val activeList = accounts.filter { it.autoEnabled }.ifEmpty { accounts }
        val total = activeList.size
        val signedCount = activeList.count { it.lastSuccessDate == todayDate }
        val unhealthyCount = activeList.count { it.lastHealthCheckAt > 0L && !it.lastHealthOk }

        return when {
            signedCount >= total -> WidgetDisplayState(
                mode = WidgetVisualMode.SIGNED_TODAY,
                label1x1 = "$signedCount/$total ✓",
                title2x1 = "全部已签 $signedCount/$total ✓",
                subtitle2x1 = "明日 $scheduleTime 自动打卡",
                actionLabel2x1 = "已签到 ✓",
                click1x1TriggersSignIn = false,
                action2x1TriggersSignIn = true,
            )

            unhealthyCount > 0 && signedCount == 0 -> WidgetDisplayState(
                mode = WidgetVisualMode.NEED_ATTENTION,
                label1x1 = "需处理",
                title2x1 = "$unhealthyCount 个账号需处理",
                subtitle2x1 = "已签 $signedCount/$total · 点击查看",
                actionLabel2x1 = "去处理",
                click1x1TriggersSignIn = false,
                action2x1TriggersSignIn = false,
            )

            else -> WidgetDisplayState(
                mode = WidgetVisualMode.PENDING,
                label1x1 = "待签 ${total - signedCount}/$total",
                title2x1 = "已签 $signedCount/$total",
                subtitle2x1 = "$scheduleTime 串行打卡",
                actionLabel2x1 = "一键签到",
                click1x1TriggersSignIn = true,
                action2x1TriggersSignIn = true,
            )
        }
    }

    fun compute(
        isLoggedIn: Boolean,
        lastSuccessDate: String,
        lastSuccessTime: String,
        todayDate: String,
        scheduleTime: String,
        isRunning: Boolean,
        latestTodayStatus: SignLogStatus?,
    ): WidgetDisplayState {
        if (!isLoggedIn) {
            return WidgetDisplayState(
                mode = WidgetVisualMode.NOT_LOGGED_IN,
                label1x1 = "去登录",
                title2x1 = "尚未登录",
                subtitle2x1 = "点此授权零冲突 CAS",
                actionLabel2x1 = "去登录",
                click1x1TriggersSignIn = false,
                action2x1TriggersSignIn = false,
            )
        }

        if (isRunning) {
            return WidgetDisplayState(
                mode = WidgetVisualMode.RUNNING,
                label1x1 = "签到中…",
                title2x1 = "正在签到…",
                subtitle2x1 = "后台连通辅导猫",
                actionLabel2x1 = "签到中…",
                click1x1TriggersSignIn = false,
                action2x1TriggersSignIn = false,
            )
        }

        if (lastSuccessDate == todayDate) {
            val timeTip = if (lastSuccessTime.isNotBlank()) "已签 $lastSuccessTime" else "今日已完成"
            return WidgetDisplayState(
                mode = WidgetVisualMode.SIGNED_TODAY,
                label1x1 = "已签到 ✓",
                title2x1 = "今日已签 ✓",
                subtitle2x1 = timeTip,
                actionLabel2x1 = "已签到 ✓",
                click1x1TriggersSignIn = false,
                action2x1TriggersSignIn = true,
            )
        }

        val needAttention = latestTodayStatus == SignLogStatus.MANUAL_REQUIRED ||
            latestTodayStatus == SignLogStatus.NEED_SMS ||
            latestTodayStatus == SignLogStatus.NEED_CAS_RELOGIN

        if (needAttention) {
            val sub = when (latestTodayStatus) {
                SignLogStatus.NEED_CAS_RELOGIN -> "CAS 过期需补登"
                SignLogStatus.NEED_SMS -> "需输入短信验证码"
                else -> "需前往企业微信处理"
            }
            return WidgetDisplayState(
                mode = WidgetVisualMode.NEED_ATTENTION,
                label1x1 = "需处理",
                title2x1 = "今日待处理",
                subtitle2x1 = sub,
                actionLabel2x1 = "去处理",
                click1x1TriggersSignIn = false,
                action2x1TriggersSignIn = false,
            )
        }

        return WidgetDisplayState(
            mode = WidgetVisualMode.PENDING,
            label1x1 = "点我签到",
            title2x1 = "今日未签",
            subtitle2x1 = "$scheduleTime 自动打卡",
            actionLabel2x1 = "一键签到",
            click1x1TriggersSignIn = true,
            action2x1TriggersSignIn = true,
        )
    }
}
