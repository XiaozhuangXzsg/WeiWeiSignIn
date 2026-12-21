package com.lzu.vvsignin.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.lzu.vvsignin.BuildConfig
import com.lzu.vvsignin.data.network.FdmApi
import com.lzu.vvsignin.data.network.HeadlessCasRefresher

private const val TAG_CAS_WEB = "CasWebLogin"

/**
 * 修复 sso.lzu.edu.cn 移动端在 Android WebView 下因外层样式使用高权重 !important 计算出
 * #layer-pop / #layer-pop-zoom / #layer-content 的 max-height=0px 导致二次认证弹窗被裁切的问题。
 * 使用内联 style.setProperty(..., 'important')（CSS 最高优先级）+ MutationObserver 监听弹窗动态显示。
 */
private const val LZU_SSO_MODAL_FIX_JS = """
(function() {
  if (window.__vvCasModalFixInstalled) {
    if (typeof window.__vvApplyCasModalFix === 'function') window.__vvApplyCasModalFix();
    return;
  }
  window.__vvCasModalFixInstalled = true;
  var applying = false;
  function applyFix() {
    if (applying) return;
    applying = true;
    try {
      var vh = Math.max(window.innerHeight || 640, 480);
      var m1 = Math.round(vh * 0.86) + 'px';
      var m2 = Math.round(vh * 0.80) + 'px';
      var pop = document.getElementById('layer-pop');
      var zoom = document.getElementById('layer-pop-zoom');
      var cnt = document.getElementById('layer-content');
      if (pop) {
        pop.style.setProperty('height', 'auto', 'important');
        pop.style.setProperty('max-height', m1, 'important');
        pop.style.setProperty('width', 'calc(100vw - 32px)', 'important');
        pop.style.setProperty('max-width', '380px', 'important');
        pop.style.setProperty('top', '50%', 'important');
        pop.style.setProperty('left', '50%', 'important');
        pop.style.setProperty('transform', 'translate(-50%, -50%)', 'important');
        pop.style.setProperty('overflow', 'visible', 'important');
        pop.style.setProperty('border-radius', '14px', 'important');
      }
      if (zoom) {
        zoom.style.setProperty('height', 'auto', 'important');
        zoom.style.setProperty('max-height', m1, 'important');
        zoom.style.setProperty('overflow', 'visible', 'important');
      }
      if (cnt) {
        cnt.style.setProperty('height', 'auto', 'important');
        cnt.style.setProperty('max-height', m2, 'important');
        cnt.style.setProperty('overflow-y', 'auto', 'important');
      }
    } finally {
      applying = false;
    }
  }
  window.__vvApplyCasModalFix = applyFix;
  applyFix();
  var target = document.body || document.documentElement;
  if (target && typeof MutationObserver !== 'undefined') {
    new MutationObserver(function() { applyFix(); }).observe(target, {
      childList: true,
      subtree: true,
      attributes: true,
      attributeFilter: ['style', 'class']
    });
  }
  window.addEventListener('resize', applyFix);
})();
"""

/**
 * 零冲突 CAS 官方登录全屏覆层（直接挂载在主 Activity 窗口，彻底避免 Compose Dialog 子窗口导致
 * 软键盘收起 handleResized abandoned 与 JS 弹窗/蒙层卡死问题）：
 * 1) 严格等待 CookieManager.removeAllCookies 异步回调完成后再加载，消除验证码会话竞态；
 * 2) 补全 WebChromeClient（onJsAlert/onJsConfirm/onJsPrompt）防止页面提示框卡死灰色遮罩；
 * 3) 多时机即时捕获 fdm.lzu.edu.cn 的 MOD_AUTH_CAS 与 sso.lzu.edu.cn 的 CASTGC。
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CasWebLoginDialog(
    title: String = "零冲突官方认证",
    clearCookiesFirst: Boolean = true,
    onDismiss: () -> Unit,
    onAuthenticated: (modAuthCas: String, casTgc: String) -> Unit,
) {
    var loadProgress by remember { mutableIntStateOf(10) }
    var statusTip by remember { mutableStateOf("正在准备兰州大学官方统一身份认证页...") }
    var captured by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onDismiss()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.destroy()
                webViewRef = null
            }
        }
    }

    fun tryCaptureSession(url: String?, cm: CookieManager) {
        if (captured) return
        cm.flush()
        val fdmBundle = HeadlessCasRefresher.collectFdmCookieBundle(cm)
        val modAuth = HeadlessCasRefresher.extractCookieValue(fdmBundle, "MOD_AUTH_CAS")
        val onFdmPage = url?.contains("fdm.lzu.edu.cn") == true &&
            !url.contains("/iap/login") &&
            !url.contains("sso.lzu.edu.cn")
        if (!modAuth.isNullOrBlank() && onFdmPage) {
            val ssoSnapshot = HeadlessCasRefresher.collectSsoCookieSnapshot(cm)
            cm.flush()
            captured = true
            if (BuildConfig.DEBUG) {
                val fdmKeys = HeadlessCasRefresher.parseCookiePairs(fdmBundle).keys
                val ssoKeys = HeadlessCasRefresher.extractDiagnosticKeys(ssoSnapshot)
                Log.d(TAG_CAS_WEB, "Session captured on ${Uri.parse(url).path}, fdmKeys=$fdmKeys, ssoKeys=$ssoKeys")
            }
            onAuthenticated(fdmBundle, ssoSnapshot)
        }
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "CAS 网页通道 · 自动隔离 Cookie 不顶兰大 App",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                statusTip = "正在重新加载官方认证页..."
                                webViewRef?.loadUrl(FdmApi.DEFAULT_ENTRY)
                            },
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新")
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding(),
            ) {
                if (loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(
                    text = statusTip,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { context ->
                        if (BuildConfig.DEBUG) {
                            WebView.setWebContentsDebuggingEnabled(true)
                        }
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)

                        WebView(context).apply {
                            webViewRef = this
                            cm.setAcceptThirdPartyCookies(this, true)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                javaScriptCanOpenWindowsAutomatically = true
                                setSupportMultipleWindows(false)
                                userAgentString = FdmApi.UA
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                useWideViewPort = true
                                loadWithOverviewMode = false
                                builtInZoomControls = false
                                displayZoomControls = false
                                cacheMode = WebSettings.LOAD_DEFAULT
                            }

                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress
                                }

                                override fun onJsAlert(
                                    view: WebView?,
                                    url: String?,
                                    message: String?,
                                    result: JsResult?,
                                ): Boolean {
                                    if (BuildConfig.DEBUG) Log.d(TAG_CAS_WEB, "onJsAlert: $message")
                                    AlertDialog.Builder(context)
                                        .setTitle("页面提示")
                                        .setMessage(message.orEmpty())
                                        .setPositiveButton("确定") { _, _ -> result?.confirm() }
                                        .setOnCancelListener { result?.cancel() }
                                        .show()
                                    return true
                                }

                                override fun onJsConfirm(
                                    view: WebView?,
                                    url: String?,
                                    message: String?,
                                    result: JsResult?,
                                ): Boolean {
                                    if (BuildConfig.DEBUG) Log.d(TAG_CAS_WEB, "onJsConfirm: $message")
                                    AlertDialog.Builder(context)
                                        .setTitle("确认操作")
                                        .setMessage(message.orEmpty())
                                        .setPositiveButton("确定") { _, _ -> result?.confirm() }
                                        .setNegativeButton("取消") { _, _ -> result?.cancel() }
                                        .setOnCancelListener { result?.cancel() }
                                        .show()
                                    return true
                                }

                                override fun onJsPrompt(
                                    view: WebView?,
                                    url: String?,
                                    message: String?,
                                    defaultValue: String?,
                                    result: JsPromptResult?,
                                ): Boolean {
                                    val input = EditText(context).apply { setText(defaultValue.orEmpty()) }
                                    AlertDialog.Builder(context)
                                        .setTitle("页面输入")
                                        .setMessage(message.orEmpty())
                                        .setView(input)
                                        .setPositiveButton("确定") { _, _ -> result?.confirm(input.text?.toString().orEmpty()) }
                                        .setNegativeButton("取消") { _, _ -> result?.cancel() }
                                        .setOnCancelListener { result?.cancel() }
                                        .show()
                                    return true
                                }

                                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                    if (BuildConfig.DEBUG && consoleMessage != null) {
                                        Log.d(
                                            TAG_CAS_WEB,
                                            "console[${consoleMessage.messageLevel()}]: ${consoleMessage.message()}",
                                        )
                                    }
                                    return super.onConsoleMessage(consoleMessage)
                                }
                            }

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    val uri = request?.url ?: return false
                                    val scheme = uri.scheme?.lowercase().orEmpty()
                                    if (scheme != "http" && scheme != "https") {
                                        if (BuildConfig.DEBUG) Log.d(TAG_CAS_WEB, "Blocked non-http scheme: $scheme")
                                        return true
                                    }
                                    return false
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    if (BuildConfig.DEBUG && url != null) {
                                        val u = runCatching { Uri.parse(url) }.getOrNull()
                                        Log.d(TAG_CAS_WEB, "onPageStarted host=${u?.host} path=${u?.path}")
                                    }
                                    statusTip = when {
                                        url?.contains("sso.lzu.edu.cn") == true ->
                                            "请在下方兰大官方页面输入校园卡号、密码与图形验证码登录"
                                        url?.contains("fdm.lzu.edu.cn") == true ->
                                            "正在同步辅导猫会话，请稍候..."
                                        else -> "加载中..."
                                    }
                                    tryCaptureSession(url, cm)
                                }

                                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                    super.doUpdateVisitedHistory(view, url, isReload)
                                    if (url?.contains("sso.lzu.edu.cn") == true) {
                                        view?.evaluateJavascript(LZU_SSO_MODAL_FIX_JS, null)
                                    }
                                    tryCaptureSession(url, cm)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    loadProgress = 100
                                    if (url?.contains("sso.lzu.edu.cn") == true) {
                                        view?.evaluateJavascript(LZU_SSO_MODAL_FIX_JS, null)
                                    }
                                    if (BuildConfig.DEBUG && url != null) {
                                        val u = runCatching { Uri.parse(url) }.getOrNull()
                                        Log.d(TAG_CAS_WEB, "onPageFinished host=${u?.host} path=${u?.path}")
                                    }
                                    tryCaptureSession(url, cm)
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                            error?.description?.toString().orEmpty()
                                        } else ""
                                        statusTip = "页面加载受阻（$desc），请检查网络或点击右上角刷新"
                                        if (BuildConfig.DEBUG) Log.w(TAG_CAS_WEB, "MainFrame error: $desc")
                                    }
                                }
                            }

                            // 严格等异步清 Cookie 完成后再发起首次加载，防止与验证码/会话 Cookie 竞态
                            if (clearCookiesFirst) {
                                clearCache(true)
                                cm.removeAllCookies {
                                    cm.flush()
                                    post { loadUrl(FdmApi.DEFAULT_ENTRY) }
                                }
                            } else {
                                loadUrl(FdmApi.DEFAULT_ENTRY)
                            }
                        }
                    },
                )
            }
        }
    }
}
