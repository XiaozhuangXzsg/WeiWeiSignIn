package com.lzu.vvsignin.domain

import com.lzu.vvsignin.data.network.FdmApi
import com.lzu.vvsignin.data.network.LzuCrypto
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
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class SignInEngineTest {

    private lateinit var gatewayServer: MockWebServer
    private lateinit var fdmServer: MockWebServer

    private class FakeCredentialStore(
        var session: AuthSession = AuthSession(
            authMode = AuthMode.LZU_GATEWAY,
            username = "320220900001",
            password = "secret",
            deviceId = "dev-fixed",
            loginToken = "lt1",
            gatewayToken = "gt1",
            studentName = "测试同学",
        ),
        var settings: AppSettings = AppSettings(),
    ) : CredentialStore {
        var markedDate: String = ""
        override suspend fun getSession(): AuthSession = session
        override suspend fun ensureDeviceId(): String = session.deviceId.ifBlank { "dev-fixed" }
        override suspend fun saveSession(session: AuthSession) { this.session = session }
        override suspend fun updateTokens(loginToken: String, gatewayToken: String, studentName: String?) {
            session = session.copy(loginToken = loginToken, gatewayToken = gatewayToken)
        }
        override suspend fun updateFdmCookies(modAuthCas: String, casTgc: String?, studentName: String?) {
            session = session.copy(
                fdmModAuthCas = modAuthCas,
                casTgc = casTgc ?: session.casTgc,
            )
        }
        override suspend fun clearSession() { session = AuthSession() }
        override suspend fun getSettings(): AppSettings = settings
        override suspend fun markSuccessDate(yyyyMmDd: String) { markedDate = yyyyMmDd }
    }

    private class FakeHistorySink : HistorySink {
        val entries = mutableListOf<SignHistoryEntry>()
        override suspend fun append(entry: SignHistoryEntry) { entries.add(entry) }
    }

    private class FixedLocationResolver : SignLocationResolver {
        override suspend fun resolve(fences: List<FdmFence>, mode: LocationMode): ResolvedLocation =
            ResolvedLocation(104.1563, 35.9432, "甘肃省兰州市榆中县夏官营镇", "真实定位", true)
    }

    @Before
    fun setUp() {
        gatewayServer = MockWebServer().apply { start() }
        fdmServer = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        gatewayServer.shutdown()
        fdmServer.shutdown()
    }

    private fun setupNormalLoginChain(
        fdmOrigin: String,
        validationTriggers: Boolean = false,
        requirePhoto: Boolean = false,
        alreadySigned: Boolean = false,
        submitCount: AtomicInteger = AtomicInteger(0),
    ) {
        val loginSuccessSvc = "$fdmOrigin/iap/loginSuccess?sessionToken=s-tok"
        val encodedSvc = URLEncoder.encode(loginSuccessSvc, "UTF-8")

        gatewayServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.startsWith("/eusp-unify-terminal/app-user/getSt") == true) {
                    val plain = """{"code":1,"message":"ok","data":"ST-12345"}"""
                    return MockResponse().setResponseCode(200).setBody(LzuCrypto.encryptToHex(plain))
                }
                return MockResponse().setResponseCode(404)
            }
        }

        val now = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val taskJson = """{
            "stuSignWid":"1","signInstanceWid":"14052","signWid":"200549601",
            "taskName":"本科生晚点名","senderUserName":"辅导员",
            "singleTaskBeginTime":"$now 00:00","singleTaskEndTime":"$now 23:59",
            "rateSignDate":"$now","late":"0"
        }"""

        fdmServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/wec-counselor-attendance-apps/student/mobileStudent/index.html" ->
                        MockResponse().setResponseCode(302).addHeader("Location", "/iap/login")
                    path == "/iap/login" ->
                        MockResponse().setResponseCode(302).addHeader("Location", "$fdmOrigin/sso/login?service=$encodedSvc")
                    path.startsWith("/iap/loginSuccess") ->
                        MockResponse().setResponseCode(302).addHeader("Location", "/wec-counselor-attendance-apps/student/mobileStudent/index.html?ticket=ok")
                    path.startsWith("/wec-counselor-attendance-apps/student/mobileStudent/index.html?ticket=ok") ->
                        MockResponse().setResponseCode(200).addHeader("Set-Cookie", "MOD_AUTH_CAS=valid; Path=/").setBody("ok")
                    path.endsWith("/getStuAttendacesInOneDay") -> {
                        val body = if (alreadySigned) {
                            """{"code":"0","datas":{"signedTasks":[$taskJson],"unSignedTasks":[]}}"""
                        } else {
                            """{"code":"0","datas":{"signedTasks":[],"unSignedTasks":[$taskJson]}}"""
                        }
                        MockResponse().setResponseCode(200).setBody(body)
                    }
                    path.endsWith("/detailSignInstance") -> {
                        val isPhotoVal = if (requirePhoto) 1 else 0
                        val body = """{"code":"0","datas":{
                            "signMode":0,"isPhoto":$isPhotoVal,"signCondition":0,
                            "signInstanceWid":"14052","taskName":"本科生晚点名","senderUserName":"辅导员",
                            "singleTaskBeginTime":"$now 00:00","singleTaskEndTime":"$now 23:59",
                            "signPlaceSelected":[{"address":"甘肃省兰州市榆中县夏官营镇","longitude":"104.1563","latitude":"35.9432","radius":"300"}]
                        }}"""
                        MockResponse().setResponseCode(200).setBody(body)
                    }
                    path.endsWith("/checkValidation") ->
                        MockResponse().setResponseCode(200).setBody("""{"code":"0","datas":{"validation":$validationTriggers}}""")
                    path.endsWith("/submitSign") -> {
                        submitCount.incrementAndGet()
                        MockResponse().setResponseCode(200).setBody("""{"code":"0","datas":{}}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
    }

    @Test
    fun pureLocationSignInSucceedsAndMarksToday() = runTest {
        val fdmOrigin = fdmServer.url("").toString().trimEnd('/')
        val submits = AtomicInteger(0)
        setupNormalLoginChain(fdmOrigin, submitCount = submits)

        val store = FakeCredentialStore()
        val history = FakeHistorySink()
        val engine = SignInEngine(
            store = store,
            gatewayApi = LzuGatewayApi(baseUrl = gatewayServer.url("").toString().trimEnd('/')),
            fdmApi = FdmApi(baseUrl = "$fdmOrigin/wec-counselor-attendance-apps"),
            locationResolver = FixedLocationResolver(),
            photoProvider = object : PhotoProvider { override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String) = null },
            historySink = history,
        )

        val outcome = engine.runSignIn("定时闹钟")
        assertTrue("Expected Success, got $outcome", outcome is SignRunOutcome.Success)
        assertEquals(1, submits.get())
        assertTrue(store.markedDate.isNotBlank())
        assertEquals(1, history.entries.size)
    }

    @Test
    fun validationChallengeBlocksAutoSubmit() = runTest {
        val fdmOrigin = fdmServer.url("").toString().trimEnd('/')
        val submits = AtomicInteger(0)
        setupNormalLoginChain(fdmOrigin, validationTriggers = true, submitCount = submits)

        val engine = SignInEngine(
            store = FakeCredentialStore(),
            gatewayApi = LzuGatewayApi(baseUrl = gatewayServer.url("").toString().trimEnd('/')),
            fdmApi = FdmApi(baseUrl = "$fdmOrigin/wec-counselor-attendance-apps"),
            locationResolver = FixedLocationResolver(),
            photoProvider = object : PhotoProvider { override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String) = null },
            historySink = FakeHistorySink(),
        )

        val outcome = engine.runSignIn("定时闹钟")
        assertTrue("Expected ManualRequired, got $outcome", outcome is SignRunOutcome.ManualRequired)
        assertEquals("Must not submit when checkValidation=true", 0, submits.get())
    }

    @Test
    fun alreadySignedTaskIsSkippedWithoutSubmit() = runTest {
        val fdmOrigin = fdmServer.url("").toString().trimEnd('/')
        val submits = AtomicInteger(0)
        setupNormalLoginChain(fdmOrigin, alreadySigned = true, submitCount = submits)

        val engine = SignInEngine(
            store = FakeCredentialStore(),
            gatewayApi = LzuGatewayApi(baseUrl = gatewayServer.url("").toString().trimEnd('/')),
            fdmApi = FdmApi(baseUrl = "$fdmOrigin/wec-counselor-attendance-apps"),
            locationResolver = FixedLocationResolver(),
            photoProvider = object : PhotoProvider { override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String) = null },
            historySink = FakeHistorySink(),
        )

        val outcome = engine.runSignIn("兜底巡检")
        assertTrue(outcome is SignRunOutcome.AlreadySigned)
        assertEquals(0, submits.get())
    }

    @Test
    fun photoRequiredWithoutLibraryAlertsManually() = runTest {
        val fdmOrigin = fdmServer.url("").toString().trimEnd('/')
        val submits = AtomicInteger(0)
        setupNormalLoginChain(fdmOrigin, requirePhoto = true, submitCount = submits)

        val engine = SignInEngine(
            store = FakeCredentialStore(),
            gatewayApi = LzuGatewayApi(baseUrl = gatewayServer.url("").toString().trimEnd('/')),
            fdmApi = FdmApi(baseUrl = "$fdmOrigin/wec-counselor-attendance-apps"),
            locationResolver = FixedLocationResolver(),
            photoProvider = object : PhotoProvider { override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String) = null },
            historySink = FakeHistorySink(),
        )

        val outcome = engine.runSignIn("定时闹钟")
        assertTrue(outcome is SignRunOutcome.ManualRequired)
        assertEquals(0, submits.get())
    }

    @Test
    fun silentReloginTriggersNeedSmsStopsImmediately() = runTest {
        val fdmOrigin = fdmServer.url("").toString().trimEnd('/')
        val encodedSvc = URLEncoder.encode("$fdmOrigin/iap/loginSuccess?sessionToken=s", "UTF-8")

        gatewayServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p.startsWith("/eusp-unify-terminal/app-user/getSt") -> {
                        val expired = """{"code":0,"message":"token expired","data":""}"""
                        MockResponse().setResponseCode(200).setBody(LzuCrypto.encryptToHex(expired))
                    }
                    p.startsWith("/eusp-unify-terminal/app-user/loginV2") -> {
                        val needSms = """{"code":20001,"message":"需要短信验证","data":{"session_id":"sms-7788"}}"""
                        MockResponse().setResponseCode(200).setBody(LzuCrypto.encryptToHex(needSms))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        fdmServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p == "/wec-counselor-attendance-apps/student/mobileStudent/index.html" ->
                        MockResponse().setResponseCode(302).addHeader("Location", "/iap/login")
                    p == "/iap/login" ->
                        MockResponse().setResponseCode(302).addHeader("Location", "$fdmOrigin/sso/login?service=$encodedSvc")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val engine = SignInEngine(
            store = FakeCredentialStore(),
            gatewayApi = LzuGatewayApi(baseUrl = gatewayServer.url("").toString().trimEnd('/')),
            fdmApi = FdmApi(baseUrl = "$fdmOrigin/wec-counselor-attendance-apps"),
            locationResolver = FixedLocationResolver(),
            photoProvider = object : PhotoProvider { override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String) = null },
            historySink = FakeHistorySink(),
        )

        val outcome = engine.runSignIn("定时闹钟")
        assertTrue("Expected NeedSmsVerification, got $outcome", outcome is SignRunOutcome.NeedSmsVerification)
        assertEquals("sms-7788", (outcome as SignRunOutcome.NeedSmsVerification).sessionId)
    }
}
