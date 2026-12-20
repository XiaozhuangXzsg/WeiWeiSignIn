package com.lzu.vvsignin.update

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UpdateManagerTest {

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
    fun semVerComparisonHandlesPrefixesAndMultiDigitSegments() {
        assertTrue(SemVer.isNewer("v2.0.1", "2.0.0"))
        assertTrue(SemVer.isNewer("2.10.0", "2.2.9"))
        assertFalse(SemVer.isNewer("2.0.0", "2.0.0"))
        assertFalse(SemVer.isNewer("1.9.9", "2.0.0"))
    }

    @Test
    fun updateManagerMergesNoticeManifestAndGitHubRelease() = runTest {
        val base = server.url("").toString().trimEnd('/')
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{
                    "latestVersion": "2.0.0",
                    "changelog": "old",
                    "noticeId": "n-2026-12",
                    "noticeTitle": "主动公告",
                    "noticeBody": "晚点名时间有调整请注意"
                }""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{
                    "tag_name": "v2.1.0",
                    "body": "新增零冲突优化",
                    "html_url": "https://github.com/XiaozhuangXzsg/WeiWeiSignIn/releases/tag/v2.1.0",
                    "assets": [{"name": "WeiWeiSignIn-v2.1.0.apk", "browser_download_url": "https://example.com/app.apk"}]
                }""",
            ),
        )

        val mgr = UpdateManager(
            currentVersion = "2.0.0",
            customNoticeUrls = listOf("$base/notice.json"),
            customReleaseApiUrl = "$base/releases/latest",
        )
        val res = mgr.checkForUpdates().getOrThrow()
        assertTrue(res.hasUpdate)
        assertEquals("2.1.0", res.latestVersion)
        assertEquals("https://example.com/app.apk", res.apkUrl)
        assertEquals("n-2026-12", res.noticeId)
        assertEquals("主动公告", res.noticeTitle)
    }
}
