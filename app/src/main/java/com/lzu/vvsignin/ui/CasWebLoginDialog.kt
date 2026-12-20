package com.lzu.vvsignin.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lzu.vvsignin.data.network.FdmApi

/**
 * 零冲突 CAS 官方登录 WebView 弹窗：
 * 1) 强制微信 WebView UA 并直开辅导猫正确入口，避免分享链接导致的「页面初始化失败」；
 * 2) 用户在兰大官方 sso.lzu.edu.cn 手动完成登录与图形验证码；
 * 3) 一旦跳转回 fdm.lzu.edu.cn 并落盘 MOD_AUTH_CAS，自动提取 MOD_AUTH_CAS + CASTGC 并关闭，
 *    全程零请求兰大 App 网关，100% 不顶掉官方兰大 App！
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
    var isLoading by remember { mutableStateOf(true) }
    var statusTip by remember { mutableStateOf("正在加载兰州大学官方统一身份认证页...") }
    var captured by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(title, fontWeight = FontWeight.Bold)
                            Text(
                                text = "走学校 CAS 网页通道 · 自动隔离 Cookie 不顶兰大 App",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                    },
                    actions = {
                        IconButton(onClick = { webViewRef?.loadUrl(FdmApi.DEFAULT_ENTRY) }) {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新")
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (isLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Text(
                    text = statusTip,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { context ->
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        if (clearCookiesFirst) {
                            cm.removeAllCookies(null)
                            cm.flush()
                        }

                        WebView(context).apply {
                            webViewRef = this
                            cm.setAcceptThirdPartyCookies(this, true)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                userAgentString = FdmApi.UA
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                useWideViewPort = true
                                loadWithOverviewMode = true
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    return false
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    isLoading = true
                                    statusTip = when {
                                        url?.contains("sso.lzu.edu.cn") == true ->
                                            "请在下方兰大官方页面输入校园卡号、密码与图形验证码登录"
                                        url?.contains("fdm.lzu.edu.cn") == true ->
                                            "正在验证辅导猫会话，请稍候..."
                                        else -> "加载中..."
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                    cm.flush()
                                    if (captured) return

                                    val fdmCookies = cm.getCookie("https://fdm.lzu.edu.cn").orEmpty()
                                    val modAuth = extractCookieValue(fdmCookies, "MOD_AUTH_CAS")
                                    if (!modAuth.isNullOrBlank() && url?.contains("fdm.lzu.edu.cn") == true && !url.contains("/iap/login")) {
                                        val ssoCookies = cm.getCookie("https://sso.lzu.edu.cn").orEmpty()
                                        val casTgc = extractCookieValue(ssoCookies, "CASTGC").orEmpty()
                                        captured = true
                                        onAuthenticated(modAuth, casTgc)
                                    }
                                }
                            }
                            loadUrl(FdmApi.DEFAULT_ENTRY)
                        }
                    },
                )
            }
        }
    }
}

private fun extractCookieValue(cookieHeader: String, name: String): String? {
    if (cookieHeader.isBlank()) return null
    return cookieHeader.split(';')
        .map { it.trim() }
        .firstOrNull { it.startsWith("$name=") }
        ?.substringAfter('=')
        ?.takeIf { it.isNotBlank() }
}
