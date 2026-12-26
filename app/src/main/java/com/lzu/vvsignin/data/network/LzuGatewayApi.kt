package com.lzu.vvsignin.data.network

import android.os.Build
import com.lzu.vvsignin.data.network.model.GatewayLoginResult
import com.lzu.vvsignin.data.network.model.GatewayResponse
import com.lzu.vvsignin.data.network.model.LoginData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 兰州大学官方移动门户网关接口客户端（gateway.lzu.edu.cn:9000）。
 * 负责校园卡账密登录、短信二次认证与签发 CAS ST 票据。
 */
class LzuGatewayApi(
    private val baseUrl: String = DEFAULT_GATEWAY,
    private val client: OkHttpClient = defaultClient(),
) {

    companion object {
        const val DEFAULT_GATEWAY = "https://gateway.lzu.edu.cn:9000"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()

        private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json;charset=UTF-8".toMediaType()

    /**
     * 校园卡号 + 密码登录。
     * code=1 表示直接成功；code=20001 表示网关要求官方短信二次认证（返回 sessionId）。
     */
    suspend fun loginV2(
        username: String,
        password: String,
        deviceId: String,
        appOs: Int = 1,
        osRelease: String = runCatching { Build.VERSION.RELEASE }.getOrNull().orEmpty().ifBlank { "14" },
    ): GatewayLoginResult = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("app_os", JsonPrimitive(appOs.coerceIn(1, 2)))
            put("name", JsonPrimitive(username))
            put("pwd", JsonPrimitive(password))
            put("device_id", JsonPrimitive(deviceId))
            put("divece_system", JsonPrimitive(osRelease))
        }.toString()

        val encrypted = LzuCrypto.encryptToHex(payload)
        val req = Request.Builder()
            .url("$baseUrl/eusp-unify-terminal/app-user/loginV2")
            .post(encrypted.toRequestBody(jsonMediaType))
            .header("Transfer-Encrypt", "true")
            .build()

        try {
            val gw = executeGateway<LoginData>(req, decryptResp = true)
            val data = gw.data
            when {
                gw.code == 1 && !data?.loginToken.isNullOrBlank() && !data?.gatewayToken.isNullOrBlank() -> {
                    GatewayLoginResult.Success(data!!.loginToken!!, data.gatewayToken!!)
                }
                gw.code == 20001 && !data?.sessionId.isNullOrBlank() -> {
                    GatewayLoginResult.NeedSms(
                        sessionId = data!!.sessionId!!,
                        message = gw.message.ifBlank { "新设备登录需完成官方短信验证" },
                    )
                }
                else -> GatewayLoginResult.Failure(
                    message = gw.message.ifBlank { "登录失败（code=${gw.code}）" },
                )
            }
        } catch (e: IOException) {
            GatewayLoginResult.Failure("网络连接失败：${e.message ?: "请检查网络"}", isNetwork = true)
        } catch (e: Exception) {
            GatewayLoginResult.Failure(e.message ?: "登录异常")
        }
    }

    /** 发送官方短信验证码（表单 POST，不加密） */
    suspend fun sendPhoneCaptcha(deviceId: String, sessionId: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val form = FormBody.Builder()
                .add("deviceId", deviceId)
                .add("sessionId", sessionId)
                .build()
            val req = Request.Builder()
                .url("$baseUrl/eusp-unify-terminal/app-user/sendPhoneCaptcha")
                .post(form)
                .build()
            val gw = executeGateway<String>(req, decryptResp = false)
            if (gw.code != 1) error(gw.message.ifBlank { "短信验证码发送失败（code=${gw.code}）" })
            gw.message.ifBlank { "短信验证码已发送" }
        }
    }

    /** 校验用户手动输入的官方短信验证码（表单 POST，不加密） */
    suspend fun verifyPhoneCaptcha(
        deviceId: String,
        sessionId: String,
        captcha: String,
        appOs: Int = 1,
    ): GatewayLoginResult = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("deviceId", deviceId)
            .add("sessionId", sessionId)
            .add("appOs", appOs.coerceIn(1, 2).toString())
            .add("captcha", captcha.trim())
            .build()
        val req = Request.Builder()
            .url("$baseUrl/eusp-unify-terminal/app-user/verifyPhoneCaptcha")
            .post(form)
            .build()
        try {
            val gw = executeGateway<LoginData>(req, decryptResp = false)
            val data = gw.data
            if (gw.code == 1 && !data?.loginToken.isNullOrBlank() && !data?.gatewayToken.isNullOrBlank()) {
                GatewayLoginResult.Success(data!!.loginToken!!, data.gatewayToken!!)
            } else {
                GatewayLoginResult.Failure(gw.message.ifBlank { "短信验证失败（code=${gw.code}）" })
            }
        } catch (e: IOException) {
            GatewayLoginResult.Failure("网络连接失败：${e.message ?: "请检查网络"}", isNetwork = true)
        } catch (e: Exception) {
            GatewayLoginResult.Failure(e.message ?: "短信验证异常")
        }
    }

    /** 为目标 service（如辅导猫 iap/loginSuccess）换取一次性 CAS ST 票据 */
    suspend fun getSt(
        loginToken: String,
        gatewayToken: String,
        service: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val query = "loginToken=${urlEncode(loginToken)}&serviceId=&service=${urlEncode(service)}"
            val req = Request.Builder()
                .url("$baseUrl/eusp-unify-terminal/app-user/getSt?$query")
                .get()
                .header("Authorization", gatewayToken)
                .header("Transfer-Encrypt", "true")
                .build()
            val gw = executeGateway<String>(req, decryptResp = true)
            if (gw.code != 1 || gw.data.isNullOrBlank()) {
                throw GatewayAuthException(gw.message.ifBlank { "获取登录票据失败（code=${gw.code}）" })
            }
            gw.data
        }
    }

    /** 拉取学生基本信息（用于首页展示姓名，失败不影响签到） */
    suspend fun fetchStudentName(loginToken: String, gatewayToken: String): String = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$baseUrl/eusp-unify-terminal/app-user/userInfo?loginToken=${urlEncode(loginToken)}")
                .get()
                .header("Authorization", gatewayToken)
                .header("Transfer-Encrypt", "true")
                .build()
            val gw = executeGateway<JsonElement>(req, decryptResp = true)
            val obj = when (val d = gw.data) {
                is JsonPrimitive -> runCatching { json.parseToJsonElement(d.content) as? JsonObject }.getOrNull()
                is JsonObject -> d
                else -> null
            } ?: return@runCatching ""
            listOf("name", "userName", "realName", "xm", "studentName")
                .firstNotNullOfOrNull { k -> (obj[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } }
                .orEmpty()
        }.getOrDefault("")
    }

    private inline fun <reified T> executeGateway(
        request: Request,
        decryptResp: Boolean,
    ): GatewayResponse<T> {
        client.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                if (resp.code >= 500) throw IOException("网关服务繁忙 (HTTP ${resp.code})")
                throw IllegalStateException("网关请求失败 (HTTP ${resp.code})")
            }
            val bodyText = if (decryptResp) LzuCrypto.decryptHex(raw) else raw
            return json.decodeFromString(bodyText)
        }
    }
}

class GatewayAuthException(message: String) : Exception(message)
