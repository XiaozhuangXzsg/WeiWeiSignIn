package com.lzu.vvsignin.domain

import com.lzu.vvsignin.data.network.CasRefreshResult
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class FdmCasZeroConflictTest {

    private lateinit var gatewayServer: MockWebServer
    private lateinit var fdmServer: MockWebServer

    private class MemStore(vararg initial: AuthSession) : CredentialStore {
        val accounts = initial.toMutableList()
        var session: AuthSession
            get() = accounts.firstOrNull() ?: AuthSession()
            set(value) {
                if (accounts.isEmpty()) accounts.add(value) else accounts[0] = value
            }

        override suspend fun listAccounts(): List<AuthSession> = accounts.filter { it.isLoggedIn }
        override suspend fun getAccount(accountId: String): AuthSession? =
            accounts.firstOrNull { it.id == accountId } ?: accounts.firstOrNull()
        override suspend fun getSession(): AuthSession = session
        override suspend fun ensureDeviceId(): String = "dev-1"
        override suspend fun saveSession(session: AuthSession) { this.session = session }
        override suspend fun updateTokens(loginToken: String, gatewayToken: String, studentName: String?) {}
        override suspend fun updateFdmCookies(modAuthCas: String, casTgc: String?, studentName: String?) {
            session = session.copy(fdmModAuthCas = modAuthCas, casTgc = casTgc ?: session.casTgc)
        }
        override suspend fun updateAccountFdmCookies(
            accountId: String,
            modAuthCas: String,
            casTgc: String?,
            studentName: String?,
            ssoTouchAt: Long?,
            diagnostic: String?,
        ) {
            val idx = accounts.indexOfFirst { it.id == accountId }.takeIf { it >= 0 } ?: 0
            if (idx < accounts.size) {
                val cur = accounts[idx]
                accounts[idx] = cur.copy(
                    fdmModAuthCas = modAuthCas,
                    casTgc = if (!casTgc.isNullOrBlank()) casTgc else cur.casTgc,
                    studentName = if (!studentName.isNullOrBlank()) studentName else cur.studentName,
                    lastSsoTouchAt = ssoTouchAt ?: cur.lastSsoTouchAt,
                    lastRefreshDiagnostic = diagnostic ?: cur.lastRefreshDiagnostic,
                )
            }
        }
        override suspend fun updateAccountCasDiagnostics(
            accountId: String,
            ssoTouchAt: Long?,
            diagnostic: String,
        ) {
            val idx = accounts.indexOfFirst { it.id == accountId }.takeIf { it >= 0 } ?: 0
            if (idx < accounts.size) {
                val cur = accounts[idx]
                accounts[idx] = cur.copy(
                    lastSsoTouchAt = ssoTouchAt ?: cur.lastSsoTouchAt,
                    lastRefreshDiagnostic = diagnostic,
                )
            }
        }
        override suspend fun clearSession() { accounts.clear() }
        override suspend fun getSettings(): AppSettings = AppSettings()
        override suspend fun markSuccessDate(yyyyMmDd: String) {}
    }

    private fun buildEngine(
        store: CredentialStore,
        origin: String,
        casRefresher: CasSessionRefresher? = null,
        clock: () -> Long = { System.currentTimeMillis() },
    ): SignInEngine = SignInEngine(
        store = store,
        gatewayApi = LzuGatewayApi(baseUrl = gatewayServer.url("").toString().trimEnd('/')),
        fdmApi = FdmApi(baseUrl = "$origin/wec-counselor-attendance-apps"),
        locationResolver = object : SignLocationResolver {
            override suspend fun resolve(fences: List<FdmFence>, mode: LocationMode) =
                ResolvedLocation(104.1563, 35.9432, "榆中校区", "真实定位", true)
        },
        photoProvider = object : PhotoProvider { override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String) = null },
        historySink = object : HistorySink { override suspend fun append(entry: SignHistoryEntry) {} },
        clock = clock,
        casRefresher = casRefresher,
    )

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
        val engine = buildEngine(store, origin)

        val outcome = engine.runSignIn("定时闹钟")
        assertTrue("Expected AlreadySigned after silent CASTGC renewal, got $outcome", outcome is SignRunOutcome.AlreadySigned)
        assertEquals("Zero-conflict CAS mode must NEVER call LZU gateway", 0, gatewayCalls.get())
        assertEquals("fresh-cas-cookie", HeadlessCasRefresher.extractModAuthCasValue(store.session.fdmModAuthCas))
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
        val engine = buildEngine(store, origin)

        val outcome = engine.runSignIn("定时闹钟")
        assertTrue("Expected NeedCasRelogin, got $outcome", outcome is SignRunOutcome.NeedCasRelogin)
        assertEquals(0, gatewayCalls.get())
    }

    @Test
    fun headlessCasRefresherRecoversExpiredSessionWithNativeFlagAndPersistsFullBundle() = runTest {
        val origin = fdmServer.url("").toString().trimEnd('/')
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        fdmServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val cookie = request.getHeader("Cookie").orEmpty()
                return if (cookie.contains("MOD_AUTH_CAS=headless-fresh-999") && cookie.contains("_WEU=weu-888")) {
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
                id = "acc-single",
                authMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
                fdmModAuthCas = "expired-old",
                casTgc = "TGC=abc123; waf_tok=xyz",
            ),
        )
        val sawPreserveNative = AtomicBoolean(false)
        val fakeRefresher = object : CasSessionRefresher {
            override suspend fun refresh(
                ssoCookieBundle: String,
                expiredModAuthCas: String,
                preserveNativeCookies: Boolean,
            ): CasRefreshResult {
                sawPreserveNative.set(preserveNativeCookies)
                assertEquals("expired-old", expiredModAuthCas)
                val parsed = HeadlessCasRefresher.parseCookiePairs(ssoCookieBundle)
                assertEquals("abc123", parsed["TGC"])
                return CasRefreshResult.Success(
                    fdmCookieBundle = "MOD_AUTH_CAS=headless-fresh-999; _WEU=weu-888",
                    ssoCookieSnapshot = """{"https://sso.lzu.edu.cn/":"TGC=abc123"}""",
                    trace = "12-21 21:05 原生直通 续期成功",
                )
            }
        }

        val engine = buildEngine(store, origin, casRefresher = fakeRefresher, clock = { 1_700_000_000_000L })

        val outcome = engine.runSignIn("定时闹钟")
        assertTrue("Expected AlreadySigned after headless refresh, got $outcome", outcome is SignRunOutcome.AlreadySigned)
        assertTrue("Single CAS account must use preserveNativeCookies=true", sawPreserveNative.get())
        assertTrue(store.session.fdmModAuthCas.contains("MOD_AUTH_CAS=headless-fresh-999"))
        assertTrue(store.session.fdmModAuthCas.contains("_WEU=weu-888"))
        assertEquals(1_700_000_000_000L, store.session.lastSsoTouchAt)
        assertTrue(store.session.lastRefreshDiagnostic.contains("原生直通"))
    }

    @Test
    fun transientRefreshFailureDoesNotFalseAlertAsCasSessionExpired() = runTest {
        val origin = fdmServer.url("").toString().trimEnd('/')
        fdmServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("""{"code":"0","datas":{"WEC-HASLOGIN":false}}""")
        }

        val store = MemStore(
            AuthSession(
                id = "acc-1",
                authMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
                fdmModAuthCas = "stale",
                casTgc = "CASTGC=still-valid",
            ),
        )
        val timeoutRefresher = object : CasSessionRefresher {
            override suspend fun refresh(
                ssoCookieBundle: String,
                expiredModAuthCas: String,
                preserveNativeCookies: Boolean,
            ): CasRefreshResult = CasRefreshResult.TransientFailure(
                reason = "等待跳转超时(25s)",
                trace = "12-21 19:11 原生直通 等待跳转超时(25s) · 停留=sso.lzu.edu.cn/login",
            )
        }

        val engine = buildEngine(store, origin, casRefresher = timeoutRefresher)

        val health = engine.checkAccountHealth("acc-1")
        assertTrue("Transient timeout must be treated as retryable network flake, got $health", health is AccountHealthResult.Unhealthy && health.isNetwork)

        val signOutcome = engine.runSignIn("定时闹钟", "acc-1")
        assertTrue("Transient timeout during sign-in must be retryable Failed, got $signOutcome", signOutcome is SignRunOutcome.Failed && signOutcome.shouldRetryLater)
        assertTrue(store.session.lastRefreshDiagnostic.contains("等待跳转超时"))
    }

    @Test
    fun confirmedLoginFormExpiredTriggersNeedCasRelogin() = runTest {
        val origin = fdmServer.url("").toString().trimEnd('/')
        fdmServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("""{"code":"0","datas":{"WEC-HASLOGIN":false}}""")
        }

        val store = MemStore(
            AuthSession(
                id = "acc-1",
                authMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
                fdmModAuthCas = "stale",
                casTgc = "CASTGC=dead",
            ),
        )
        val expiredRefresher = object : CasSessionRefresher {
            override suspend fun refresh(
                ssoCookieBundle: String,
                expiredModAuthCas: String,
                preserveNativeCookies: Boolean,
            ): CasRefreshResult = CasRefreshResult.SessionExpired(
                trace = "12-21 19:11 原生直通 服务端返回登录页(sso.lzu.edu.cn/login)",
            )
        }

        val engine = buildEngine(store, origin, casRefresher = expiredRefresher)
        val health = engine.checkAccountHealth("acc-1")
        assertTrue("Confirmed login form must yield NeedCasRelogin, got $health", health is AccountHealthResult.NeedCasRelogin)
        assertTrue(store.session.lastRefreshDiagnostic.contains("服务端返回登录页"))
    }

    @Test
    fun multiCasAccountsDisableNativeCookieSharingAndIsolateSnapshots() = runTest {
        val origin = fdmServer.url("").toString().trimEnd('/')
        fdmServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val cookie = request.getHeader("Cookie").orEmpty()
                return if (cookie.contains("MOD_AUTH_CAS=multi-fresh")) {
                    MockResponse().setResponseCode(200).setBody("""{"code":"0","datas":{"rows":[{"month":"2026-12"}]}}""")
                } else {
                    MockResponse().setResponseCode(200).setBody("""{"code":"0","datas":{"WEC-HASLOGIN":false}}""")
                }
            }
        }

        val store = MemStore(
            AuthSession(id = "a1", authMode = AuthMode.CAS_WEB_ZERO_CONFLICT, fdmModAuthCas = "old1", casTgc = "CASTGC=t1"),
            AuthSession(id = "a2", authMode = AuthMode.CAS_WEB_ZERO_CONFLICT, fdmModAuthCas = "old2", casTgc = "CASTGC=t2"),
        )
        val preserveSeen = AtomicBoolean(true)
        val refresher = object : CasSessionRefresher {
            override suspend fun refresh(
                ssoCookieBundle: String,
                expiredModAuthCas: String,
                preserveNativeCookies: Boolean,
            ): CasRefreshResult {
                preserveSeen.set(preserveNativeCookies)
                return CasRefreshResult.Success("MOD_AUTH_CAS=multi-fresh", ssoCookieBundle, "多号隔离 续期成功")
            }
        }

        val engine = buildEngine(store, origin, casRefresher = refresher)
        val res = engine.checkAccountHealth("a1")
        assertTrue(res.isHealthy)
        assertFalse("Multi-account CAS must set preserveNativeCookies=false for strict isolation", preserveSeen.get())
    }

    @Test
    fun proactiveSsoKeepAliveRefreshesAfter4HoursAndStaysHealthyOnTransientTimeout() = runTest {
        val origin = fdmServer.url("").toString().trimEnd('/')
        fdmServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200)
                    .addHeader("Set-Cookie", "_WEU=rolled-weu-2; Path=/")
                    .setBody("""{"code":"0","datas":{"rows":[{"month":"2026-12"}]}}""")
        }

        val baseTime = 1_700_000_000_000L
        val eightyMinsLater = baseTime + 80L * 60_000L

        val store = MemStore(
            AuthSession(
                id = "acc-ka",
                authMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
                fdmModAuthCas = "MOD_AUTH_CAS=alive-1",
                casTgc = "CASTGC=tgc-alive",
                lastSsoTouchAt = baseTime,
            ),
        )

        val calls = AtomicInteger(0)
        val flakyProactiveRefresher = object : CasSessionRefresher {
            override suspend fun refresh(
                ssoCookieBundle: String,
                expiredModAuthCas: String,
                preserveNativeCookies: Boolean,
            ): CasRefreshResult {
                calls.incrementAndGet()
                return CasRefreshResult.TransientFailure("后台节流超时", "12-21 19:00 主动超时")
            }
        }

        val engine = buildEngine(store, origin, casRefresher = flakyProactiveRefresher, clock = { eightyMinsLater })
        val health = engine.keepAliveCasAccount("acc-ka")
        assertTrue("Healthy fdm must remain Healthy even if proactive SSO touch times out", health.isHealthy)
        assertEquals(1, calls.get())
        // 服务端 Set-Cookie 滚动下发的 _WEU 也应自动同步写回
        assertTrue(store.session.fdmModAuthCas.contains("_WEU=rolled-weu-2"))
        assertTrue(store.session.lastRefreshDiagnostic.contains("主动SSO暂缓"))
    }

    @Test
    fun fdmProbeWithin70MinutesPreservesPreviousSsoDiagnostic() = runTest {
        val origin = fdmServer.url("").toString().trimEnd('/')
        fdmServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("""{"code":"0","datas":{"rows":[{"month":"2026-12"}]}}""")
        }

        val baseTime = 1_700_000_000_000L
        val thirtyMinsLater = baseTime + 30L * 60_000L
        val store = MemStore(
            AuthSession(
                id = "acc-diag",
                authMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
                fdmModAuthCas = "MOD_AUTH_CAS=alive-diag",
                casTgc = "CASTGC=ok",
                lastSsoTouchAt = baseTime,
                lastRefreshDiagnostic = "55m双保活成功 · 12-26 20:00 原生直通 续期成功",
            ),
        )

        val calls = AtomicInteger(0)
        val unusedRefresher = object : CasSessionRefresher {
            override suspend fun refresh(
                ssoCookieBundle: String,
                expiredModAuthCas: String,
                preserveNativeCookies: Boolean,
            ): CasRefreshResult {
                calls.incrementAndGet()
                return CasRefreshResult.SessionExpired("should not run")
            }
        }

        val engine = buildEngine(store, origin, casRefresher = unusedRefresher, clock = { thirtyMinsLater })
        val health = engine.keepAliveCasAccount("acc-diag")
        assertTrue(health.isHealthy)
        assertEquals(0, calls.get())
        assertTrue("Previous SSO trace must NOT be wiped by fdm probe", store.session.lastRefreshDiagnostic.contains("55m双保活成功"))
    }

    @Test
    fun filterReplayableSsoCookiesDropsRiverSecurityPairsAndKeepsAuthTokens() {
        val raw = mapOf(
            "CASTGC" to "TGT-123456-lzu",
            "JSESSIONID" to "node-sess-01",
            "route" to "pool-a",
            "eIsSPJ10aUmhO" to "qavEzm2zKelVzkVOCnst4fib3R0prs85eAbMtcllCx-DK1jmFnzNNpXznRdkZmIbA2i27VvTI81rtFII7DHGuzKjyxHupZJx4Lo523ss9N-s7",
            "eIsSPJ10aUmhP" to "0tG8abcDynamicChallengeValueGeneratedEarlier",
            "FSSBBIl1UgzbN7N80S" to "legacy-rs-seed",
            "HWWAFSESID" to "waf-1",
        )
        val filtered = HeadlessCasRefresher.filterReplayableSsoCookies(raw)
        assertEquals("TGT-123456-lzu", filtered["CASTGC"])
        assertEquals("node-sess-01", filtered["JSESSIONID"])
        assertEquals("pool-a", filtered["route"])
        assertFalse(filtered.containsKey("eIsSPJ10aUmhO"))
        assertFalse(filtered.containsKey("eIsSPJ10aUmhP"))
        assertFalse(filtered.containsKey("FSSBBIl1UgzbN7N80S"))
        assertFalse(filtered.containsKey("HWWAFSESID"))
    }

    @Test
    fun decodeSsoSnapshotSupportsPathJsonAndLegacyFlatFormats() {
        val jsonSnap = """{"https://sso.lzu.edu.cn/":"CASTGC=tgt1; route=r1","https://sso.lzu.edu.cn/login":"SESSION=s2"}"""
        val decoded = HeadlessCasRefresher.decodeSsoSnapshot(jsonSnap)
        assertEquals("tgt1", decoded["https://sso.lzu.edu.cn/"]?.get("CASTGC"))
        assertEquals("s2", decoded["https://sso.lzu.edu.cn/login"]?.get("SESSION"))

        val legacyBare = HeadlessCasRefresher.decodeSsoSnapshot("TGT-legacy-only")
        assertEquals("TGT-legacy-only", legacyBare["https://sso.lzu.edu.cn/"]?.get("CASTGC"))
    }
}
