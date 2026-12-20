package com.lzu.vvsignin.data.network

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.URLEncoder

class FdmApiMockTest {

    private lateinit var gatewayServer: MockWebServer
    private lateinit var fdmServer: MockWebServer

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
    fun fiveStepFdmLoginAndUploadPhotoFlowSucceed() = runTest {
        val fdmOrigin = fdmServer.url("").toString().trimEnd('/')
        val loginSuccessSvc = "$fdmOrigin/iap/loginSuccess?sessionToken=fresh-token-123"
        val encodedSvc = URLEncoder.encode(loginSuccessSvc, "UTF-8")

        gatewayServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.startsWith("/eusp-unify-terminal/app-user/getSt") == true) {
                    val plain = """{"code":1,"message":"ok","data":"ST-998877"}"""
                    return MockResponse().setResponseCode(200).setBody(LzuCrypto.encryptToHex(plain))
                }
                return MockResponse().setResponseCode(404)
            }
        }

        fdmServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/wec-counselor-attendance-apps/student/mobileStudent/index.html" -> {
                        MockResponse().setResponseCode(302).addHeader("Location", "/iap/login")
                    }
                    path == "/iap/login" -> {
                        MockResponse().setResponseCode(302)
                            .addHeader("Location", "$fdmOrigin/sso/login?service=$encodedSvc")
                    }
                    path.startsWith("/iap/loginSuccess") && path.contains("ticket=ST-998877") -> {
                        MockResponse().setResponseCode(302)
                            .addHeader("Set-Cookie", "CASTGC=TGT-1; Path=/")
                            .addHeader("Location", "/wec-counselor-attendance-apps/student/mobileStudent/index.html?ticket=ST-iap")
                    }
                    path.startsWith("/wec-counselor-attendance-apps/student/mobileStudent/index.html?ticket=ST-iap") -> {
                        MockResponse().setResponseCode(200)
                            .addHeader("Set-Cookie", "MOD_AUTH_CAS=CAS-SESSION-OK; Path=/")
                            .setBody("<html>ok</html>")
                    }
                    path == "/wec-counselor-attendance-apps/student/attendance/getUploadPolicy" -> {
                        val body = """{"code":"0","datas":{"host":"$fdmOrigin/oss-upload","fileName":"dorm_01","formData":{"key":"placeholder","policy":"p1"}}}"""
                        MockResponse().setResponseCode(200).setBody(body)
                    }
                    path == "/oss-upload" -> {
                        MockResponse().setResponseCode(204)
                    }
                    path == "/wec-counselor-attendance-apps/student/attendance/previewAttachment" -> {
                        MockResponse().setResponseCode(200)
                            .setBody("""{"code":"0","datas":"https://cdn.example/dorm_01.png"}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val gatewayApi = LzuGatewayApi(baseUrl = gatewayServer.url("").toString().trimEnd('/'))
        val fdmApi = FdmApi(baseUrl = "$fdmOrigin/wec-counselor-attendance-apps")

        assertFalse(fdmApi.hasSession())
        fdmApi.fdmLogin("login-tok", "gw-tok", gatewayApi)
        assertTrue(fdmApi.hasSession())

        val photoUrl = fdmApi.uploadPhoto(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()))
        assertEquals("https://cdn.example/dorm_01.png", photoUrl)
    }

    @Test
    fun deadSessionCanaryThrowsAuthException() = runTest {
        val fdmOrigin = fdmServer.url("").toString().trimEnd('/')
        fdmServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"code":"0","datas":{"WEC-HASLOGIN":false,"WEC-REDIRECTURL":"/portal/login"}}"""),
        )
        val fdmApi = FdmApi(baseUrl = "$fdmOrigin/wec-counselor-attendance-apps")
        try {
            fdmApi.runningTasks()
            fail("Expected FdmException(isAuth = true)")
        } catch (e: FdmApi.FdmException) {
            assertTrue(e.isAuth)
        }
    }
}
