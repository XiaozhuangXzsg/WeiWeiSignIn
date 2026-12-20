package com.lzu.vvsignin.domain

import com.lzu.vvsignin.data.network.FdmApi
import com.lzu.vvsignin.data.network.LzuGatewayApi
import com.lzu.vvsignin.data.network.model.FdmCategory
import com.lzu.vvsignin.data.network.model.FdmTask
import com.lzu.vvsignin.data.network.model.GatewayLoginResult
import com.lzu.vvsignin.data.storage.AuthMode
import com.lzu.vvsignin.data.storage.CredentialStore
import com.lzu.vvsignin.data.storage.HistorySink
import com.lzu.vvsignin.data.storage.PhotoProvider
import com.lzu.vvsignin.data.storage.SignHistoryEntry
import com.lzu.vvsignin.data.storage.SignLogStatus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    data class NoActiveTask(val reason: String) : SignRunOutcome {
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

/**
 * 薇薇签到核心打卡编排引擎：
 * - 双轨无冲突会话管理：优先直接复用持久化 MOD_AUTH_CAS（平时零调兰大 App 网关）；
 *   CAS 模式下通过持久化 CASTGC 无感 302 续期，100% 不顶掉官方兰大 App；
 * - 遇到风控验证 / 短信二次认证 / CAS 过期立刻中止并上报，绝不尝试绕过任何验证码。
 */
class SignInEngine(
    private val store: CredentialStore,
    private val gatewayApi: LzuGatewayApi,
    private val fdmApi: FdmApi,
    private val locationResolver: SignLocationResolver,
    private val photoProvider: PhotoProvider,
    private val historySink: HistorySink,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private val runMutex = Mutex()
    private val sessionMutex = Mutex()

    /** 纯只读查询今日查寝任务列表（首页状态展示用，不触发提交） */
    suspend fun fetchTodayTasks(): Result<List<FdmTask>> = runCatching {
        withSessionRetry { fdmApi.runningTasks() }
    }

    /** 执行一次完整的自动/手动签到流程 */
    suspend fun runSignIn(triggerSource: String): SignRunOutcome = runMutex.withLock {
        val startMs = clock()
        var lastTaskName = ""
        var lastLocationSource = ""

        val outcome: SignRunOutcome = try {
            val session = store.getSession()
            if (!session.isLoggedIn) {
                SignRunOutcome.Failed("尚未登录，请先打开薇薇签到完成认证", shouldRetryLater = false)
            } else {
                val settings = store.getSettings()
                val tasks = withSessionRetry { fdmApi.runningTasks() }
                val now = clock()
                val signable = tasks.filter { it.isSignableAt(now) }
                    .distinctBy { it.signInstanceWid }

                when {
                    signable.isEmpty() -> {
                        val signed = tasks.filter { it.category == FdmCategory.SIGNED }
                        if (signed.isNotEmpty()) {
                            store.markSuccessDate(todayString(now))
                            lastTaskName = signed.joinToString("、") { it.taskName }
                            SignRunOutcome.AlreadySigned(signed.map { it.taskName })
                        } else {
                            val upcoming = tasks.filter { it.category == FdmCategory.UNSIGNED }
                            val msg = if (upcoming.isNotEmpty()) {
                                "今日有待签任务，但当前未到时段（${upcoming.first().timeRange}）"
                            } else {
                                "今日暂无晚点名查寝任务"
                            }
                            SignRunOutcome.NoActiveTask(msg)
                        }
                    }

                    else -> {
                        val signedNames = mutableListOf<String>()
                        var manualStop: SignRunOutcome.ManualRequired? = null

                        for (task in signable) {
                            lastTaskName = task.taskName
                            val detail = withSessionRetry {
                                fdmApi.detail(task.signInstanceWid, task.signWid)
                            }

                            val unsupported = detail.unsupportedHint
                            if (unsupported != null) {
                                manualStop = SignRunOutcome.ManualRequired(task.taskName, unsupported)
                                break
                            }

                            val needValidation = withSessionRetry { fdmApi.checkValidation() }
                            if (needValidation) {
                                manualStop = SignRunOutcome.ManualRequired(
                                    task.taskName,
                                    "辅导猫触发滑块/点选风控验证，请点击通知前往企业微信手动完成",
                                )
                                break
                            }

                            val resolvedLoc = locationResolver.resolve(detail.fences, settings.locationMode)
                            lastLocationSource = resolvedLoc.sourceLabel

                            val photoUrl = if (detail.isPhoto) {
                                val jpeg = photoProvider.pickPhotoJpeg(settings.photoPickMode, settings.fixedPhotoName)
                                if (jpeg == null) {
                                    manualStop = SignRunOutcome.ManualRequired(
                                        task.taskName,
                                        "今日任务要求拍照，但未在设置中预置宿舍兜底照片",
                                    )
                                    break
                                }
                                withSessionRetry { fdmApi.uploadPhoto(jpeg) }
                            } else {
                                ""
                            }

                            submitSignSafely(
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
                            store.markSuccessDate(todayString(clock()))
                            SignRunOutcome.Success(signedNames, lastLocationSource)
                        }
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
                triggerSource = triggerSource,
                status = outcome.status,
                taskName = lastTaskName,
                summary = outcome.summary,
                locationSource = lastLocationSource,
                durationMs = duration,
                detail = "触发=$triggerSource | 状态=${outcome.status} | 耗时=${duration}ms",
            ),
        )
        outcome
    }

    private suspend fun submitSignSafely(
        signInstanceWid: String,
        longitude: Double,
        latitude: Double,
        photoUrl: String,
        position: String,
    ) {
        try {
            withSessionRetry {
                fdmApi.submitSign(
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
                fdmApi.runningTasks().any {
                    it.signInstanceWid == signInstanceWid && it.category == FdmCategory.SIGNED
                }
            }.getOrDefault(false)
            if (!verifiedSigned) throw io
        }
    }

    private suspend fun <T> withSessionRetry(block: suspend () -> T): T {
        ensureSession(allowPersistedRestore = true)
        return try {
            block()
        } catch (e: FdmApi.FdmException) {
            if (!e.isAuth) throw e
            sessionMutex.withLock { fdmApi.clearSession() }
            ensureSession(allowPersistedRestore = false)
            block()
        }
    }

    private suspend fun ensureSession(allowPersistedRestore: Boolean) = sessionMutex.withLock {
        if (fdmApi.hasSession()) return@withLock
        val session = store.getSession()
        if (!session.isLoggedIn) throw FdmApi.FdmException("账号未登录", isAuth = false)

        // 1) 优先从本地加密持久化恢复 MOD_AUTH_CAS（平时零调网关、零顶号）
        if (allowPersistedRestore && session.fdmModAuthCas.isNotBlank()) {
            fdmApi.restoreModAuthCas(session.fdmModAuthCas)
            if (fdmApi.hasSession()) return@withLock
        }

        // 2) MOD_AUTH_CAS 缺失或服务端已判失效：按当前认证模式续期
        when (session.authMode) {
            AuthMode.CAS_WEB_ZERO_CONFLICT -> {
                val (freshMod, freshTgc) = fdmApi.fdmLoginWithCasTgc(session.casTgc)
                store.updateFdmCookies(modAuthCas = freshMod, casTgc = freshTgc)
            }

            AuthMode.LZU_GATEWAY -> {
                val firstMod = runCatching {
                    fdmApi.fdmLogin(session.loginToken, session.gatewayToken, gatewayApi)
                }
                if (firstMod.isSuccess) {
                    store.updateFdmCookies(firstMod.getOrThrow())
                    return@withLock
                }
                val err = firstMod.exceptionOrNull()
                if (err is IOException) throw err

                if (session.password.isBlank()) {
                    throw FdmApi.FdmException("登录凭证已过期且未保存密码，请打开薇薇签到重新登录", isAuth = false)
                }
                val devId = session.deviceId.ifBlank { store.ensureDeviceId() }
                when (val relogin = gatewayApi.loginV2(session.username, session.password, devId, appOs = session.gatewayAppOs)) {
                    is GatewayLoginResult.Success -> {
                        store.updateTokens(relogin.loginToken, relogin.gatewayToken)
                        val refreshedMod = fdmApi.fdmLogin(relogin.loginToken, relogin.gatewayToken, gatewayApi)
                        store.updateFdmCookies(refreshedMod)
                    }
                    is GatewayLoginResult.NeedSms -> {
                        throw NeedSmsException(relogin.sessionId, "兰大网关要求短信验证，请打开薇薇签到处理（或改用零冲突 CAS 模式）")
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
