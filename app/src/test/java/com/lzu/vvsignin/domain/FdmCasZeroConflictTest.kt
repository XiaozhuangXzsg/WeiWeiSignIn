package com.lzu.vvsignin.domain

import com.lzu.vvsignin.data.network.CasSessionRefresher
import com.lzu.vvsignin.data.network.FdmApi
import com.lzu.vvsignin.data.network.HeadlessCasRefresher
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

class FdmCasZeroConflictTest {

    private lateinit var gatewayServer: MockWebServer
    private lateinit var fdmServer: MockWebServer

    private class MemStore(var session: AuthSession) : CredentialStore {
        override suspend fun getSession(): AuthSession = session
        override suspend fun ensureDeviceId(): String = "dev-1"
        override suspend fun saveSession(session: AuthSession) { this.session = session }
        override suspend fun updateTokens(loginToken: String, gatewayToken: String, studentName: String?) {}
        override suspend fun updateFdmCookies(modAuthCas: String, casTgc: String?, studentName: String?) {
            session = session.copy(fdmModAuthCas = modAuthCas, casTgc = casTgc ?: session.casTgc)
        }
        override suspend fun clearSession() { session = AuthSession() }
        override suspend fun getSettings(): AppSettings = AppSettings()
        override suspend fun markSuccessDate(yyyyMmDd: String) {}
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

    @Test
    fun casModeRenewsExpiredModAuthCasViaCastgcWithZeroGatewayCalls() = runTest {
        val gatewayCalls = AtomicInteger(0)
        gatewayServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                gatewayCalls.incrementAndGet()
                return MockResponse().setResponseCode(500)
            }
        }

        val origin = fdmServer.url("").toString().trimEnd('/')
        val encodedSvc = URLEncoder.encode("$origin/iap/loginSuccess?sessionToken=t1", "UTF-8")
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        fdmServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                val cookie = request.getHeader("Cookie").orEmpty()
                return when {
                    p.endsWith("/getStuAttendacesInOneDay") -> {
                        if (cookie.contains("MOD_AUTH_CAS=fresh-cas-cookie")) {
                            MockResponse().setResponseCode(200).setBody(
                                """{"code":"0","datas":{"signedTasks":[{"stuSignWid":"1","signInstanceWid":"99","signWid":"1","taskName":"本科生晚点名","senderUserName":"辅导员","singleTaskBeginTime":"$today 21:00","singleTaskEndTime":"$today 23:00","rateSignDate":"$today","late":"0"}],"unSignedTasks":[]}}""",
                            )
                        } else {
                            // 模拟旧 MOD_AUTH_CAS 已失效
                            MockResponse().setResponseCode(200).setBody("""{"code":"0","datas":{"WEC-HASLOGIN":false}}""")
                        }
                    }
                    p == "/wec-counselor-attendance-apps/student/mobileStudent/index.html" ->
                        MockResponse().setResponseCode(302).addHeader("Location", "/iap/login")
                    p == "/iap/login" ->
                        MockResponse().setResponseCode(302).addHeader("Location", "$origin/sso/login?service=$encodedSvc")
                    p.startsWith("/sso/login") -> {
                        if (cookie.contains("CASTGC=valid-tgc-888")) {
                            MockResponse().setResponseCode(302)
                                .addHeader("Location", "$origin/iap/loginSuccess?sessionToken=t1&ticket=ST-cas-ok")
                        } else {
                            MockResponse().setResponseCode(200).setBody("<html>login form</html>")
                        }
                    }
                    p.startsWith("/iap/loginSuccess") ->
                        MockResponse().setResponseCode(302)
                            .addHeader("Location", "/wec-counselor-attendance-apps/student/mobileStudent/index.html?ticket=ok")
                    p.startsWith("/wec-counselor-attendance-apps/student/mobileStudent/index.html?ticket=ok") ->
                        MockResponse().setResponseCode(200)
                            .addHeader("Set-Cookie", "MOD_AUTH_CAS=fresh-cas-cookie; Path=/")
                            .setBody("ok")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val store = MemStore(
            AuthSession(
                authMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
                fdmModAuthCas = "stale-cookie",
                casTgc = "valid-tgc-888",
            ),
        )
        val engine = SignInEngine(
            store = store,
            gatewayApi = LzuGatewayApi(baseUrl = gatewayServer.url("").toString().trimEnd('/')),
            fdmApi = FdmApi(baseUrl = "$origin/wec-counselor-attendance-apps"),
            locationResolver = object : SignLocationResolver {
                override suspend fun resolve(fences: List<FdmFence>, mode: LocationMode) =
                    ResolvedLocation(104.1563, 35.9432, "榆中校区", "真实定位", true)
            },
            photoProvider = object : PhotoProvider { override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String) = null },
            historySink = object : HistorySink { override suspend fun append(entry: SignHistoryEntry) {} },
        )

        val outcome = engine.runSignIn("定时闹钟")
        assertTrue("Expected AlreadySigned after silent CASTGC renewal, got $outcome", outcome is SignRunOutcome.AlreadySigned)
        assertEquals("Zero-conflict CAS mode must NEVER call LZU gateway", 0, gatewayCalls.get())
        assertEquals("fresh-cas-cookie", store.session.fdmModAuthCas)
    }

    @Test
    fun expiredCastgcReturnsNeedCasReloginWithoutTouchingGateway() = runTest {
        val gatewayCalls = AtomicInteger(0)
        gatewayServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                gatewayCalls.incrementAndGet()
                return MockResponse().setResponseCode(500)
            }
        }

        val origin = fdmServer.url("").toString().trimEnd('/')
        val encodedSvc = URLEncoder.encode("$origin/iap/loginSuccess?sessionToken=t2", "UTF-8")

        fdmServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p == "/wec-counselor-attendance-apps/student/mobileStudent/index.html" ->
                        MockResponse().setResponseCode(302).addHeader("Location", "/iap/login")
                    p == "/iap/login" ->
                        MockResponse().setResponseCode(302).addHeader("Location", "$origin/sso/login?service=$encodedSvc")
                    p.startsWith("/sso/login") ->
                        MockResponse().setResponseCode(200).setBody("<html>please login</html>")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val store = MemStore(
            AuthSession(
                authMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
                fdmModAuthCas = "",
                casTgc = "expired-tgc",
            ),
        )
        val engine = SignInEngine(
            store = store,
            gatewayApi = LzuGatewayApi(baseUrl = gatewayServer.url("").toString().trimEnd('/')),
            fdmApi = FdmApi(baseUrl = "$origin/wec-counselor-attendance-apps"),
            locationResolver = object : SignLocationResolver {
                override suspend fun resolve(fences: List<FdmFence>, mode: LocationMode) =
                    ResolvedLocation(104.1563, 35.9432, "榆中校区", "真实定位", true)
            },
            photoProvider = object : PhotoProvider { override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String) = null },
            historySink = object : HistorySink { override suspend fun append(entry: SignHistoryEntry) {} },
        )

        val outcome = engine.runSignIn("定时闹钟")
        assertTrue("Expected NeedCasRelogin, got $outcome", outcome is SignRunOutcome.NeedCasRelogin)
        assertEquals(0, gatewayCalls.get())
    }

    @Test
    fun headlessCasRefresherRecoversExpiredSessionAndPersistsFreshCookies() = runTest {
        val origin = fdmServer.url("").toString().trimEnd('/')
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        fdmServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val cookie = request.getHeader("Cookie").orEmpty()
                return if (cookie.contains("MOD_AUTH_CAS=headless-fresh-999")) {
                    MockResponse().setResponseCode(200).setBody(
                        """{"code":"0","datas":{"signedTasks":[{"stuSignWid":"1","signInstanceWid":"99","signWid":"1","taskName":"本科生晚点名","senderUserName":"辅导员","singleTaskBeginTime":"$today 21:00","singleTaskEndTime":"$today 23:00","rateSignDate":"$today","late":"0"}],"unSignedTasks":[]}}""",
                    )
                } else {
                    MockResponse().setResponseCode(200).setBody("""{"code":"0","datas":{"WEC-HASLOGIN":false}}""")
                }
            }
        }

        val store = MemStore(
            AuthSession(
                authMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
                fdmModAuthCas = "expired-old",
                casTgc = "TGC=abc123; waf_tok=xyz",
            ),
        )
        val fakeRefresher = object : CasSessionRefresher {
            override suspend fun refresh(ssoCookieBundle: String): Pair<String, String>? {
                val parsed = HeadlessCasRefresher.parseCookiePairs(ssoCookieBundle)
                assertEquals("abc123", parsed["TGC"])
                assertEquals("xyz", parsed["waf_tok"])
                return "headless-fresh-999" to "TGC=abc123; waf_tok=refreshed"
            }
        }

        val engine = SignInEngine(
            store = store,
            gatewayApi = LzuGatewayApi(baseUrl = gatewayServer.url("").toString().trimEnd('/')),
            fdmApi = FdmApi(baseUrl = "$origin/wec-counselor-attendance-apps"),
            locationResolver = object : SignLocationResolver {
                override suspend fun resolve(fences: List<FdmFence>, mode: LocationMode) =
                    ResolvedLocation(104.1563, 35.9432, "榆中校区", "真实定位", true)
            },
            photoProvider = object : PhotoProvider { override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String) = null },
            historySink = object : HistorySink { override suspend fun append(entry: SignHistoryEntry) {} },
            casRefresher = fakeRefresher,
        )

        val outcome = engine.runSignIn("定时闹钟")
        assertTrue("Expected AlreadySigned after headless refresh, got $outcome", outcome is SignRunOutcome.AlreadySigned)
        assertEquals("headless-fresh-999", store.session.fdmModAuthCas)
        assertEquals("TGC=abc123; waf_tok=refreshed", store.session.casTgc)
    }
}
