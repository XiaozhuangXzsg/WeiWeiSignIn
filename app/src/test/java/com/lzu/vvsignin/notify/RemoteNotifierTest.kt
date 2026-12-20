package com.lzu.vvsignin.notify

import com.lzu.vvsignin.data.storage.WebhookType
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RemoteNotifierTest {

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
    fun pushPlusAndWecomPayloadsAreFormattedCorrectly() = runTest {
        val base = server.url("").toString().trimEnd('/')
        val notifier = RemoteNotifier(
            pushPlusEndpoint = "$base/pushplus",
            serverChanBase = "$base/sct",
            wecomBotBase = "$base/wecom?key=",
        )

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"code":200}"""))
        val r1 = notifier.send(WebhookType.PUSHPLUS, "tok-abc", "签到成功", "本科生晚点名", "SUCCESS")
        assertTrue(r1.isSuccess)
        val req1 = server.takeRequest()
        assertEquals("/pushplus", req1.path)
        assertTrue(req1.body.readUtf8().contains(""""token":"tok-abc""""))

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"errcode":0}"""))
        val r2 = notifier.send(WebhookType.WECOM_BOT, "bot-key-9", "告警", "需要手动处理", "MANUAL_REQUIRED")
        assertTrue(r2.isSuccess)
        val req2 = server.takeRequest()
        assertEquals("/wecom?key=bot-key-9", req2.path)
        assertTrue(req2.body.readUtf8().contains(""""msgtype":"markdown""""))
    }
}
