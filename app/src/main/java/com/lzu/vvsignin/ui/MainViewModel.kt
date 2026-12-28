package com.lzu.vvsignin.ui

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lzu.vvsignin.VvApplication
import com.lzu.vvsignin.data.network.FdmApi
import com.lzu.vvsignin.data.network.HeadlessCasRefresher
import com.lzu.vvsignin.data.network.model.FdmTask
import com.lzu.vvsignin.data.network.model.GatewayLoginResult
import com.lzu.vvsignin.data.storage.AppSettings
import com.lzu.vvsignin.data.storage.AuthMode
import com.lzu.vvsignin.data.storage.AuthSession
import com.lzu.vvsignin.data.storage.SignHistoryEntry
import com.lzu.vvsignin.data.storage.WebhookType
import com.lzu.vvsignin.domain.SignRunOutcome
import com.lzu.vvsignin.update.UpdateCheckResult
import com.lzu.vvsignin.widget.SignInWidgetUpdater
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
import java.util.UUID

data class MainUiState(
    val isLoggingIn: Boolean = false,
    val loginError: String = "",
    val pendingUsername: String = "",
    val pendingPassword: String = "",
    val pendingDeviceId: String = "",
    val pendingAppOs: Int = 1,
    val pendingAddAsNewAccount: Boolean = false,
    val gatewayLoginSuccessTick: Int = 0,
    val smsSessionId: String? = null,
    val smsCountdownSec: Int = 0,
    val isRunningAction: Boolean = false,
    val isCheckingHealth: Boolean = false,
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

    val accounts: StateFlow<List<AuthSession>> = c.store.accountsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList(),
    )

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

    private val _isStoreLoaded = MutableStateFlow(false)
    val isStoreLoaded: StateFlow<Boolean> = _isStoreLoaded.asStateFlow()

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var smsTimerJob: Job? = null

    init {
        viewModelScope.launch {
            c.store.accountsFlow.collect {
                _isStoreLoaded.value = true
            }
        }
        viewModelScope.launch {
            session.collect { acc ->
                val accId = acc.id.ifBlank { "default" }
                _uiState.update { it.copy(photos = c.photoLibrary.list(accId)) }
            }
        }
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

    fun completeTutorial() {
        viewModelScope.launch {
            c.store.updateSettings { it.copy(tutorialCompleted = true) }
        }
    }

    fun nextTriggerLabel(curSettings: AppSettings): String =
        c.scheduler.formatNextTriggerLabel(curSettings)

    private var lastCountdownTriggerAt: Long = 0L

    /** 回到前台（尤其是刚授完“精确闹钟”或电池白名单返回）时自愈同步底层闹钟 */
    fun ensureScheduleSynced() {
        viewModelScope.launch {
            val accs = c.store.listAccounts()
            val curSettings = c.store.getSettings()
            if (accs.isNotEmpty() && curSettings.autoEnabled) {
                c.scheduler.scheduleDaily(curSettings)
            }
        }
    }

    /**
     * 前台倒计时归零瞬间兜底：先等待 8 秒给系统 AlarmManager 优先触发；
     * 若 8 秒后仍有今日未签的自动账号（例如 ROM 延迟或吞掉了闹钟），直接在前台准点补签。
     */
    fun onCountdownReachedZero() {
        val now = System.currentTimeMillis()
        if (now - lastCountdownTriggerAt < 45_000L) return
        lastCountdownTriggerAt = now
        viewModelScope.launch {
            val curSettings = c.store.getSettings()
            if (!curSettings.autoEnabled) return@launch
            val waitMs = (curSettings.randomJitterSeconds.coerceAtLeast(0) * 1000L + 8_000L).coerceAtMost(35_000L)
            delay(waitMs)
            val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            val pending = c.store.listAccounts().filter { it.isLoggedIn && it.autoEnabled && it.lastSuccessDate != today }
            if (pending.isEmpty()) {
                refreshTodayTasks()
                return@launch
            }
            _uiState.update { it.copy(isRunningAction = true, todayTasksHint = "已到预定时间，正在自动执行准点签到...") }
            SignInWidgetUpdater.refreshAllAsync(getApplication(), isRunning = true)
            val report = c.engine.runSignInForAllEnabled("准点自动补触", skipAlreadySignedToday = true)
            SignInWidgetUpdater.refreshAllAsync(getApplication(), isRunning = false)
            report.earliestUpcomingBeginAtMillis?.let { c.scheduler.scheduleUpcomingWindow(it) }
            if (report.items.isNotEmpty()) {
                val overall = report.overallStatus
                if (overall == com.lzu.vvsignin.data.storage.SignLogStatus.SUCCESS && curSettings.notifyOnSuccess ||
                    report.hasAlert
                ) {
                    c.localNotifier.notifyResult(overall, report.notificationTitle, report.notificationSummary)
                    c.remoteNotifier.sendIfConfigured(curSettings, report.notificationTitle, report.notificationSummary, overall)
                }
            }
            val curId = c.store.getSession().id
            val tasks = c.engine.fetchTodayTasks(curId).getOrElse { _uiState.value.todayTasks }
            _uiState.update {
                it.copy(
                    isRunningAction = false,
                    todayTasks = tasks,
                    todayTasksHint = if (report.items.isEmpty()) "今日已全部签到" else report.notificationSummary,
                    snackbarMessage = if (report.items.isEmpty()) null else report.notificationTitle,
                )
            }
        }
    }

    /** 切换当前展示的隔离账号 */
    fun switchAccount(accountId: String) {
        viewModelScope.launch {
            c.store.setActiveAccount(accountId)
            val target = c.store.getAccount(accountId)
            _uiState.update {
                it.copy(
                    todayTasks = emptyList(),
                    todayTasksHint = "已切换至 ${target?.displayName ?: "目标账号"}，正在刷新任务...",
                    photos = c.photoLibrary.list(accountId),
                )
            }
            refreshTodayTasks(accountId)
        }
    }

    fun setAccountAutoEnabled(accountId: String, enabled: Boolean) {
        viewModelScope.launch {
            c.store.setAccountAutoEnabled(accountId, enabled)
            SignInWidgetUpdater.refreshAllAsync(getApplication())
        }
    }

    fun removeAccount(accountId: String) {
        viewModelScope.launch {
            val removed = c.store.getAccount(accountId)
            c.store.removeAccount(accountId)
            withContext(Dispatchers.IO) { c.photoLibrary.clearAccount(accountId) }
            val remaining = c.store.listAccounts()
            if (remaining.isEmpty()) {
                c.scheduler.cancelAll()
            }
            SignInWidgetUpdater.refreshAllAsync(getApplication())
            _uiState.update {
                it.copy(
                    todayTasks = emptyList(),
                    snackbarMessage = "已移除隔离账号：${removed?.displayName ?: accountId.take(6)}",
                )
            }
        }
    }

    /** 立即检测当前账号健康状态 */
    fun checkAccountHealthNow(silent: Boolean = false) {
        viewModelScope.launch {
            val curAcc = c.store.getSession()
            if (!curAcc.isLoggedIn) return@launch
            if (!silent) _uiState.update { it.copy(isCheckingHealth = true) }
            val result = c.engine.checkAccountHealth(curAcc.id)
            val now = System.currentTimeMillis()
            c.store.updateAccountHealth(curAcc.id, now, result.isHealthy, result.summary)
            SignInWidgetUpdater.refreshAllAsync(getApplication())
            _uiState.update {
                it.copy(
                    isCheckingHealth = false,
                    snackbarMessage = if (!silent) "${curAcc.displayName}：${result.summary}" else it.snackbarMessage,
                )
            }
        }
    }

    /** 零冲突 CAS 网页授权成功回调（支持新增隔离账号或刷新当前账号） */
    fun completeCasWebLogin(modAuthCas: String, casTgc: String, addAsNewAccount: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoggingIn = true, loginError = "") }
            val isolatedApi = FdmApi()
            isolatedApi.restoreModAuthCas(modAuthCas)
            val stuName = isolatedApi.fetchStudentName()
            val now = System.currentTimeMillis()
            val fdmKeys = HeadlessCasRefresher.parseCookiePairs(modAuthCas).keys.ifEmpty { setOf("MOD_AUTH_CAS") }
            val ssoKeys = HeadlessCasRefresher.extractDiagnosticKeys(casTgc)
            val loginDiag = "${HeadlessCasRefresher.formatDiagTime(now)} 官方授权成功 · fdm=${fdmKeys.joinToString(",")} · sso=${ssoKeys.size}项"

            val existingActive = c.store.getSession()
            val targetAccount = if (addAsNewAccount || !existingActive.isLoggedIn) {
                AuthSession(
                    id = UUID.randomUUID().toString(),
                    authMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
                    deviceId = UUID.randomUUID().toString(),
                    studentName = stuName,
                    fdmModAuthCas = modAuthCas,
                    casTgc = casTgc,
                    autoEnabled = true,
                    lastSsoTouchAt = now,
                    lastRefreshDiagnostic = loginDiag,
                )
            } else {
                existingActive.copy(
                    authMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
                    studentName = stuName.ifBlank { existingActive.studentName },
                    fdmModAuthCas = modAuthCas,
                    casTgc = casTgc.ifBlank { existingActive.casTgc },
                    lastSsoTouchAt = now,
                    lastRefreshDiagnostic = loginDiag,
                )
            }

            c.store.upsertAccount(targetAccount, makeActive = true)
            val curSettings = c.store.getSettings()
            if (curSettings.autoEnabled) {
                c.scheduler.scheduleDaily(curSettings)
            }
            _uiState.update {
                it.copy(
                    isLoggingIn = false,
                    loginError = "",
                    snackbarMessage = if (addAsNewAccount) {
                        "已添加隔离账号「${targetAccount.displayName}」（零冲突 CAS）"
                    } else {
                        "零冲突 CAS 授权成功（${targetAccount.displayName}），已开启每晚 ${curSettings.formattedScheduleTime} 自动打卡"
                    },
                )
            }
            SignInWidgetUpdater.refreshAllAsync(getApplication())
            checkAccountHealthNow(silent = true)
            refreshTodayTasks(targetAccount.id)
        }
    }

    /** 备用模式：兰大官方网关账密登录（支持独立 deviceId 新增隔离账号） */
    fun loginGateway(username: String, password: String, appOs: Int, addAsNewAccount: Boolean = false) {
        val user = username.trim()
        if (user.isBlank() || password.isBlank()) {
            _uiState.update { it.copy(loginError = "请输入校园卡号和密码") }
            return
        }
        viewModelScope.launch {
            val existingSame = c.store.listAccounts().firstOrNull { it.username == user }
            val devId = existingSame?.deviceId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            _uiState.update {
                it.copy(
                    isLoggingIn = true,
                    loginError = "",
                    pendingUsername = user,
                    pendingPassword = password,
                    pendingDeviceId = devId,
                    pendingAppOs = appOs,
                    pendingAddAsNewAccount = addAsNewAccount,
                )
            }
            when (val res = c.gatewayApi.loginV2(user, password, devId, appOs = appOs)) {
                is GatewayLoginResult.Success -> {
                    completeGatewayLogin(user, password, devId, appOs, res.loginToken, res.gatewayToken, existingSame?.id)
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
        val state = _uiState.value
        val sid = state.smsSessionId ?: return
        if (state.smsCountdownSec > 0) return
        viewModelScope.launch {
            val devId = state.pendingDeviceId.ifBlank {
                c.store.listAccounts().firstOrNull { it.username == state.pendingUsername }?.deviceId
                    ?.takeIf { it.isNotBlank() } ?: c.store.ensureDeviceId()
            }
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
            val state = _uiState.value
            val existingSame = c.store.listAccounts().firstOrNull { it.username == state.pendingUsername }
            val devId = state.pendingDeviceId.ifBlank {
                existingSame?.deviceId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            }
            when (val res = c.gatewayApi.verifyPhoneCaptcha(devId, sid, code, appOs = state.pendingAppOs)) {
                is GatewayLoginResult.Success -> {
                    completeGatewayLogin(
                        state.pendingUsername,
                        state.pendingPassword,
                        devId,
                        state.pendingAppOs,
                        res.loginToken,
                        res.gatewayToken,
                        existingSame?.id,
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
        _uiState.update {
            it.copy(
                smsSessionId = null,
                smsCountdownSec = 0,
                pendingDeviceId = "",
                loginError = "",
            )
        }
    }

    private suspend fun completeGatewayLogin(
        username: String,
        password: String,
        deviceId: String,
        appOs: Int,
        loginToken: String,
        gatewayToken: String,
        existingId: String?,
    ) {
        val stuName = c.gatewayApi.fetchStudentName(loginToken, gatewayToken)
        val isolatedApi = FdmApi()
        val initialMod = runCatching { isolatedApi.fdmLogin(loginToken, gatewayToken, c.gatewayApi) }.getOrDefault("")
        val account = AuthSession(
            id = existingId ?: UUID.randomUUID().toString(),
            authMode = AuthMode.LZU_GATEWAY,
            username = username,
            password = password,
            deviceId = deviceId,
            loginToken = loginToken,
            gatewayToken = gatewayToken,
            studentName = stuName,
            fdmModAuthCas = initialMod,
            gatewayAppOs = appOs,
            autoEnabled = true,
        )
        c.store.upsertAccount(account, makeActive = true)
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
                pendingDeviceId = "",
                gatewayLoginSuccessTick = it.gatewayLoginSuccessTick + 1,
                loginError = "",
                snackbarMessage = "网关登录成功（${account.displayName}），已开启每晚 ${curSettings.formattedScheduleTime} 静默打卡",
            )
        }
        SignInWidgetUpdater.refreshAllAsync(getApplication())
        checkAccountHealthNow(silent = true)
        refreshTodayTasks(account.id)
    }

    fun refreshTodayTasks(accountId: String? = null) {
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningAction = true) }
            val targetId = accountId ?: c.store.getSession().id
            c.engine.fetchTodayTasks(targetId).onSuccess { list ->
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

    /** 当前选中账号手动签到 */
    fun runManualSignIn() {
        viewModelScope.launch {
            val cur = c.store.getSession()
            _uiState.update { it.copy(isRunningAction = true) }
            SignInWidgetUpdater.refreshAllAsync(getApplication(), isRunning = true)
            val outcome = c.engine.runSignIn("手动触发", cur.id)
            SignInWidgetUpdater.refreshAllAsync(getApplication(), isRunning = false)
            val curSettings = c.store.getSettings()
            c.localNotifier.notifyResult(outcome.status, outcome.title, "${cur.displayName}：${outcome.summary}")
            if (outcome is SignRunOutcome.Success || outcome is SignRunOutcome.ManualRequired) {
                c.remoteNotifier.sendIfConfigured(curSettings, outcome.title, "${cur.displayName}：${outcome.summary}", outcome.status)
            }
            val tasks = c.engine.fetchTodayTasks(cur.id).getOrElse { _uiState.value.todayTasks }
            _uiState.update {
                it.copy(
                    isRunningAction = false,
                    todayTasks = tasks,
                    todayTasksHint = outcome.summary,
                    snackbarMessage = "${cur.displayName} · ${outcome.title}：${outcome.summary}",
                )
            }
        }
    }

    /** 多账号一键全部手动签到 */
    fun runManualSignInAllAccounts() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningAction = true) }
            SignInWidgetUpdater.refreshAllAsync(getApplication(), isRunning = true)
            val report = c.engine.runSignInForAllEnabled("多账号手动一键", skipAlreadySignedToday = false)
            SignInWidgetUpdater.refreshAllAsync(getApplication(), isRunning = false)
            val curSettings = c.store.getSettings()
            c.localNotifier.notifyResult(report.overallStatus, report.notificationTitle, report.notificationSummary)
            if (report.hasAlert || report.overallStatus == com.lzu.vvsignin.data.storage.SignLogStatus.SUCCESS) {
                c.remoteNotifier.sendIfConfigured(curSettings, report.notificationTitle, report.notificationSummary, report.overallStatus)
            }
            val curId = c.store.getSession().id
            val tasks = c.engine.fetchTodayTasks(curId).getOrElse { _uiState.value.todayTasks }
            _uiState.update {
                it.copy(
                    isRunningAction = false,
                    todayTasks = tasks,
                    todayTasksHint = report.notificationSummary,
                    snackbarMessage = report.notificationTitle,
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
            if (accounts.value.isNotEmpty()) {
                if (updated.autoEnabled) c.scheduler.scheduleDaily(updated) else c.scheduler.cancelAll()
            } else {
                c.scheduler.syncKeepAliveService(updated)
            }
            SignInWidgetUpdater.refreshAllAsync(getApplication())
        }
    }

    fun addPhotos(resolver: ContentResolver, uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val accId = c.store.getSession().id.ifBlank { "default" }
            val added = withContext(Dispatchers.IO) { uris.count { c.photoLibrary.add(resolver, it, accId) } }
            _uiState.update {
                it.copy(
                    photos = c.photoLibrary.list(accId),
                    snackbarMessage = "已为当前账号添加 $added 张隔离兜底照片",
                )
            }
        }
    }

    fun removePhoto(file: File) {
        viewModelScope.launch {
            val accId = c.store.getSession().id.ifBlank { "default" }
            withContext(Dispatchers.IO) { c.photoLibrary.remove(file) }
            _uiState.update { it.copy(photos = c.photoLibrary.list(accId)) }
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

    fun logoutAll() {
        viewModelScope.launch {
            c.scheduler.cancelAll()
            c.fdmApi.clearSession()
            c.store.clearSession()
            withContext(Dispatchers.IO) { c.photoLibrary.clearAll() }
            SignInWidgetUpdater.refreshAllAsync(getApplication())
            _uiState.update {
                MainUiState(
                    photos = emptyList(),
                    snackbarMessage = "已清空全部本机隔离账号与定时任务",
                )
            }
        }
    }
}
