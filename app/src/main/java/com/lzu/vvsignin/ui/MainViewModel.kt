package com.lzu.vvsignin.ui

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lzu.vvsignin.VvApplication
import com.lzu.vvsignin.data.network.model.FdmTask
import com.lzu.vvsignin.data.network.model.GatewayLoginResult
import com.lzu.vvsignin.data.storage.AppSettings
import com.lzu.vvsignin.data.storage.AuthMode
import com.lzu.vvsignin.data.storage.AuthSession
import com.lzu.vvsignin.data.storage.SignHistoryEntry
import com.lzu.vvsignin.data.storage.WebhookType
import com.lzu.vvsignin.domain.SignRunOutcome
import com.lzu.vvsignin.update.UpdateCheckResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class MainUiState(
    val isLoggingIn: Boolean = false,
    val loginError: String = "",
    val pendingUsername: String = "",
    val pendingPassword: String = "",
    val pendingAppOs: Int = 1,
    val smsSessionId: String? = null,
    val smsCountdownSec: Int = 0,
    val isRunningAction: Boolean = false,
    val isTestingWebhook: Boolean = false,
    val isCheckingUpdate: Boolean = false,
    val availableUpdate: UpdateCheckResult? = null,
    val downloadProgress: Int? = null,
    val activeBannerNotice: Pair<String, String>? = null,
    val todayTasks: List<FdmTask> = emptyList(),
    val todayTasksHint: String = "点击下方按钮检测今日晚点名状态",
    val photos: List<File> = emptyList(),
    val snackbarMessage: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val c = (application as VvApplication).container

    val session: StateFlow<AuthSession> = c.store.sessionFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AuthSession(),
    )

    val settings: StateFlow<AppSettings> = c.store.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AppSettings(),
    )

    val history: StateFlow<List<SignHistoryEntry>> = c.historyStore.entries

    private val _uiState = MutableStateFlow(MainUiState(photos = c.photoLibrary.list()))
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var smsTimerJob: Job? = null

    init {
        // 应用打开时做一次带 12 小时冷却的静默检查更新与开发者公告拉取
        viewModelScope.launch {
            val s = c.store.getSettings()
            val now = System.currentTimeMillis()
            if (now - s.lastUpdateCheckAt >= 12L * 3600_000L) {
                checkForUpdates(silent = true)
            }
        }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun acceptDisclaimer() {
        viewModelScope.launch {
            c.store.updateSettings { it.copy(disclaimerAccepted = true) }
        }
    }

    fun nextTriggerLabel(curSettings: AppSettings): String =
        c.scheduler.formatNextTriggerLabel(curSettings)

    /** 零冲突 CAS 网页授权成功回调（100% 不碰兰大 App 网关） */
    fun completeCasWebLogin(modAuthCas: String, casTgc: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoggingIn = true, loginError = "") }
            c.fdmApi.clearSession()
            c.fdmApi.restoreModAuthCas(modAuthCas)
            val stuName = c.fdmApi.fetchStudentName()
            val prev = c.store.getSession()
            c.store.saveSession(
                AuthSession(
                    authMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
                    username = prev.username,
                    password = "",
                    deviceId = prev.deviceId.ifBlank { c.store.ensureDeviceId() },
                    loginToken = "",
                    gatewayToken = "",
                    studentName = stuName.ifBlank { prev.studentName },
                    fdmModAuthCas = modAuthCas,
                    casTgc = casTgc.ifBlank { prev.casTgc },
                    gatewayAppOs = prev.gatewayAppOs,
                ),
            )
            val curSettings = c.store.getSettings()
            if (curSettings.autoEnabled) {
                c.scheduler.scheduleDaily(curSettings)
            }
            _uiState.update {
                it.copy(
                    isLoggingIn = false,
                    loginError = "",
                    snackbarMessage = "零冲突 CAS 授权成功（不顶兰大 App），已开启每晚 ${curSettings.formattedScheduleTime} 自动打卡",
                )
            }
            refreshTodayTasks()
        }
    }

    /** 备用模式：兰大官方网关账密登录（可选 app_os=1 尝试与安卓兰大 App 错开槽位） */
    fun loginGateway(username: String, password: String, appOs: Int) {
        val user = username.trim()
        if (user.isBlank() || password.isBlank()) {
            _uiState.update { it.copy(loginError = "请输入校园卡号和密码") }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoggingIn = true,
                    loginError = "",
                    pendingUsername = user,
                    pendingPassword = password,
                    pendingAppOs = appOs,
                )
            }
            val devId = c.store.ensureDeviceId()
            when (val res = c.gatewayApi.loginV2(user, password, devId, appOs = appOs)) {
                is GatewayLoginResult.Success -> {
                    completeGatewayLogin(user, password, devId, appOs, res.loginToken, res.gatewayToken)
                }
                is GatewayLoginResult.NeedSms -> {
                    _uiState.update {
                        it.copy(
                            isLoggingIn = false,
                            smsSessionId = res.sessionId,
                            loginError = "",
                            snackbarMessage = "新设备首次登录需输入官方短信验证码",
                        )
                    }
                    sendSmsCodeInternal(devId, res.sessionId)
                }
                is GatewayLoginResult.Failure -> {
                    _uiState.update { it.copy(isLoggingIn = false, loginError = res.message) }
                }
            }
        }
    }

    fun resendSmsCode() {
        val sid = _uiState.value.smsSessionId ?: return
        if (_uiState.value.smsCountdownSec > 0) return
        viewModelScope.launch {
            val devId = c.store.ensureDeviceId()
            sendSmsCodeInternal(devId, sid)
        }
    }

    private suspend fun sendSmsCodeInternal(deviceId: String, sessionId: String) {
        c.gatewayApi.sendPhoneCaptcha(deviceId, sessionId)
            .onSuccess { msg ->
                startSmsCountdown()
                _uiState.update { it.copy(snackbarMessage = msg) }
            }
            .onFailure { err ->
                _uiState.update { it.copy(loginError = err.message ?: "短信发送失败") }
            }
    }

    private fun startSmsCountdown() {
        smsTimerJob?.cancel()
        smsTimerJob = viewModelScope.launch {
            for (sec in 60 downTo 0) {
                _uiState.update { it.copy(smsCountdownSec = sec) }
                if (sec > 0) delay(1_000L)
            }
        }
    }

    fun verifySmsCode(captcha: String) {
        val sid = _uiState.value.smsSessionId ?: return
        val code = captcha.trim()
        if (code.length < 4) {
            _uiState.update { it.copy(loginError = "请输入收到的短信验证码") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoggingIn = true, loginError = "") }
            val devId = c.store.ensureDeviceId()
            when (val res = c.gatewayApi.verifyPhoneCaptcha(devId, sid, code)) {
                is GatewayLoginResult.Success -> {
                    val state = _uiState.value
                    completeGatewayLogin(
                        state.pendingUsername,
                        state.pendingPassword,
                        devId,
                        state.pendingAppOs,
                        res.loginToken,
                        res.gatewayToken,
                    )
                }
                is GatewayLoginResult.Failure -> {
                    _uiState.update { it.copy(isLoggingIn = false, loginError = res.message) }
                }
                is GatewayLoginResult.NeedSms -> {
                    _uiState.update { it.copy(isLoggingIn = false, loginError = res.message) }
                }
            }
        }
    }

    fun cancelSmsStep() {
        smsTimerJob?.cancel()
        _uiState.update { it.copy(smsSessionId = null, smsCountdownSec = 0, loginError = "") }
    }

    private suspend fun completeGatewayLogin(
        username: String,
        password: String,
        deviceId: String,
        appOs: Int,
        loginToken: String,
        gatewayToken: String,
    ) {
        val stuName = c.gatewayApi.fetchStudentName(loginToken, gatewayToken)
        c.fdmApi.clearSession()
        val initialMod = runCatching { c.fdmApi.fdmLogin(loginToken, gatewayToken, c.gatewayApi) }.getOrDefault("")
        c.store.saveSession(
            AuthSession(
                authMode = AuthMode.LZU_GATEWAY,
                username = username,
                password = password,
                deviceId = deviceId,
                loginToken = loginToken,
                gatewayToken = gatewayToken,
                studentName = stuName,
                fdmModAuthCas = initialMod,
                gatewayAppOs = appOs,
            ),
        )
        val curSettings = c.store.getSettings()
        if (curSettings.autoEnabled) {
            c.scheduler.scheduleDaily(curSettings)
        }
        smsTimerJob?.cancel()
        _uiState.update {
            it.copy(
                isLoggingIn = false,
                smsSessionId = null,
                smsCountdownSec = 0,
                pendingPassword = "",
                loginError = "",
                snackbarMessage = "网关登录成功，已自动开启每晚 ${curSettings.formattedScheduleTime} 静默打卡",
            )
        }
        refreshTodayTasks()
    }

    fun refreshTodayTasks() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningAction = true) }
            c.engine.fetchTodayTasks().onSuccess { list ->
                val hint = if (list.isEmpty()) "今日暂无晚点名查寝任务" else "共发现 ${list.size} 条今日查寝任务"
                _uiState.update { it.copy(isRunningAction = false, todayTasks = list, todayTasksHint = hint) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isRunningAction = false,
                        todayTasksHint = "刷新失败：${err.message ?: "请检查网络或重新授权"}",
                    )
                }
            }
        }
    }

    fun runManualSignIn() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningAction = true) }
            val outcome = c.engine.runSignIn("手动触发")
            val curSettings = c.store.getSettings()
            c.localNotifier.notifyResult(outcome.status, outcome.title, outcome.summary)
            if (outcome is SignRunOutcome.Success || outcome is SignRunOutcome.ManualRequired) {
                c.remoteNotifier.sendIfConfigured(curSettings, outcome.title, outcome.summary, outcome.status)
            }
            val tasks = c.engine.fetchTodayTasks().getOrElse { _uiState.value.todayTasks }
            _uiState.update {
                it.copy(
                    isRunningAction = false,
                    todayTasks = tasks,
                    todayTasksHint = outcome.summary,
                    snackbarMessage = "${outcome.title}：${outcome.summary}",
                )
            }
        }
    }

    fun checkForUpdates(silent: Boolean) {
        viewModelScope.launch {
            if (!silent) _uiState.update { it.copy(isCheckingUpdate = true) }
            val res = c.updateManager.checkForUpdates()
            val curSettings = c.store.getSettings()
            res.onSuccess { info ->
                c.store.updateSettings { it.copy(lastUpdateCheckAt = System.currentTimeMillis()) }
                val newNotice = if (
                    info.noticeId.isNotBlank() &&
                    info.noticeId != curSettings.lastSeenNoticeId &&
                    info.noticeBody.isNotBlank()
                ) {
                    (info.noticeTitle.ifBlank { "开发者公告" }) to info.noticeBody
                } else null

                _uiState.update { state ->
                    state.copy(
                        isCheckingUpdate = false,
                        availableUpdate = if (info.hasUpdate) info else state.availableUpdate,
                        activeBannerNotice = newNotice ?: state.activeBannerNotice,
                        snackbarMessage = when {
                            !silent && info.hasUpdate -> "发现新版本 v${info.latestVersion}"
                            !silent -> "当前已是最新版本 v${info.latestVersion}"
                            else -> state.snackbarMessage
                        },
                    )
                }
                if (newNotice != null) {
                    c.store.updateSettings { it.copy(lastSeenNoticeId = info.noticeId) }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isCheckingUpdate = false,
                        snackbarMessage = if (!silent) "检查更新失败：${err.message}" else it.snackbarMessage,
                    )
                }
            }
        }
    }

    fun dismissUpdateDialog() {
        _uiState.update { it.copy(availableUpdate = null, downloadProgress = null) }
    }

    fun dismissBannerNotice() {
        _uiState.update { it.copy(activeBannerNotice = null) }
    }

    fun downloadAndInstallUpdate(context: Context) {
        val update = _uiState.value.availableUpdate ?: return
        if (update.apkUrl.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(downloadProgress = 0) }
            val res = c.updateManager.downloadApk(context, update.apkUrl) { pct ->
                _uiState.update { it.copy(downloadProgress = pct) }
            }
            res.onSuccess { apkFile ->
                _uiState.update { it.copy(downloadProgress = null, availableUpdate = null) }
                runCatching {
                    context.startActivity(c.updateManager.buildInstallIntent(context, apkFile))
                }.onFailure { err ->
                    _uiState.update { it.copy(snackbarMessage = "拉起安装器失败：${err.message}") }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        downloadProgress = null,
                        snackbarMessage = "下载更新包失败：${err.message}",
                    )
                }
            }
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            c.store.updateSettings(transform)
            val updated = c.store.getSettings()
            if (session.value.isLoggedIn) {
                if (updated.autoEnabled) c.scheduler.scheduleDaily(updated) else c.scheduler.cancelAll()
            } else {
                c.scheduler.syncKeepAliveService(updated)
            }
        }
    }

    fun addPhotos(resolver: ContentResolver, uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val added = withContext(Dispatchers.IO) { uris.count { c.photoLibrary.add(resolver, it) } }
            _uiState.update {
                it.copy(
                    photos = c.photoLibrary.list(),
                    snackbarMessage = "已添加 $added 张宿舍兜底照片",
                )
            }
        }
    }

    fun removePhoto(file: File) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { c.photoLibrary.remove(file) }
            _uiState.update { it.copy(photos = c.photoLibrary.list()) }
        }
    }

    fun testWebhook(type: WebhookType, target: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isTestingWebhook = true) }
            c.store.updateSettings { it.copy(webhookType = type, webhookTarget = target.trim()) }
            val res = c.remoteNotifier.sendTest(type, target)
            _uiState.update {
                it.copy(
                    isTestingWebhook = false,
                    snackbarMessage = res.fold(
                        onSuccess = { msg -> "测试推送成功：$msg" },
                        onFailure = { err -> "测试推送失败：${err.message}" },
                    ),
                )
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            c.historyStore.clear()
            _uiState.update { it.copy(snackbarMessage = "已清空打卡历史记录") }
        }
    }

    fun logout() {
        viewModelScope.launch {
            c.scheduler.cancelAll()
            c.fdmApi.clearSession()
            c.store.clearSession()
            withContext(Dispatchers.IO) { c.photoLibrary.clearAll() }
            _uiState.update {
                MainUiState(
                    photos = emptyList(),
                    snackbarMessage = "已安全退出并清除本机凭据与定时任务",
                )
            }
        }
    }
}
