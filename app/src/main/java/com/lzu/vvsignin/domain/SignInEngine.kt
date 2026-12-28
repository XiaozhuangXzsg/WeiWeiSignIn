package com.lzu.vvsignin.domain

import com.lzu.vvsignin.data.network.CasRefreshResult
import com.lzu.vvsignin.data.network.CasSessionRefresher
import com.lzu.vvsignin.data.network.FdmApi
import com.lzu.vvsignin.data.network.HeadlessCasRefresher
import com.lzu.vvsignin.data.network.LzuGatewayApi
import com.lzu.vvsignin.data.network.model.FdmCategory
import com.lzu.vvsignin.data.network.model.FdmTask
import com.lzu.vvsignin.data.network.model.GatewayLoginResult
import com.lzu.vvsignin.data.storage.AuthMode
import com.lzu.vvsignin.data.storage.AuthSession
import com.lzu.vvsignin.data.storage.CredentialStore
import com.lzu.vvsignin.data.storage.HistorySink
import com.lzu.vvsignin.data.storage.PhotoProvider
import com.lzu.vvsignin.data.storage.SignHistoryEntry
import com.lzu.vvsignin.data.storage.SignLogStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

sealed interface SignRunOutcome {
    val status: SignLogStatus
    val title: String
    val summary: String
    val shouldRetryLater: Boolean

    data class Success(
        val signedTaskNames: List<String>,
        val locationSource: String,
    ) : SignRunOutcome {
        override val status = SignLogStatus.SUCCESS
        override val title = "晚点名签到成功"
        override val summary = "已完成：${signedTaskNames.joinToString("、")}（$locationSource）"
        override val shouldRetryLater = false
    }

    data class AlreadySigned(val taskNames: List<String>) : SignRunOutcome {
        override val status = SignLogStatus.ALREADY_SIGNED
        override val title = "今日晚点名已签到"
        override val summary = "无需重复打卡：${taskNames.joinToString("、")}"
        override val shouldRetryLater = false
    }

    data class NoActiveTask(
        val reason: String,
        val upcomingBeginAtMillis: Long? = null,
    ) : SignRunOutcome {
        override val status = SignLogStatus.NO_ACTIVE_TASK
        override val title = "当前无进行中的签到任务"
        override val summary = reason
        override val shouldRetryLater = false
    }

    data class ManualRequired(val taskName: String, val reason: String) : SignRunOutcome {
        override val status = SignLogStatus.MANUAL_REQUIRED
        override val title = "需要手动前往企业微信签到"
        override val summary = if (taskName.isBlank()) reason else "$taskName：$reason"
        override val shouldRetryLater = false
    }

    data class NeedSmsVerification(val sessionId: String, val reason: String) : SignRunOutcome {
        override val status = SignLogStatus.NEED_SMS
        override val title = "兰大网关需要短信二次验证"
        override val summary = reason
        override val shouldRetryLater = false
    }

    data class NeedCasRelogin(val reason: String) : SignRunOutcome {
        override val status = SignLogStatus.NEED_CAS_RELOGIN
        override val title = "CAS 登录会话已过期，请补登"
        override val summary = reason
        override val shouldRetryLater = false
    }

    data class Failed(
        val reason: String,
        override val shouldRetryLater: Boolean,
    ) : SignRunOutcome {
        override val status = SignLogStatus.FAILED
        override val title = "晚点名签到失败"
        override val summary = reason
    }
}

sealed interface AccountHealthResult {
    val isHealthy: Boolean
    val summary: String

    data class Healthy(val modeBadge: String) : AccountHealthResult {
        override val isHealthy = true
        override val summary = "账号状态正常（$modeBadge）"
    }

    data class NeedCasRelogin(val reason: String) : AccountHealthResult {
        override val isHealthy = false
        override val summary = reason
    }

    data class NeedSms(val reason: String) : AccountHealthResult {
        override val isHealthy = false
        override val summary = reason
    }

    data class Unhealthy(val reason: String, val isNetwork: Boolean = false) : AccountHealthResult {
        override val isHealthy = false
        override val summary = reason
    }
}

data class AccountSignResult(
    val accountId: String,
    val accountName: String,
    val outcome: SignRunOutcome,
)

data class BatchSignReport(
    val items: List<AccountSignResult>,
    val skippedAlreadySignedCount: Int = 0,
) {
    val totalProcessed: Int get() = items.size
    val anyRetryable: Boolean get() = items.any { it.outcome.shouldRetryLater }
    val earliestUpcomingBeginAtMillis: Long?
        get() = items.mapNotNull { (it.outcome as? SignRunOutcome.NoActiveTask)?.upcomingBeginAtMillis }.minOrNull()
    val hasAlert: Boolean
        get() = items.any {
            it.outcome.status == SignLogStatus.MANUAL_REQUIRED ||
                it.outcome.status == SignLogStatus.NEED_SMS ||
                it.outcome.status == SignLogStatus.NEED_CAS_RELOGIN ||
                it.outcome.status == SignLogStatus.FAILED
        }
    val overallStatus: SignLogStatus
        get() = when {
            items.size == 1 && skippedAlreadySignedCount == 0 -> items.first().outcome.status
            items.any { it.outcome.status == SignLogStatus.MANUAL_REQUIRED } -> SignLogStatus.MANUAL_REQUIRED
            items.any { it.outcome.status == SignLogStatus.NEED_CAS_RELOGIN } -> SignLogStatus.NEED_CAS_RELOGIN
            items.any { it.outcome.status == SignLogStatus.NEED_SMS } -> SignLogStatus.NEED_SMS
            items.any { it.outcome.status == SignLogStatus.FAILED } -> SignLogStatus.FAILED
            items.any { it.outcome.status == SignLogStatus.SUCCESS } -> SignLogStatus.SUCCESS
            items.any { it.outcome.status == SignLogStatus.ALREADY_SIGNED } || skippedAlreadySignedCount > 0 -> SignLogStatus.ALREADY_SIGNED
            else -> SignLogStatus.NO_ACTIVE_TASK
        }

    val notificationTitle: String
        get() = when {
            items.size == 1 && skippedAlreadySignedCount == 0 -> items.first().outcome.title
            hasAlert -> "多账号晚点名：存在需处理账号"
            overallStatus == SignLogStatus.SUCCESS -> "多账号晚点名签到成功"
            overallStatus == SignLogStatus.ALREADY_SIGNED -> "多账号今日晚点名已全部签到"
            else -> "多账号晚点名检查完成"
        }

    val notificationSummary: String
        get() {
            if (items.size == 1 && skippedAlreadySignedCount == 0) {
                val single = items.first()
                return single.outcome.summary
            }
            val lines = items.map { r ->
                val tag = when (r.outcome.status) {
                    SignLogStatus.SUCCESS -> "✓成功"
                    SignLogStatus.ALREADY_SIGNED -> "✓已签"
                    SignLogStatus.NO_ACTIVE_TASK -> "无任务"
                    SignLogStatus.MANUAL_REQUIRED -> "!需人工"
                    SignLogStatus.NEED_CAS_RELOGIN -> "!需补登"
                    SignLogStatus.NEED_SMS -> "!需短信"
                    SignLogStatus.FAILED -> "×失败"
                }
                "${r.accountName} [$tag]：${r.outcome.summary}"
            }.toMutableList()
            if (skippedAlreadySignedCount > 0) {
                lines.add("另有 $skippedAlreadySignedCount 个账号今日已签自动跳过")
            }
            return lines.joinToString("\n")
        }
}

/**
 * 薇薇签到多账号物理隔离打卡引擎：
 * - 每个账号执行时独占独立 FdmApi（独立 MemoryCookieJar），彻底杜绝跨号 Cookie 串号；
 * - 多账号串行执行并在账号间加入随机抖动间隔，单号触发风控/过期绝不阻塞其他账号；
 * - 严守合规边界：遇风控验证 / 短信认证 / CAS 过期立即中止该号并精准点名告警。
 */
class SignInEngine(
    private val store: CredentialStore,
    private val gatewayApi: LzuGatewayApi,
    private val fdmApi: FdmApi,
    private val locationResolver: SignLocationResolver,
    private val photoProvider: PhotoProvider,
    private val historySink: HistorySink,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val fdmApiFactory: (() -> FdmApi)? = null,
    private val interAccountDelayMs: () -> Long = { Random.nextLong(2_000L, 4_500L) },
    private val casRefresher: CasSessionRefresher? = null,
) {

    private val runMutex = Mutex()

    private fun obtainIsolatedFdmApi(): FdmApi = fdmApiFactory?.invoke() ?: fdmApi

    /** 纯只读查询指定账号（默认当前活跃账号）今日查寝任务列表 */
    suspend fun fetchTodayTasks(accountId: String? = null): Result<List<FdmTask>> = runCatching {
        val account = resolveAccount(accountId) ?: error("账号未登录")
        val api = obtainIsolatedFdmApi()
        if (fdmApiFactory == null) api.clearSession()
        withSessionRetry(account.id, api) { api.runningTasks() }
    }

    /** 单个账号只读健康探活（失效自动尝试无感续期，绝不触发签到） */
    suspend fun checkAccountHealth(accountId: String? = null): AccountHealthResult = runMutex.withLock {
        val account = resolveAccount(accountId)
            ?: return@withLock AccountHealthResult.Unhealthy("当前尚未登录，请先授权账号")
        checkAccountHealthLocked(account)
    }

    /**
     * CAS 账号双层低功耗保活：
     * 1) 轻量只读探活 fdm.lzu.edu.cn（刷新 MOD_AUTH_CAS 滑动窗口，失效自动走无头续期）；
     * 2) 若距上次 SSO 续票已达 proactiveSsoIntervalMs（默认 70 分钟，稳稳压在 CAS 2 小时空闲超时内），
     *    主动走一次原生无头 WebView 轻触 sso.lzu.edu.cn 同步续命 CASTGC 并滚换 MOD_AUTH_CAS；
     * 3) 绝不用普通 fdm 探活覆盖掉上一次 SSO 续期诊断，完整保留可观测性。
     */
    suspend fun keepAliveCasAccount(
        accountId: String,
        proactiveSsoIntervalMs: Long = 50L * 60_000L,
    ): AccountHealthResult = runMutex.withLock {
        val account = resolveAccount(accountId)
            ?: return@withLock AccountHealthResult.Unhealthy("当前尚未登录，请先授权账号")
        val initial = checkAccountHealthLocked(account)
        if (!initial.isHealthy || casRefresher == null || account.authMode != AuthMode.CAS_WEB_ZERO_CONFLICT) {
            return@withLock initial
        }

        val latest = store.getAccount(account.id) ?: account
        val now = clock()
        val elapsedSinceSso = now - latest.lastSsoTouchAt
        if (latest.lastSsoTouchAt > 0L && elapsedSinceSso < proactiveSsoIntervalMs) {
            val prevSsoPart = latest.lastRefreshDiagnostic.substringAfter(" | ", latest.lastRefreshDiagnostic)
            val diag = if (prevSsoPart.isNotBlank() && !prevSsoPart.startsWith("fdm探活")) {
                "fdm探活正常(${HeadlessCasRefresher.formatDiagTime(now)}) | $prevSsoPart"
            } else {
                "fdm探活正常(${HeadlessCasRefresher.formatDiagTime(now)})"
            }
            store.updateAccountCasDiagnostics(latest.id, diagnostic = diag)
            return@withLock initial
        }

        val preserveNative = isSingleCasAccount()
        when (
            val res = casRefresher.refresh(
                ssoCookieBundle = latest.casTgc,
                expiredModAuthCas = latest.fdmModAuthCas,
                preserveNativeCookies = preserveNative,
            )
        ) {
            is CasRefreshResult.Success -> {
                store.updateAccountFdmCookies(
                    accountId = latest.id,
                    modAuthCas = res.fdmCookieBundle,
                    casTgc = res.ssoCookieSnapshot,
                    ssoTouchAt = now,
                    diagnostic = "55m双保活成功 · ${res.trace}",
                )
                initial
            }

            is CasRefreshResult.TransientFailure -> {
                store.updateAccountCasDiagnostics(
                    accountId = latest.id,
                    diagnostic = "fdm正常(${HeadlessCasRefresher.formatDiagTime(now)}) | 主动SSO暂缓(${res.reason})",
                )
                initial
            }

            is CasRefreshResult.SessionExpired -> {
                // 记录 SSO 失效时间戳并短暂冷却，避免反复空撞登录页；同时明确提示 fdm 仍可用但需抽空刷新
                store.updateAccountCasDiagnostics(
                    accountId = latest.id,
                    ssoTouchAt = now,
                    diagnostic = "fdm仍可用但SSO已过期 · ${res.trace}",
                )
                AccountHealthResult.Healthy("${latest.authMode.badge} · SSO已过期建议刷新")
            }
        }
    }

    /** 每日静默维护：逐一检测所有已添加账号的会话健康状态并分别落盘 */
    suspend fun checkAllAccountsHealth(): List<Pair<AuthSession, AccountHealthResult>> = runMutex.withLock {
        val accounts = store.listAccounts()
        val results = mutableListOf<Pair<AuthSession, AccountHealthResult>>()
        for ((index, acc) in accounts.withIndex()) {
            if (index > 0) {
                val gap = interAccountDelayMs()
                if (gap > 0L) delay(gap.coerceAtMost(2_500L))
            }
            val res = checkAccountHealthLocked(acc)
            val isNetworkFlake = res is AccountHealthResult.Unhealthy && res.isNetwork
            if (!isNetworkFlake) {
                store.updateAccountHealth(acc.id, clock(), res.isHealthy, res.summary)
            }
            results.add(acc to res)
        }
        results
    }

    /** 对单个指定账号（默认当前活跃账号）执行一次隔离签到 */
    suspend fun runSignIn(triggerSource: String, accountId: String? = null): SignRunOutcome = runMutex.withLock {
        val account = resolveAccount(accountId)
        if (account == null || !account.isLoggedIn) {
            val fail = SignRunOutcome.Failed("尚未登录，请先打开薇薇签到完成认证", shouldRetryLater = false)
            historySink.append(
                SignHistoryEntry(
                    timestampMillis = clock(),
                    triggerSource = triggerSource,
                    status = fail.status,
                    summary = fail.summary,
                ),
            )
            return@withLock fail
        }
        runForAccountLocked(account, triggerSource)
    }

    /**
     * 对所有已启用自动打卡的账号串行执行隔离签到（每晚 21:05 主闹钟 / 21:20 兜底 / 桌面一键签到均走此入口）。
     * 每个账号使用独立 FdmApi 与独立 CookieJar，单号异常绝不影响其他账号。
     */
    suspend fun runSignInForAllEnabled(
        triggerSource: String,
        skipAlreadySignedToday: Boolean = false,
    ): BatchSignReport = runMutex.withLock {
        val enabledAccounts = store.listAccounts().filter { it.isLoggedIn && it.autoEnabled }
        if (enabledAccounts.isEmpty()) {
            return@withLock BatchSignReport(
                items = listOf(
                    AccountSignResult(
                        accountId = "",
                        accountName = "系统",
                        outcome = SignRunOutcome.Failed("暂无已启用自动打卡的账号，请先登录或开启账号开关", shouldRetryLater = false),
                    ),
                ),
            )
        }

        val today = todayString(clock())
        val items = mutableListOf<AccountSignResult>()
        var skippedCount = 0

        for (account in enabledAccounts) {
            if (skipAlreadySignedToday && account.lastSuccessDate == today) {
                skippedCount++
                continue
            }
            if (items.isNotEmpty()) {
                val gap = interAccountDelayMs()
                if (gap > 0L) delay(gap)
            }
            val outcome = runForAccountLocked(account, triggerSource)
            items.add(AccountSignResult(account.id, account.displayName, outcome))
        }

        BatchSignReport(items = items, skippedAlreadySignedCount = skippedCount)
    }

    private suspend fun resolveAccount(accountId: String?): AuthSession? {
        if (!accountId.isNullOrBlank()) {
            return store.getAccount(accountId)
        }
        val active = store.getSession()
        return if (active.isLoggedIn) active else store.listAccounts().firstOrNull()
    }

    private suspend fun checkAccountHealthLocked(account: AuthSession): AccountHealthResult {
        val api = obtainIsolatedFdmApi()
        if (fdmApiFactory == null) api.clearSession()
        return try {
            withSessionRetry(account.id, api) { api.intervalMonths() }
            AccountHealthResult.Healthy(account.authMode.badge)
        } catch (e: FdmApi.CasSessionExpiredException) {
            AccountHealthResult.NeedCasRelogin(e.message ?: "${account.displayName} 的 CAS 会话已过期，请提前补登")
        } catch (e: NeedSmsException) {
            AccountHealthResult.NeedSms(e.message ?: "${account.displayName} 需要短信二次验证")
        } catch (e: IOException) {
            AccountHealthResult.Unhealthy("网络波动，未能完成检测：${e.message ?: "请检查网络"}", isNetwork = true)
        } catch (e: Exception) {
            AccountHealthResult.Unhealthy("${account.displayName} 会话异常：${e.message ?: "请重新登录"}")
        }
    }

    private suspend fun runForAccountLocked(account: AuthSession, triggerSource: String): SignRunOutcome {
        val startMs = clock()
        var lastTaskName = ""
        var lastLocationSource = ""
        val api = obtainIsolatedFdmApi()
        if (fdmApiFactory == null) api.clearSession()

        val outcome: SignRunOutcome = try {
            val settings = store.getSettings()
            val tasks = withSessionRetry(account.id, api) { api.runningTasks() }
            val now = clock()
            val signable = tasks.filter { it.isSignableAt(now) }
                .distinctBy { it.signInstanceWid }

            when {
                signable.isEmpty() -> {
                    val signed = tasks.filter { it.category == FdmCategory.SIGNED }
                    if (signed.isNotEmpty()) {
                        store.markAccountSuccessDate(account.id, todayString(now))
                        lastTaskName = signed.joinToString("、") { it.taskName }
                        SignRunOutcome.AlreadySigned(signed.map { it.taskName })
                    } else {
                        val upcoming = tasks.filter { it.category == FdmCategory.UNSIGNED }
                        val nextBegin = upcoming.mapNotNull { it.beginTimeMillis }.filter { it > now }.minOrNull()
                        val msg = if (upcoming.isNotEmpty()) {
                            "今日有待签任务，但当前未到时段（${upcoming.first().timeRange}）"
                        } else {
                            "今日暂无晚点名查寝任务"
                        }
                        SignRunOutcome.NoActiveTask(msg, upcomingBeginAtMillis = nextBegin)
                    }
                }

                else -> {
                    val signedNames = mutableListOf<String>()
                    var manualStop: SignRunOutcome.ManualRequired? = null

                    for (task in signable) {
                        lastTaskName = task.taskName
                        val detail = withSessionRetry(account.id, api) {
                            api.detail(task.signInstanceWid, task.signWid)
                        }

                        val unsupported = detail.unsupportedHint
                        if (unsupported != null) {
                            manualStop = SignRunOutcome.ManualRequired(task.taskName, unsupported)
                            break
                        }

                        val needValidation = withSessionRetry(account.id, api) { api.checkValidation() }
                        if (needValidation) {
                            manualStop = SignRunOutcome.ManualRequired(
                                task.taskName,
                                "辅导猫触发滑块/点选风控验证，请前往企业微信手动完成",
                            )
                            break
                        }

                        val resolvedLoc = locationResolver.resolve(detail.fences, settings.locationMode)
                        lastLocationSource = resolvedLoc.sourceLabel

                        val photoUrl = if (detail.isPhoto) {
                            val jpeg = photoProvider.pickPhotoJpeg(account.id, settings.photoPickMode, settings.fixedPhotoName)
                            if (jpeg == null) {
                                manualStop = SignRunOutcome.ManualRequired(
                                    task.taskName,
                                    "今日任务要求拍照，但未给该账号预置宿舍兜底照片",
                                )
                                break
                            }
                            withSessionRetry(account.id, api) { api.uploadPhoto(jpeg) }
                        } else {
                            ""
                        }

                        submitSignSafely(
                            accountId = account.id,
                            api = api,
                            signInstanceWid = detail.signInstanceWid.ifBlank { task.signInstanceWid },
                            longitude = resolvedLoc.longitude,
                            latitude = resolvedLoc.latitude,
                            photoUrl = photoUrl,
                            position = resolvedLoc.address,
                        )
                        signedNames.add(task.taskName)
                    }

                    if (manualStop != null) {
                        manualStop
                    } else {
                        store.markAccountSuccessDate(account.id, todayString(clock()))
                        SignRunOutcome.Success(signedNames, lastLocationSource)
                    }
                }
            }
        } catch (e: FdmApi.CasSessionExpiredException) {
            SignRunOutcome.NeedCasRelogin(e.message ?: "CAS 免登会话已过期，请打开薇薇签到重新登录")
        } catch (e: NeedSmsException) {
            SignRunOutcome.NeedSmsVerification(e.sessionId, e.message ?: "需要短信二次认证")
        } catch (e: IOException) {
            SignRunOutcome.Failed("网络波动：${e.message ?: "连接超时"}", shouldRetryLater = true)
        } catch (e: FdmApi.FdmException) {
            SignRunOutcome.Failed(e.message ?: "查寝接口返回异常", shouldRetryLater = e.isAuth)
        } catch (e: Exception) {
            SignRunOutcome.Failed(e.message ?: "未知异常", shouldRetryLater = false)
        }

        val duration = (clock() - startMs).coerceAtLeast(0L)
        historySink.append(
            SignHistoryEntry(
                timestampMillis = clock(),
                accountId = account.id,
                accountName = account.displayName,
                triggerSource = triggerSource,
                status = outcome.status,
                taskName = lastTaskName,
                summary = outcome.summary,
                locationSource = lastLocationSource,
                durationMs = duration,
                detail = "账号=${account.displayName} | 触发=$triggerSource | 状态=${outcome.status} | 耗时=${duration}ms",
            ),
        )
        return outcome
    }

    private suspend fun submitSignSafely(
        accountId: String,
        api: FdmApi,
        signInstanceWid: String,
        longitude: Double,
        latitude: Double,
        photoUrl: String,
        position: String,
    ) {
        try {
            withSessionRetry(accountId, api) {
                api.submitSign(
                    signInstanceWid = signInstanceWid,
                    longitude = longitude,
                    latitude = latitude,
                    isMalposition = 0,
                    abnormalReason = "",
                    signPhotoUrl = photoUrl,
                    position = position,
                )
            }
        } catch (io: IOException) {
            val verifiedSigned = runCatching {
                api.runningTasks().any {
                    it.signInstanceWid == signInstanceWid && it.category == FdmCategory.SIGNED
                }
            }.getOrDefault(false)
            if (!verifiedSigned) throw io
        }
    }

    private suspend fun <T> withSessionRetry(accountId: String, api: FdmApi, block: suspend () -> T): T {
        ensureAccountSession(accountId, api, allowPersistedRestore = true)
        return try {
            block().also { syncUpdatedFdmCookies(accountId, api) }
        } catch (e: FdmApi.FdmException) {
            if (!e.isAuth) throw e
            api.clearSession()
            ensureAccountSession(accountId, api, allowPersistedRestore = false)
            block().also { syncUpdatedFdmCookies(accountId, api) }
        }
    }

    /** 若辅导猫响应通过 Set-Cookie 滚动刷新了会话 Cookie，及时写回本机加密存储 */
    private suspend fun syncUpdatedFdmCookies(accountId: String, api: FdmApi) {
        val freshBundle = api.exportFdmCookieBundle()
        if (freshBundle.isBlank() || HeadlessCasRefresher.extractCookieValue(freshBundle, "MOD_AUTH_CAS").isNullOrBlank()) {
            return
        }
        val current = store.getAccount(accountId) ?: return
        if (freshBundle != current.fdmModAuthCas) {
            store.updateAccountFdmCookies(accountId, modAuthCas = freshBundle)
        }
    }

    private suspend fun isSingleCasAccount(): Boolean =
        store.listAccounts().count { it.authMode == AuthMode.CAS_WEB_ZERO_CONFLICT } <= 1

    private suspend fun ensureAccountSession(
        accountId: String,
        api: FdmApi,
        allowPersistedRestore: Boolean,
    ) {
        if (api.hasSession()) return
        val session = store.getAccount(accountId) ?: throw FdmApi.FdmException("账号不存在或未登录", isAuth = false)
        if (!session.isLoggedIn) throw FdmApi.FdmException("账号未登录", isAuth = false)

        if (allowPersistedRestore && session.fdmModAuthCas.isNotBlank()) {
            api.restoreModAuthCas(session.fdmModAuthCas)
            if (api.hasSession()) return
        }

        when (session.authMode) {
            AuthMode.CAS_WEB_ZERO_CONFLICT -> {
                if (casRefresher != null) {
                    val preserveNative = isSingleCasAccount()
                    when (
                        val refreshed = casRefresher.refresh(
                            ssoCookieBundle = session.casTgc,
                            expiredModAuthCas = session.fdmModAuthCas,
                            preserveNativeCookies = preserveNative,
                        )
                    ) {
                        is CasRefreshResult.Success -> {
                            api.restoreModAuthCas(refreshed.fdmCookieBundle)
                            store.updateAccountFdmCookies(
                                accountId = session.id,
                                modAuthCas = refreshed.fdmCookieBundle,
                                casTgc = refreshed.ssoCookieSnapshot,
                                ssoTouchAt = clock(),
                                diagnostic = refreshed.trace,
                            )
                        }

                        is CasRefreshResult.SessionExpired -> {
                            store.updateAccountCasDiagnostics(session.id, diagnostic = refreshed.trace)
                            throw FdmApi.CasSessionExpiredException(
                                "${session.displayName} 的 CAS 会话已过期，请打开薇薇签到点「刷新当前授权」补登（不影响兰大 App）",
                            )
                        }

                        is CasRefreshResult.TransientFailure -> {
                            store.updateAccountCasDiagnostics(session.id, diagnostic = refreshed.trace)
                            throw IOException("CAS 自动续期临时受阻：${refreshed.reason}")
                        }
                    }
                } else {
                    val (freshMod, freshTgc) = api.fdmLoginWithCasTgc(session.casTgc)
                    store.updateAccountFdmCookies(
                        accountId = session.id,
                        modAuthCas = freshMod,
                        casTgc = freshTgc,
                        ssoTouchAt = clock(),
                    )
                }
            }

            AuthMode.LZU_GATEWAY -> {
                val firstMod = runCatching {
                    api.fdmLogin(session.loginToken, session.gatewayToken, gatewayApi)
                }
                if (firstMod.isSuccess) {
                    store.updateAccountFdmCookies(session.id, firstMod.getOrThrow())
                    return
                }
                val err = firstMod.exceptionOrNull()
                if (err is IOException) throw err

                if (session.password.isBlank()) {
                    throw FdmApi.FdmException("登录凭证已过期且未保存密码，请打开薇薇签到重新登录", isAuth = false)
                }
                val devId = session.deviceId.ifBlank { store.ensureDeviceId() }
                when (val relogin = gatewayApi.loginV2(session.username, session.password, devId, appOs = session.gatewayAppOs)) {
                    is GatewayLoginResult.Success -> {
                        store.updateAccountTokens(session.id, relogin.loginToken, relogin.gatewayToken)
                        val refreshedMod = api.fdmLogin(relogin.loginToken, relogin.gatewayToken, gatewayApi)
                        store.updateAccountFdmCookies(session.id, refreshedMod)
                    }
                    is GatewayLoginResult.NeedSms -> {
                        throw NeedSmsException(relogin.sessionId, "${session.displayName} 需要短信验证，请打开薇薇签到处理")
                    }
                    is GatewayLoginResult.Failure -> {
                        if (relogin.isNetwork) throw IOException(relogin.message)
                        throw FdmApi.FdmException("静默重登失败：${relogin.message}", isAuth = false)
                    }
                }
            }
        }
    }

    private fun todayString(nowMillis: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMillis))
}

class NeedSmsException(val sessionId: String, message: String) : Exception(message)
