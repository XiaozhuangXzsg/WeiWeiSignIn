package com.lzu.vvsignin.data.network

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.lzu.vvsignin.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 抽象的 CAS 无感续期接口（正式环境由无头 WebView 实现，单测环境可注入或回退纯 HTTP 实现）。
 */
interface CasSessionRefresher {
    /**
     * 携带加密保存的 sso.lzu.edu.cn Cookie 包换取全新 MOD_AUTH_CAS。
     * 返回 Pair(freshModAuthCas, refreshedSsoCookieBundle)；若 SSO 会话已彻底过期返回 null。
     */
    suspend fun refresh(ssoCookieBundle: String): Pair<String, String>?
}

/**
 * 后台无头系统 WebView 续期器（专治 sso.lzu.edu.cn 瑞数 HTTP 412 JS 动态挑战）：
 * - 全程加全局 Mutex 串行执行，每次注入前彻底清空 CookieManager，提取完立即清场销毁，保证多账号 0 串号；
 * - 仅用于已有合法 SSO 会话的无感 302 续期；若停留在登录表单超时（12s）说明 SSO 确实已过期，立刻返回 null 触发人工补登通知，绝不尝试绕过验证码。
 */
class HeadlessCasRefresher(
    private val context: Context,
) : CasSessionRefresher {

    companion object {
        private const val TAG = "HeadlessCasRefresher"
        private const val TIMEOUT_MS = 14_000L

        val SSO_COOKIE_URLS = listOf(
            "https://sso.lzu.edu.cn/",
            "https://sso.lzu.edu.cn/login",
            "https://sso.lzu.edu.cn/cas/",
        )

        /** 合并提取 sso.lzu.edu.cn 各路径下的全部 Cookie 键值对为标准 "k1=v1; k2=v2" 包 */
        fun collectSsoCookieBundle(cm: CookieManager): String {
            cm.flush()
            val merged = LinkedHashMap<String, String>()
            for (url in SSO_COOKIE_URLS) {
                val raw = cm.getCookie(url).orEmpty()
                parseCookiePairs(raw).forEach { (k, v) -> merged[k] = v }
            }
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        fun extractCookieValue(cookieHeader: String, name: String): String? =
            parseCookiePairs(cookieHeader)[name]?.takeIf { it.isNotBlank() }

        fun parseCookiePairs(cookieHeader: String): Map<String, String> {
            if (cookieHeader.isBlank()) return emptyMap()
            val map = LinkedHashMap<String, String>()
            cookieHeader.split(';').forEach { part ->
                val trimmed = part.trim()
                val idx = trimmed.indexOf('=')
                if (idx > 0) {
                    val k = trimmed.substring(0, idx).trim()
                    val v = trimmed.substring(idx + 1).trim()
                    if (k.isNotBlank() && v.isNotBlank()) map[k] = v
                }
            }
            return map
        }
    }

    private val mutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun refresh(ssoCookieBundle: String): Pair<String, String>? = mutex.withLock {
        val pairs = normalizeBundleToPairs(ssoCookieBundle)
        if (pairs.isEmpty()) return@withLock null

        val deferred = CompletableDeferred<Pair<String, String>?>()
        var webView: WebView? = null

        mainHandler.post {
            try {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.removeAllCookies {
                    try {
                        // 仅注入当前这一个账号的 SSO Cookie 到 sso.lzu.edu.cn 各路径，绝不串号
                        for ((k, v) in pairs) {
                            cm.setCookie("https://sso.lzu.edu.cn/", "$k=$v; Path=/; Secure")
                            cm.setCookie("https://sso.lzu.edu.cn/login", "$k=$v; Path=/; Secure")
                        }
                        cm.flush()

                        val wv = WebView(context.applicationContext)
                        webView = wv
                        cm.setAcceptThirdPartyCookies(wv, true)
                        wv.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            userAgentString = FdmApi.UA
                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            cacheMode = WebSettings.LOAD_NO_CACHE
                        }

                        fun checkCaptured(url: String?) {
                            if (deferred.isCompleted) return
                            cm.flush()
                            val fdmRaw = cm.getCookie("https://fdm.lzu.edu.cn").orEmpty()
                            val modAuth = extractCookieValue(fdmRaw, "MOD_AUTH_CAS")
                            val onFdm = url?.contains("fdm.lzu.edu.cn") == true &&
                                !url.contains("/iap/login") &&
                                !url.contains("sso.lzu.edu.cn")
                            if (!modAuth.isNullOrBlank() && onFdm) {
                                val refreshedSso = collectSsoCookieBundle(cm).ifBlank { ssoCookieBundle }
                                if (BuildConfig.DEBUG) {
                                    Log.d(TAG, "Headless CAS refresh succeeded (cookie keys=${parseCookiePairs(refreshedSso).keys})")
                                }
                                deferred.complete(modAuth to refreshedSso)
                            }
                        }

                        wv.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                return scheme != "http" && scheme != "https"
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                checkCaptured(url)
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                checkCaptured(url)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                checkCaptured(url)
                            }
                        }

                        wv.loadUrl(FdmApi.DEFAULT_ENTRY)
                    } catch (e: Exception) {
                        if (BuildConfig.DEBUG) Log.w(TAG, "Headless init failed: ${e.message}")
                        deferred.complete(null)
                    }
                }
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) Log.w(TAG, "Headless start failed: ${e.message}")
                deferred.complete(null)
            }
        }

        val result = withTimeoutOrNull(TIMEOUT_MS) { deferred.await() }

        // 严格清场：销毁无头 WebView 并清空全局 CookieManager，确保多账号零残留
        val cleanupDone = CompletableDeferred<Unit>()
        mainHandler.post {
            runCatching {
                webView?.stopLoading()
                webView?.destroy()
                webView = null
            }
            runCatching {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies {
                    cm.flush()
                    cleanupDone.complete(Unit)
                }
            }.onFailure { cleanupDone.complete(Unit) }
        }
        withTimeoutOrNull(2_000L) { cleanupDone.await() }
        result
    }

    /** 兼容旧版只存单个裸 CASTGC 值与新版完整 "k1=v1; k2=v2" Cookie 包 */
    private fun normalizeBundleToPairs(raw: String): Map<String, String> {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return emptyMap()
        return if ('=' in trimmed) {
            parseCookiePairs(trimmed)
        } else {
            mapOf("CASTGC" to trimmed)
        }
    }
}
