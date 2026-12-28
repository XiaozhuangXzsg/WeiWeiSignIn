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
import com.lzu.vvsignin.scheduler.AlarmScheduler
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Calendar

class CountdownAndHealthTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun countdownComputesSameDayAndNextDayRolloverAccurately() {
        val beforeSign = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 20, 20, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val remSameDay = AlarmScheduler.computeCountdownMillis(21, 5, beforeSign)
        assertEquals(35L * 60_000L, remSameDay)
        assertEquals("00小时 35分 00秒", AlarmScheduler.formatCountdown(remSameDay))

        val afterSign = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 20, 21, 10, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val remNextDay = AlarmScheduler.computeCountdownMillis(21, 5, afterSign)
        assertEquals((23L * 3600L + 55L * 60L) * 1000L, remNextDay)
        assertEquals("23小时 55分 00秒", AlarmScheduler.formatCountdown(remNextDay))

        // 距目标仅剩 3 秒时仍应命中今晚而非跳到次日
        val threeSecBefore = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 20, 21, 4, 57)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertEquals(3_000L, AlarmScheduler.computeCountdownMillis(21, 5, threeSecBefore))
    }

    @Test
    fun upcomingWindowComputesAutoDeferralForLaterCollegeStartTime() {
        val nowAt2105 = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 28, 21, 5, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val beginAt2130 = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 28, 21, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val trigger = AlarmScheduler.computeUpcomingTriggerAtMillis(beginAt2130, nowAt2105)
        assertEquals(beginAt2130 + AlarmScheduler.UPCOMING_OFFSET_MS, trigger)
        // 已过开始时间不应误排
        assertEquals(null, AlarmScheduler.computeUpcomingTriggerAtMillis(nowAt2105 - 60_000L, nowAt2105))
    }

    @Test
    fun checkAccountHealthDetectsHealthySessionWithoutTriggeringSignIn() = runTest {
        val origin = server.url("").toString().trimEnd('/')
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"code":"0","datas":{"rows":[{"month":"2026-12"}]}}"""),
        )

        val store = object : CredentialStore {
            override suspend fun getSession() = AuthSession(
                authMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
                fdmModAuthCas = "valid-cas-cookie",
            )
            override suspend fun ensureDeviceId() = "dev-1"
            override suspend fun saveSession(session: AuthSession) {}
            override suspend fun updateTokens(loginToken: String, gatewayToken: String, studentName: String?) {}
            override suspend fun updateFdmCookies(modAuthCas: String, casTgc: String?, studentName: String?) {}
            override suspend fun clearSession() {}
            override suspend fun getSettings() = AppSettings()
            override suspend fun markSuccessDate(yyyyMmDd: String) {}
        }

        val engine = SignInEngine(
            store = store,
            gatewayApi = LzuGatewayApi(baseUrl = origin),
            fdmApi = FdmApi(baseUrl = "$origin/wec-counselor-attendance-apps"),
            locationResolver = object : SignLocationResolver {
                override suspend fun resolve(fences: List<FdmFence>, mode: LocationMode) =
                    ResolvedLocation(104.1563, 35.9432, "榆中校区", "真实定位", true)
            },
            photoProvider = object : PhotoProvider { override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String) = null },
            historySink = object : HistorySink { override suspend fun append(entry: SignHistoryEntry) {} },
        )

        val result = engine.checkAccountHealth()
        assertTrue(result is AccountHealthResult.Healthy)
        assertTrue(result.isHealthy)
        val req = server.takeRequest()
        assertTrue(req.path!!.endsWith("/student/attendance/getStuIntervalMonths"))
    }

    @Test
    fun checkAccountHealthReturnsUnhealthyWhenLoggedOut() = runTest {
        val origin = server.url("").toString().trimEnd('/')
        val store = object : CredentialStore {
            override suspend fun getSession() = AuthSession()
            override suspend fun ensureDeviceId() = "dev-1"
            override suspend fun saveSession(session: AuthSession) {}
            override suspend fun updateTokens(loginToken: String, gatewayToken: String, studentName: String?) {}
            override suspend fun updateFdmCookies(modAuthCas: String, casTgc: String?, studentName: String?) {}
            override suspend fun clearSession() {}
            override suspend fun getSettings() = AppSettings()
            override suspend fun markSuccessDate(yyyyMmDd: String) {}
        }
        val engine = SignInEngine(
            store = store,
            gatewayApi = LzuGatewayApi(baseUrl = origin),
            fdmApi = FdmApi(baseUrl = "$origin/wec-counselor-attendance-apps"),
            locationResolver = object : SignLocationResolver {
                override suspend fun resolve(fences: List<FdmFence>, mode: LocationMode) =
                    ResolvedLocation(104.1563, 35.9432, "榆中校区", "真实定位", true)
            },
            photoProvider = object : PhotoProvider { override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String) = null },
            historySink = object : HistorySink { override suspend fun append(entry: SignHistoryEntry) {} },
        )
        val result = engine.checkAccountHealth()
        assertFalse(result.isHealthy)
    }
}
