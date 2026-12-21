package com.lzu.vvsignin.data.network

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.lzu.vvsignin.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * CAS 后台无感续期结构化结果：严格区分「成功」「服务端确实要求重登」「可重试临时超时/网络受阻」。
 */
sealed interface CasRefreshResult {
    data class Success(
        val fdmCookieBundle: String,
        val ssoCookieSnapshot: String,
        val trace: String,
    ) : CasRefreshResult

    /** WebView 已真实渲染出 sso.lzu.edu.cn 账号密码登录表单，确认服务端会话确已失效 */
    data class SessionExpired(val trace: String) : CasRefreshResult

    /** 瑞数挑战未完成、弱网、后台超时等临时受阻 —— 绝不误判为掉账号 */
    data class TransientFailure(
        val reason: String,
        val trace: String,
    ) : CasRefreshResult
}

/**
 * 抽象的 CAS 无感续期接口（正式环境由无头 WebView 实现，单测环境可注入假实现）。
 */
interface CasSessionRefresher {
    suspend fun refresh(
        ssoCookieBundle: String,
        expiredModAuthCas: String = "",
        preserveNativeCookies: Boolean = false,
    ): CasRefreshResult
}

/**
 * 后台无头系统 WebView 续期器（专治 sso.lzu.edu.cn 瑞数 HTTP 412 JS 动态挑战）：
 * - 单账号模式（preserveNativeCookies = true）：完整保留系统 Chromium 原生 Cookie（含精确 Path/Domain/HttpOnly/SameSite）
 *   与瑞数 localStorage，仅在续期前精准作废 fdm.lzu.edu.cn 上的旧失效 Cookie，跑完 flush 落盘绝不清场；
 * - 多账号模式（preserveNativeCookies = false）：按真实路径 JSON 快照注入（自动过滤过期瑞数动态 Cookie），
 *   等待全部异步 setCookie 回调完成后加载，结束后彻底清场防串号；
 * - 赋予标准手机虚拟视口 + onResume/resumeTimers 避免后台节流，并通过只读 DOM 探测区分真登录表单与临时超时，
 *   严守合规边界：绝不自动填表或绕过任何图形验证码/短信验证。
 */
class HeadlessCasRefresher(
    private val context: Context,
) : CasSessionRefresher {

    companion object {
        private const val TAG = "HeadlessCasRefresher"
        private const val TIMEOUT_MS = 25_000L
        private const val LOGIN_FORM_PROBE_DELAY_MS = 1_500L

        val SSO_COOKIE_URLS = listOf(
            "https://sso.lzu.edu.cn/",
            "https://sso.lzu.edu.cn/login",
            "https://sso.lzu.edu.cn/cas/",
            "https://sso.lzu.edu.cn/cas/login",
            "https://lzu.edu.cn/",
        )

        val FDM_COOKIE_URLS = listOf(
            "https://fdm.lzu.edu.cn/",
            "https://fdm.lzu.edu.cn/wec-counselor-attendance-apps/",
            "https://fdm.lzu.edu.cn/iap/",
        )

        private val AUTH_KEY_HINTS = listOf(
            "tgc", "session", "cas", "sso", "auth", "token",
            "ticket", "remember", "route", "sid", "weu", "iap", "user",
        )

        private val KNOWN_WAF_PREFIXES = listOf(
            "FSSBB", "HWWAF", "acw_sc", "acw_tc", "NfBCSins",
        )

        private val snapshotJson = Json { ignoreUnknownKeys = true }

        /** 采集 fdm.lzu.edu.cn 全路径有效 Cookie 包（确保保留 MOD_AUTH_CAS 及 _WEU/route 等伴生 Cookie） */
        fun collectFdmCookieBundle(cm: CookieManager): String {
            cm.flush()
            val merged = LinkedHashMap<String, String>()
            for (url in FDM_COOKIE_URLS) {
                parseCookiePairs(cm.getCookie(url).orEmpty()).forEach { (k, v) -> merged[k] = v }
            }
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        /** 采集 sso.lzu.edu.cn 按路径归属的完整 Cookie 快照（JSON Map<url, cookieHeader>） */
        fun collectSsoCookieSnapshot(cm: CookieManager): String {
            cm.flush()
            val byUrl = LinkedHashMap<String, String>()
            for (url in SSO_COOKIE_URLS) {
                val raw = cm.getCookie(url).orEmpty().trim()
                if (raw.isNotBlank()) {
                    byUrl[url] = raw
                }
            }
            if (byUrl.isEmpty()) return ""
            return snapshotJson.encodeToString(byUrl)
        }

        /** 兼容旧调用名称，返回带路径快照 */
        fun collectSsoCookieBundle(cm: CookieManager): String = collectSsoCookieSnapshot(cm)

        fun extractCookieValue(cookieHeader: String, name: String): String? =
            parseCookiePairs(cookieHeader)[name]?.takeIf { it.isNotBlank() }

        /** 从裸值或完整 Cookie 包中提取纯 MOD_AUTH_CAS 值 */
        fun extractModAuthCasValue(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return ""
            return if ('=' in trimmed) {
                extractCookieValue(trimmed, "MOD_AUTH_CAS").orEmpty()
            } else {
                trimmed
            }
        }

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

        /**
         * 解析新版按路径 JSON 快照或兼容旧版扁平 Cookie 包 / 裸 CASTGC，
         * 返回 Map<url, Map<cookieName, cookieValue>>。
         */
        fun decodeSsoSnapshot(raw: String): Map<String, Map<String, String>> {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return emptyMap()
            if (trimmed.startsWith("{")) {
                val decoded = runCatching {
                    snapshotJson.decodeFromString<Map<String, String>>(trimmed)
                }.getOrNull()
                if (!decoded.isNullOrEmpty()) {
                    val out = LinkedHashMap<String, Map<String, String>>()
                    decoded.forEach { (url, header) ->
                        val pairs = parseCookiePairs(header)
                        if (pairs.isNotEmpty()) out[url] = pairs
                    }
                    if (out.isNotEmpty()) return out
                }
            }
            val pairs = if ('=' in trimmed) parseCookiePairs(trimmed) else mapOf("CASTGC" to trimmed)
            return if (pairs.isEmpty()) emptyMap() else mapOf("https://sso.lzu.edu.cn/" to pairs)
        }

        /** 提取快照中所有不重复的 Cookie 键名（仅键名脱敏展示，不含任何值） */
        fun extractDiagnosticKeys(raw: String): List<String> {
            val keys = LinkedHashSet<String>()
            decodeSsoSnapshot(raw).values.forEach { map -> keys.addAll(map.keys) }
            return keys.toList()
        }

        /**
         * 过滤跨会话回放时会引发冲突的瑞数/WAF 动态临时 Cookie，
         * 同时 100% 保留所有认证类票据（CASTGC / TGC / SESSION / JSESSIONID / route 等）。
         */
        fun filterReplayableSsoCookies(pairs: Map<String, String>): Map<String, String> {
            if (pairs.isEmpty()) return emptyMap()
            val allKeys = pairs.keys
            val out = LinkedHashMap<String, String>()
            for ((k, v) in pairs) {
                if (KNOWN_WAF_PREFIXES.any { k.startsWith(it, ignoreCase = true) }) {
                    continue
                }
                if (isLikelyAuthCookie(k)) {
                    out[k] = v
                    continue
                }
                if (isLikelyWafTransientCookie(k, v, allKeys)) {
                    continue
                }
                out[k] = v
            }
            return out
        }

        private fun isLikelyAuthCookie(name: String): Boolean {
            val lower = name.lowercase(Locale.US)
            return AUTH_KEY_HINTS.any { it in lower }
        }

        private fun isLikelyWafTransientCookie(name: String, value: String, allKeys: Set<String>): Boolean {
            if (KNOWN_WAF_PREFIXES.any { name.startsWith(it, ignoreCase = true) }) return true
            // 瑞数经典特征：12~18 位随机大小写混合名，且同域存在前 N-1 位完全相同、末位差 1 的配对 Cookie（如 eIsSPJ10aUmhO / eIsSPJ10aUmhP）
            if (name.length in 10..20 && name.all { it.isLetterOrDigit() }) {
                val prefix = name.dropLast(1)
                val last = name.last()
                val hasSibling = allKeys.any { other ->
                    other != name &&
                        other.length == name.length &&
                        other.startsWith(prefix) &&
                        kotlin.math.abs(other.last().code - last.code) == 1
                }
                if (hasSibling) return true
                // 单个 12~16 位混合大小写且值很长的瑞数种子 Cookie
                val hasUpper = name.any { it.isUpperCase() }
                val hasLower = name.any { it.isLowerCase() }
                val hasDigit = name.any { it.isDigit() }
                if (name.length in 12..16 && hasUpper && hasLower && hasDigit && value.length >= 80) {
                    return true
                }
            }
            return false
        }

        fun formatDiagTime(nowMillis: Long = System.currentTimeMillis()): String =
            SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(nowMillis))
    }

    private val mutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun refresh(
        ssoCookieBundle: String,
        expiredModAuthCas: String,
        preserveNativeCookies: Boolean,
    ): CasRefreshResult = mutex.withLock {
        val snapshotByUrl = decodeSsoSnapshot(ssoCookieBundle)
        val expiredPureMod = extractModAuthCasValue(expiredModAuthCas)
        if (!preserveNativeCookies && snapshotByUrl.isEmpty()) {
            return@withLock CasRefreshResult.SessionExpired("${formatDiagTime()} 无可用 SSO 快照")
        }

        val deferred = CompletableDeferred<CasRefreshResult>()
        var webView: WebView? = null
        var lastUrlDesc = "init"
        var lastErrorDesc = ""
        var probeRunnable: Runnable? = null

        fun cancelPendingProbe() {
            probeRunnable?.let { mainHandler.removeCallbacks(it) }
            probeRunnable = null
        }

        fun startWebViewLoad(cm: CookieManager, modeTag: String) {
            try {
                val wv = WebView(context.applicationContext)
                webView = wv
                // 赋予标准手机视口尺寸并激活定时器，防止瑞数反爬脚本检测 0x0 视口或后台被 Chromium 节流
                wv.layout(0, 0, 1080, 1920)
                wv.onResume()
                wv.resumeTimers()

                cm.setAcceptThirdPartyCookies(wv, true)
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    userAgentString = FdmApi.UA
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    useWideViewPort = true
                }

                // 静默处理后台弹窗防止阻塞主线程
                wv.webChromeClient = object : WebChromeClient() {
                    override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                        result?.confirm()
                        return true
                    }

                    override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                        result?.cancel()
                        return true
                    }

                    override fun onJsPrompt(
                        view: WebView?,
                        url: String?,
                        message: String?,
                        defaultValue: String?,
                        result: JsPromptResult?,
                    ): Boolean {
                        result?.cancel()
                        return true
                    }
                }

                fun checkCaptured(url: String?) {
                    if (deferred.isCompleted) return
                    cm.flush()
                    val fdmBundle = collectFdmCookieBundle(cm)
                    val freshMod = extractCookieValue(fdmBundle, "MOD_AUTH_CAS")
                    val onFdm = url?.contains("fdm.lzu.edu.cn") == true &&
                        !url.contains("/iap/login") &&
                        !url.contains("sso.lzu.edu.cn")
                    val isFreshToken = !freshMod.isNullOrBlank() &&
                        (expiredPureMod.isBlank() || freshMod != expiredPureMod)
                    if (onFdm && isFreshToken) {
                        cancelPendingProbe()
                        val refreshedSso = collectSsoCookieSnapshot(cm).ifBlank { ssoCookieBundle }
                        val fdmKeys = parseCookiePairs(fdmBundle).keys
                        val ssoKeys = extractDiagnosticKeys(refreshedSso)
                        val trace = "${formatDiagTime()} $modeTag 续期成功 · fdm=${fdmKeys.joinToString(",")} · sso=${ssoKeys.size}项"
                        if (BuildConfig.DEBUG) Log.d(TAG, trace)
                        deferred.complete(CasRefreshResult.Success(fdmBundle, refreshedSso, trace))
                    }
                }

                fun scheduleLoginFormProbe(view: WebView?, finishedUrl: String) {
                    cancelPendingProbe()
                    if (deferred.isCompleted) return
                    val task = Runnable {
                        if (deferred.isCompleted || view == null) return@Runnable
                        val currentUrl = runCatching { view.url.orEmpty() }.getOrDefault(finishedUrl)
                        if (!currentUrl.contains("sso.lzu.edu.cn")) return@Runnable
                        val js = """
                            (function(){
                              var pwd = document.querySelector('input[type="password"]');
                              var usr = document.querySelector('input[name="username"], #username, input[name="account"]');
                              var txtLen = (document.body && document.body.innerText) ? document.body.innerText.trim().length : 0;
                              return JSON.stringify({hasPwd: !!pwd, hasUser: !!usr, txtLen: txtLen});
                            })()
                        """.trimIndent()
                        runCatching {
                            view.evaluateJavascript(js) { rawJson ->
                                if (deferred.isCompleted) return@evaluateJavascript
                                val cleaned = rawJson.orEmpty()
                                val hasLoginForm = cleaned.contains("\\\"hasPwd\\\":true") || cleaned.contains("\"hasPwd\":true")
                                if (hasLoginForm) {
                                    val ssoKeys = extractDiagnosticKeys(collectSsoCookieSnapshot(cm))
                                    val trace = "${formatDiagTime()} $modeTag 服务端返回登录页($lastUrlDesc) · ssoKeys=${ssoKeys.joinToString(",")}"
                                    if (BuildConfig.DEBUG) Log.w(TAG, trace)
                                    deferred.complete(CasRefreshResult.SessionExpired(trace))
                                }
                            }
                        }
                    }
                    probeRunnable = task
                    mainHandler.postDelayed(task, LOGIN_FORM_PROBE_DELAY_MS)
                }

                wv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val scheme = request?.url?.scheme?.lowercase(Locale.US).orEmpty()
                        return scheme != "http" && scheme != "https"
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        cancelPendingProbe()
                        if (!url.isNullOrBlank()) {
                            val u = runCatching { Uri.parse(url) }.getOrNull()
                            lastUrlDesc = "${u?.host.orEmpty()}${u?.path.orEmpty()}"
                        }
                        checkCaptured(url)
                    }

                    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                        checkCaptured(url)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        checkCaptured(url)
                        if (!deferred.isCompleted && url?.contains("sso.lzu.edu.cn") == true) {
                            scheduleLoginFormProbe(view, url)
                        }
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?,
                    ) {
                        if (request?.isForMainFrame == true) {
                            lastErrorDesc = runCatching { error?.description?.toString().orEmpty() }.getOrDefault("net_err")
                        }
                    }
                }

                wv.loadUrl(FdmApi.DEFAULT_ENTRY)
            } catch (e: Exception) {
                val trace = "${formatDiagTime()} $modeTag 初始化异常(${e.javaClass.simpleName})"
                if (BuildConfig.DEBUG) Log.w(TAG, "$trace: ${e.message}")
                deferred.complete(CasRefreshResult.TransientFailure("无头续期初始化异常", trace))
            }
        }

        mainHandler.post {
            try {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                if (preserveNativeCookies) {
                    // 单账号原生直通：保留 sso.lzu.edu.cn 全部原生 Cookie 与瑞数状态，仅精准过期 fdm.lzu.edu.cn 的旧失效 Cookie
                    expireFdmCookiesOnly(cm) {
                        val nativeSsoPairs = collectAllNativeSsoPairs(cm)
                        val hasNativeAuth = nativeSsoPairs.keys.any { isLikelyAuthCookie(it) }
                        if (!hasNativeAuth && snapshotByUrl.isNotEmpty()) {
                            // 仅当原生 SSO Cookie 意外缺失时，从加密快照回填非瑞数认证 Cookie
                            injectSnapshotCookies(cm, snapshotByUrl) {
                                cm.flush()
                                startWebViewLoad(cm, "原生回填")
                            }
                        } else {
                            cm.flush()
                            startWebViewLoad(cm, "原生直通")
                        }
                    }
                } else {
                    // 多账号严格隔离：先清空，再按真实路径回放非瑞数 SSO Cookie
                    cm.removeAllCookies {
                        injectSnapshotCookies(cm, snapshotByUrl) {
                            cm.flush()
                            startWebViewLoad(cm, "多号隔离")
                        }
                    }
                }
            } catch (e: Exception) {
                val trace = "${formatDiagTime()} 续期启动异常(${e.javaClass.simpleName})"
                deferred.complete(CasRefreshResult.TransientFailure("续期启动失败", trace))
            }
        }

        val awaited = withTimeoutOrNull(TIMEOUT_MS) { deferred.await() }
        val finalResult = awaited ?: run {
            val modeTag = if (preserveNativeCookies) "原生直通" else "多号隔离"
            val reason = if (lastErrorDesc.isNotBlank()) "页面加载受阻($lastErrorDesc)" else "等待跳转超时(${TIMEOUT_MS / 1000}s)"
            val trace = "${formatDiagTime()} $modeTag $reason · 停留=$lastUrlDesc"
            CasRefreshResult.TransientFailure(reason, trace)
        }

        // 收尾清理：销毁 WebView；单账号仅 flush 保留原生持久化 Cookie，多账号彻底清场防串号
        val cleanupDone = CompletableDeferred<Unit>()
        mainHandler.post {
            cancelPendingProbe()
            runCatching {
                webView?.stopLoading()
                webView?.onPause()
                webView?.destroy()
                webView = null
            }
            runCatching {
                val cm = CookieManager.getInstance()
                if (preserveNativeCookies) {
                    cm.flush()
                    cleanupDone.complete(Unit)
                } else {
                    cm.removeAllCookies {
                        cm.flush()
                        cleanupDone.complete(Unit)
                    }
                }
            }.onFailure { cleanupDone.complete(Unit) }
        }
        withTimeoutOrNull(2_000L) { cleanupDone.await() }
        finalResult
    }

    private fun collectAllNativeSsoPairs(cm: CookieManager): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        for (url in SSO_COOKIE_URLS) {
            parseCookiePairs(cm.getCookie(url).orEmpty()).forEach { (k, v) -> merged[k] = v }
        }
        return merged
    }

    /** 仅精准作废 fdm.lzu.edu.cn 的旧会话 Cookie，绝对不触碰 sso.lzu.edu.cn 的原生 Cookie */
    private fun expireFdmCookiesOnly(cm: CookieManager, onDone: () -> Unit) {
        val operations = mutableListOf<Pair<String, String>>()
        val fdmKeys = LinkedHashSet<String>()
        fdmKeys.add("MOD_AUTH_CAS")
        fdmKeys.add("_WEU")
        fdmKeys.add("GS_SESSIONID")
        for (url in FDM_COOKIE_URLS) {
            parseCookiePairs(cm.getCookie(url).orEmpty()).keys.forEach { fdmKeys.add(it) }
        }
        val paths = listOf("/", "/wec-counselor-attendance-apps", "/wec-counselor-attendance-apps/", "/iap", "/iap/")
        for (key in fdmKeys) {
            for (p in paths) {
                operations.add("https://fdm.lzu.edu.cn$p" to "$key=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=$p")
            }
        }
        runSetCookieBatch(cm, operations, onDone)
    }

    /** 按真实 URL 路径批量异步写入过滤后的非瑞数 SSO Cookie，并严格等待全部回调完成 */
    private fun injectSnapshotCookies(
        cm: CookieManager,
        snapshotByUrl: Map<String, Map<String, String>>,
        onDone: () -> Unit,
    ) {
        val operations = mutableListOf<Pair<String, String>>()
        for ((url, rawPairs) in snapshotByUrl) {
            val filtered = filterReplayableSsoCookies(rawPairs)
            val parsedPath = runCatching { Uri.parse(url).path }.getOrNull().orEmpty().ifBlank { "/" }
            for ((k, v) in filtered) {
                operations.add(url to "$k=$v; Path=$parsedPath; Secure")
            }
        }
        runSetCookieBatch(cm, operations, onDone)
    }

    private fun runSetCookieBatch(
        cm: CookieManager,
        operations: List<Pair<String, String>>,
        onDone: () -> Unit,
    ) {
        if (operations.isEmpty()) {
            onDone()
            return
        }
        val remaining = AtomicInteger(operations.size)
        for ((url, cookieStr) in operations) {
            cm.setCookie(url, cookieStr) {
                if (remaining.decrementAndGet() == 0) {
                    onDone()
                }
            }
        }
    }
}
