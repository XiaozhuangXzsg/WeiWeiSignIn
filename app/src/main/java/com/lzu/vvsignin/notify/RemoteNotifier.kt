package com.lzu.vvsignin.notify

import com.lzu.vvsignin.data.storage.AppSettings
import com.lzu.vvsignin.data.storage.SignLogStatus
import com.lzu.vvsignin.data.storage.WebhookType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 可选远程消息推送器：支持 PushPlus、Server酱 Turbo、企业微信群机器人与自定义 Webhook。
 */
class RemoteNotifier(
    private val client: OkHttpClient = defaultClient(),
    private val pushPlusEndpoint: String = "https://www.pushplus.plus/send",
    private val serverChanBase: String = "https://sctapi.ftqq.com",
    private val wecomBotBase: String = "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=",
) {

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val jsonMediaType = "application/json;charset=UTF-8".toMediaType()

    suspend fun sendIfConfigured(
        settings: AppSettings,
        title: String,
        content: String,
        status: SignLogStatus,
    ): Result<String> {
        if (settings.webhookType == WebhookType.NONE || settings.webhookTarget.isBlank()) {
            return Result.success("未配置远程推送")
        }
        return send(settings.webhookType, settings.webhookTarget, title, content, status.name)
    }

    suspend fun sendTest(type: WebhookType, target: String): Result<String> {
        if (type == WebhookType.NONE) return Result.failure(IllegalArgumentException("请先选择推送渠道"))
        if (target.isBlank()) return Result.failure(IllegalArgumentException("请先填写 Token 或 Webhook 地址"))
        return send(
            type = type,
            target = target,
            title = "VV签到推送测试",
            content = "这是一条来自兰州大学晚点名「VV签到」的测试消息，远程推送通道已连通。",
            statusTag = "TEST",
        )
    }

    suspend fun send(
        type: WebhookType,
        target: String,
        title: String,
        content: String,
        statusTag: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = target.trim()
            val timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val fullText = "$content\n时间：$timeStr"

            val request = when (type) {
                WebhookType.NONE -> return@runCatching "已关闭"

                WebhookType.PUSHPLUS -> {
                    val body = buildJsonObject {
                        put("token", trimmed)
                        put("title", title)
                        put("content", fullText)
                        put("template", "txt")
                    }.toString()
                    Request.Builder()
                        .url(pushPlusEndpoint)
                        .post(body.toRequestBody(jsonMediaType))
                        .build()
                }

                WebhookType.SERVERCHAN -> {
                    val url = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                        trimmed
                    } else {
                        "$serverChanBase/$trimmed.send"
                    }
                    val body = buildJsonObject {
                        put("title", title)
                        put("desp", fullText)
                    }.toString()
                    Request.Builder()
                        .url(url)
                        .post(body.toRequestBody(jsonMediaType))
                        .build()
                }

                WebhookType.WECOM_BOT -> {
                    val url = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                        trimmed
                    } else {
                        "$wecomBotBase$trimmed"
                    }
                    val body = buildJsonObject {
                        put("msgtype", "markdown")
                        put(
                            "markdown",
                            buildJsonObject {
                                put("content", "### $title\n> $content\n> 时间：$timeStr")
                            },
                        )
                    }.toString()
                    Request.Builder()
                        .url(url)
                        .post(body.toRequestBody(jsonMediaType))
                        .build()
                }

                WebhookType.CUSTOM_WEBHOOK -> {
                    require(trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
                        "自定义 Webhook 必须以 http:// 或 https:// 开头"
                    }
                    val body = buildJsonObject {
                        put("title", title)
                        put("status", statusTag)
                        put("content", content)
                        put("timestamp", timeStr)
                    }.toString()
                    Request.Builder()
                        .url(trimmed)
                        .post(body.toRequestBody(jsonMediaType))
                        .build()
                }
            }

            client.newCall(request).execute().use { resp ->
                val respText = resp.body?.string().orEmpty().take(200)
                if (!resp.isSuccessful) error("HTTP ${resp.code}: $respText")
                "推送成功 (HTTP ${resp.code})"
            }
        }
    }
}
