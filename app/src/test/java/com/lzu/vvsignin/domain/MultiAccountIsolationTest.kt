package com.lzu.vvsignin.domain

import com.lzu.vvsignin.data.network.FdmApi
import com.lzu.vvsignin.data.network.LzuGatewayApi
import com.lzu.vvsignin.data.network.model.FdmFence
import com.lzu.vvsignin.data.storage.AppSettings
import com.lzu.vvsignin.data.storage.AuthMode
import com.lzu.vvsignin.data.storage.AuthSession
import com.lzu.vvsignin.data.storage.CredentialStore
import com.lzu.vvsignin.data.storage.HistorySink
import com.lzu.vvsignin.data.storage.LocationMode
import com.lzu.vvsignin.data.storage.PhotoPickMode
import com.lzu.vvsignin.data.storage.PhotoProvider
import com.lzu.vvsignin.data.storage.SignHistoryEntry
import com.lzu.vvsignin.data.storage.SignLogStatus
import com.lzu.vvsignin.widget.WidgetStateCalculator
import com.lzu.vvsignin.widget.WidgetVisualMode
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MultiAccountIsolationTest {

    private lateinit var server: MockWebServer

    private class MultiMemStore(initial: List<AuthSession>) : CredentialStore {
        val list = initial.toMutableList()
        var activeId = initial.firstOrNull()?.id.orEmpty()

        override suspend fun listAccounts(): List<AuthSession> = list.toList()
        override suspend fun getAccount(accountId: String): AuthSession? = list.firstOrNull { it.id == accountId }
        override suspend fun getSession(): AuthSession = list.firstOrNull { it.id == activeId } ?: list.firstOrNull() ?: AuthSession()
        override suspend fun ensureDeviceId(): String = "dev-test"
        override suspend fun saveSession(session: AuthSession) { upsertAccount(session, true) }
        override suspend fun upsertAccount(account: AuthSession, makeActive: Boolean) {
            val idx = list.indexOfFirst { it.id == account.id }
            if (idx >= 0) list[idx] = account else list.add(account)
            if (makeActive) activeId = account.id
        }
        override suspend fun removeAccount(accountId: String) { list.removeAll { it.id == accountId } }
        override suspend fun updateTokens(loginToken: String, gatewayToken: String, studentName: String?) {}
        override suspend fun updateFdmCookies(modAuthCas: String, casTgc: String?, studentName: String?) {}
        override suspend fun updateAccountFdmCookies(
            accountId: String,
            modAuthCas: String,
            casTgc: String?,
            studentName: String?,
            ssoTouchAt: Long?,
            diagnostic: String?,
        ) {
            val idx = list.indexOfFirst { it.id == accountId }
            if (idx >= 0) {
                list[idx] = list[idx].copy(
                    fdmModAuthCas = modAuthCas,
                    casTgc = casTgc ?: list[idx].casTgc,
                    lastSsoTouchAt = ssoTouchAt ?: list[idx].lastSsoTouchAt,
                    lastRefreshDiagnostic = diagnostic ?: list[idx].lastRefreshDiagnostic,
                )
            }
        }
        override suspend fun markSuccessDate(yyyyMmDd: String) {}
        override suspend fun markAccountSuccessDate(accountId: String, yyyyMmDd: String) {
            val idx = list.indexOfFirst { it.id == accountId }
            if (idx >= 0) list[idx] = list[idx].copy(lastSuccessDate = yyyyMmDd, lastSuccessTime = "21:05")
        }
        override suspend fun clearSession() { list.clear() }
        override suspend fun getSettings(): AppSettings = AppSettings()
    }

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun twoAccountsUseIsolatedCookiesAndOneValidationChallengeDoesNotBlockTheOther() = runTest {
        val origin = server.url("").toString().trimEnd('/')
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val submittedCookies = mutableListOf<String>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                val cookie = request.getHeader("Cookie").orEmpty()
                val isAccA = cookie.contains("MOD_AUTH_CAS=COOKIE_A")
                val isAccB = cookie.contains("MOD_AUTH_CAS=COOKIE_B")
                if (!isAccA && !isAccB) return MockResponse().setResponseCode(302).addHeader("Location", "/login")

                val wid = if (isAccA) "1001" else "2002"
                val taskJson = """{"stuSignWid":"$wid","signInstanceWid":"$wid","signWid":"9","taskName":"本科生晚点名","senderUserName":"辅导员","singleTaskBeginTime":"$today 00:00","singleTaskEndTime":"$today 23:59","rateSignDate":"$today","late":"0"}"""

                return when {
                    p.endsWith("/getStuAttendacesInOneDay") ->
                        MockResponse().setResponseCode(200).setBody("""{"code":"0","datas":{"signedTasks":[],"unSignedTasks":[$taskJson]}}""")
                    p.endsWith("/detailSignInstance") ->
                        MockResponse().setResponseCode(200).setBody(
                            """{"code":"0","datas":{"signMode":0,"isPhoto":0,"signCondition":0,"signInstanceWid":"$wid","taskName":"本科生晚点名","senderUserName":"辅导员","singleTaskBeginTime":"$today 00:00","singleTaskEndTime":"$today 23:59","signPlaceSelected":[{"address":"榆中宿舍","longitude":"104.1563","latitude":"35.9432","radius":"300"}]}}""",
                        )
                    p.endsWith("/checkValidation") -> {
                        // 账号 A 触发风控验证，账号 B 正常通过
                        val trigger = isAccA
                        MockResponse().setResponseCode(200).setBody("""{"code":"0","datas":{"validation":$trigger}}""")
                    }
                    p.endsWith("/submitSign") -> {
                        submittedCookies.add(cookie)
                        MockResponse().setResponseCode(200).setBody("""{"code":"0","datas":{}}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val accA = AuthSession(id = "acc-a", authMode = AuthMode.CAS_WEB_ZERO_CONFLICT, studentName = "甲同学", fdmModAuthCas = "COOKIE_A", autoEnabled = true)
        val accB = AuthSession(id = "acc-b", authMode = AuthMode.CAS_WEB_ZERO_CONFLICT, studentName = "乙同学", fdmModAuthCas = "COOKIE_B", autoEnabled = true)
        val accDisabled = AuthSession(id = "acc-c", authMode = AuthMode.CAS_WEB_ZERO_CONFLICT, studentName = "丙同学", fdmModAuthCas = "COOKIE_C", autoEnabled = false)

        val store = MultiMemStore(listOf(accA, accB, accDisabled))
        val history = mutableListOf<SignHistoryEntry>()
        val engine = SignInEngine(
            store = store,
            gatewayApi = LzuGatewayApi(baseUrl = origin),
            fdmApi = FdmApi(baseUrl = "$origin/wec-counselor-attendance-apps"),
            locationResolver = object : SignLocationResolver {
                override suspend fun resolve(fences: List<FdmFence>, mode: LocationMode) =
                    ResolvedLocation(104.1563, 35.9432, "榆中宿舍", "真实定位", true)
            },
            photoProvider = object : PhotoProvider { override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String) = null },
            historySink = object : HistorySink { override suspend fun append(entry: SignHistoryEntry) { history.add(entry) } },
            fdmApiFactory = { FdmApi(baseUrl = "$origin/wec-counselor-attendance-apps") },
            interAccountDelayMs = { 0L },
        )

        val report = engine.runSignInForAllEnabled("定时闹钟")
        assertEquals(2, report.items.size)
        assertEquals(SignLogStatus.MANUAL_REQUIRED, report.items[0].outcome.status)
        assertEquals(SignLogStatus.SUCCESS, report.items[1].outcome.status)

        // 仅账号 B 提交成功且带的是独立 COOKIE_B，绝不携带 COOKIE_A
        assertEquals(1, submittedCookies.size)
        assertTrue(submittedCookies[0].contains("COOKIE_B"))
        assertTrue(!submittedCookies[0].contains("COOKIE_A"))

        // 验证多账号桌面小组件状态准确汇总为「已签 1/2」
        val widgetState = WidgetStateCalculator.computeForAccounts(
            accounts = store.listAccounts(),
            todayDate = today,
            scheduleTime = "21:05",
            isRunning = false,
            latestTodayStatus = report.overallStatus,
        )
        assertEquals(WidgetVisualMode.PENDING, widgetState.mode)
        assertEquals("已签 1/2", widgetState.title2x1)
        assertEquals("待签 1/2", widgetState.label1x1)
    }
}
