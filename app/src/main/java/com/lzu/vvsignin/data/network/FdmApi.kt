package com.lzu.vvsignin.data.network

import com.lzu.vvsignin.data.network.model.FdmCategory
import com.lzu.vvsignin.data.network.model.FdmFence
import com.lzu.vvsignin.data.network.model.FdmTask
import com.lzu.vvsignin.data.network.model.FdmTaskDetail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 兰州大学辅导猫（fdm.lzu.edu.cn）查寝签到 API 客户端。
 *
 * 支持两条认证/续期链路：
 * 1) 零冲突 CAS 模式（默认推荐，100% 不碰兰大 App 网关）：
 *    - 优先直接复用加密持久化的 MOD_AUTH_CAS；
 *    - 失效时携带持久化的 sso.lzu.edu.cn CASTGC 走标准 302 链无感换取全新 MOD_AUTH_CAS；
 * 2) 兰大网关模式（备用）：
 *    - 入口 302 -> iap/login -> sso/login -> 网关 getSt -> loginSuccess -> MOD_AUTH_CAS。
 */
class FdmApi(
    private val baseUrl: String = DEFAULT_BASE,
    baseClient: OkHttpClient = defaultBaseClient(),
) {

    companion object {
        const val DEFAULT_BASE = "https://fdm.lzu.edu.cn/wec-counselor-attendance-apps"
        const val DEFAULT_ENTRY = "$DEFAULT_BASE/student/mobileStudent/index.html"
        const val UA = "Mozilla/5.0 (Linux; Android 15; wv) MicroMessenger/8.0.47"
        private val HEX_32 = Regex("^[0-9A-Fa-f]{32}$")

        fun defaultBaseClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    class FdmException(message: String, val isAuth: Boolean = false) : Exception(message)
    class CasSessionExpiredException(message: String) : Exception(message)

    private class MemoryCookieJar : CookieJar {
        private val store = LinkedHashMap<String, Cookie>()

        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val now = System.currentTimeMillis()
            for (c in cookies) {
                val key = "${c.domain}|${c.path}|${c.name}"
                if (c.expiresAt <= now) store.remove(key) else store[key] = c
            }
        }

        @Synchronized
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            val it = store.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value.expiresAt <= now) it.remove()
            }
            return store.values.filter { it.matches(url) }
        }

        @Synchronized
        fun putCookie(cookie: Cookie) {
            store["${cookie.domain}|${cookie.path}|${cookie.name}"] = cookie
        }

        @Synchronized
        fun getValue(name: String): String? =
            store.values.lastOrNull { it.name == name && it.expiresAt > System.currentTimeMillis() }?.value

        @Synchronized
        fun has(name: String): Boolean = getValue(name) != null

        @Synchronized
        fun exportHostBundle(host: String): String {
            val now = System.currentTimeMillis()
            val merged = LinkedHashMap<String, String>()
            for (c in store.values) {
                if (c.expiresAt > now && (c.domain == host || host.endsWith(".${c.domain}"))) {
                    merged[c.name] = c.value
                }
            }
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        @Synchronized
        fun clear() = store.clear()
    }

    private val entryUrl = "$baseUrl/student/mobileStudent/index.html"
    private val baseHost = baseUrl.toHttpUrl().host
    private val jar = MemoryCookieJar()
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json;charset=UTF-8".toMediaType()

    private val sessionClient = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(jar)
        .build()

    private val uploadClient = baseClient.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    fun hasSession(): Boolean = jar.has("MOD_AUTH_CAS")

    fun exportModAuthCas(): String? = jar.getValue("MOD_AUTH_CAS")

    fun exportFdmCookieBundle(): String = jar.exportHostBundle(baseHost)

    fun exportCasTgc(): String? = jar.getValue("CASTGC")

    /**
     * 从本机加密存储恢复辅导猫持久化会话（冷启动零认证、不顶号）。
     * 兼容旧版单值 MOD_AUTH_CAS 以及新版完整 "MOD_AUTH_CAS=...; _WEU=...; route=..." Cookie 包。
     */
    fun restoreModAuthCas(modAuthCas: String) {
        val raw = modAuthCas.trim()
        if (raw.isBlank()) return
        val expiresAt = System.currentTimeMillis() + 30L * 86_400_000L
        if ('=' in raw) {
            raw.split(';').forEach { part ->
                val trimmed = part.trim()
                val idx = trimmed.indexOf('=')
                if (idx > 0) {
                    val name = trimmed.substring(0, idx).trim()
                    val value = trimmed.substring(idx + 1).trim()
                    if (name.isNotBlank() && value.isNotBlank()) {
                        jar.putCookie(
                            Cookie.Builder()
                                .name(name)
                                .value(value)
                                .domain(baseHost)
                                .path("/")
                                .expiresAt(expiresAt)
                                .build(),
                        )
                    }
                }
            }
        } else {
            val cookie = Cookie.Builder()
                .name("MOD_AUTH_CAS")
                .value(raw)
                .domain(baseHost)
                .path("/")
                .expiresAt(expiresAt)
                .build()
            jar.putCookie(cookie)
        }
    }

    fun clearSession() = jar.clear()

    /**
     * 零冲突 CAS 无感续期：
     * 全程不调用兰大 App 网关，仅携带持久化的 CASTGC 走标准 CAS 302 链刷新 MOD_AUTH_CAS。
     * 若 sso 返回 200（说明 CASTGC 也已过期需登录页），抛出 [CasSessionExpiredException]。
     */
    suspend fun fdmLoginWithCasTgc(casTgc: String): Pair<String, String> = withContext(Dispatchers.IO) {
        val cleanTgc = casTgc.trim()
        if (cleanTgc.isBlank()) {
            throw CasSessionExpiredException("尚未授权 CAS 会话，请打开薇薇签到完成登录")
        }
        jar.clear()

        val (c1, loc1) = getNoRedirect(entryUrl)
        if (loc1.isNullOrBlank()) {
            val existing = jar.getValue("MOD_AUTH_CAS")
            if (!existing.isNullOrBlank()) return@withContext existing to cleanTgc
            throw FdmException("查寝入口跳转异常 (HTTP $c1)")
        }
        val iapLoginUrl = resolveUrl(entryUrl, loc1)

        val (c2, loc2) = getNoRedirect(iapLoginUrl)
        if (loc2.isNullOrBlank()) throw FdmException("IAP 跳转异常 (HTTP $c2)")
        val ssoUrl = resolveUrl(iapLoginUrl, loc2)

        // 把持久化 CASTGC 注入到 SSO 目标域，实现服务端自动签发 ST 重定向
        val ssoHost = ssoUrl.toHttpUrl().host
        jar.putCookie(
            Cookie.Builder()
                .name("CASTGC")
                .value(cleanTgc)
                .domain(ssoHost)
                .path("/")
                .expiresAt(System.currentTimeMillis() + 30L * 86_400_000L)
                .build(),
        )

        var currentUrl = ssoUrl
        var hops = 0
        while (hops < 8) {
            val (code, loc) = getNoRedirect(currentUrl)
            if (jar.has("MOD_AUTH_CAS")) break
            if (code in 300..399 && !loc.isNullOrBlank()) {
                currentUrl = resolveUrl(currentUrl, loc)
                hops++
            } else {
                // SSO 返回 200 登录表单，说明 CASTGC 确实已过期
                throw CasSessionExpiredException("CAS 免登会话已过期，请打开薇薇签到重新登录一次（不影响兰大 App）")
            }
        }

        val freshMod = jar.getValue("MOD_AUTH_CAS")
            ?: throw CasSessionExpiredException("CAS 续期未签发 MOD_AUTH_CAS，请打开薇薇签到重新登录")
        val latestTgc = jar.getValue("CASTGC") ?: cleanTgc
        freshMod to latestTgc
    }

    /**
     * 兰大网关模式 5 步认证链，成功后 MOD_AUTH_CAS 入罐并返回 Cookie 值供持久化。
     */
    suspend fun fdmLogin(
        loginToken: String,
        gatewayToken: String,
        gatewayApi: LzuGatewayApi,
    ): String = withContext(Dispatchers.IO) {
        jar.clear()

        val (c1, loc1) = getNoRedirect(entryUrl)
        if (loc1.isNullOrBlank()) {
            val existing = jar.getValue("MOD_AUTH_CAS")
            if (!existing.isNullOrBlank()) return@withContext existing
            throw FdmException("查寝入口重定向异常 (HTTP $c1)")
        }
        val iapLoginUrl = resolveUrl(entryUrl, loc1)

        val (c2, loc2) = getNoRedirect(iapLoginUrl)
        if (loc2.isNullOrBlank()) throw FdmException("IAP 认证跳转异常 (HTTP $c2)")
        val ssoUrl = resolveUrl(iapLoginUrl, loc2)
        val encodedService = extractQueryParam(ssoUrl, "service")
            ?: throw FdmException("未解析到 CAS service 参数")
        val service = URLDecoder.decode(encodedService, "UTF-8")

        val st = gatewayApi.getSt(loginToken, gatewayToken, service).getOrElse { err ->
            if (err is IOException) throw err
            throw FdmException(err.message ?: "网关票据获取失败", isAuth = true)
        }
        if (st.isBlank()) throw FdmException("网关返回空 ST 票据", isAuth = true)

        val sep = if ('?' in service) '&' else '?'
        val loginSuccessUrl = "$service${sep}ticket=${URLEncoder.encode(st, "UTF-8")}"
        val (_, loc4) = getNoRedirect(loginSuccessUrl)

        var nextLoc = loc4
        var base = loginSuccessUrl
        var hops = 0
        while (!nextLoc.isNullOrBlank() && hops < 4) {
            val target = resolveUrl(base, nextLoc)
            val (_, next) = getNoRedirect(target)
            base = target
            nextLoc = next
            hops++
            if (jar.has("MOD_AUTH_CAS")) break
        }

        jar.getValue("MOD_AUTH_CAS")
            ?: throw FdmException("认证链完成但未写入 MOD_AUTH_CAS 会话", isAuth = true)
    }

    /** 轻量只读接口，探活会话是否真实有效 */
    suspend fun intervalMonths(): JsonObject =
        api("/student/attendance/getStuIntervalMonths", buildJsonObject {}).datasObj()

    /** 从本月查寝统计拉取学生姓名（零冲突 CAS 模式下无须调用兰大网关即可获知姓名） */
    suspend fun fetchStudentName(): String = runCatching {
        val month = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
        val datas = api(
            "/student/attendance/getSignStatisticsInfoByMonth",
            buildJsonObject { put("statisticYearMonth", month) },
        ).datasObj()
        (datas["stuInfo"] as? JsonObject)?.str("stuName").orEmpty()
    }.getOrDefault("")

    /** 获取今日查寝任务列表 */
    suspend fun runningTasks(): List<FdmTask> {
        val datas = api("/student/attendance/getStuAttendacesInOneDay", buildJsonObject {}).datasObj()
        return parseTasks(datas)
    }

    /** 获取单条任务详情（定位围栏、是否需拍照、签到模式） */
    suspend fun detail(signInstanceWid: String, signWid: String): FdmTaskDetail {
        val datas = api(
            "/student/attendance/detailSignInstance",
            buildJsonObject {
                put("signInstanceWid", signInstanceWid)
                put("signWid", signWid)
            },
        ).datasObj()
        return datas.toDetail()
    }

    /** 风控校验：返回 true 表示触发点选/滑块风控，必须中止自动提交 */
    suspend fun checkValidation(): Boolean {
        val env = api(
            "/student/attendance/checkValidation",
            buildJsonObject {
                put("deviceId", "")
                put("qrUuid", "")
            },
        )
        return ((env["datas"] as? JsonObject)?.get("validation") as? JsonPrimitive)?.booleanOrNull == true
    }

    /** 拍照直传 OSS：getUploadPolicy -> multipart 直传 -> previewAttachment 取 URL */
    suspend fun uploadPhoto(jpegBytes: ByteArray): String {
        val policy = api(
            "/student/attendance/getUploadPolicy",
            buildJsonObject { put("fileType", 1) },
        ).datasObj()

        val host = policy.str("host")
        val form = policy["formData"] as? JsonObject
        if (host.isBlank() || form == null) throw FdmException("获取拍照上传凭证失败")

        val fileName = policy.str("fileName").ifBlank { "photo" }
        val ossKey = "$fileName.png"
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM).apply {
            form.forEach { (k, v) ->
                val value = if (k == "key") ossKey else (v as? JsonPrimitive)?.contentOrNull.orEmpty()
                addFormDataPart(k, value)
            }
            addFormDataPart(
                "file",
                ossKey.substringAfterLast('/'),
                jpegBytes.toRequestBody("image/jpeg".toMediaType()),
            )
        }.build()

        val uploadReq = Request.Builder()
            .url(host)
            .post(multipart)
            .header("User-Agent", UA)
            .build()

        withContext(Dispatchers.IO) {
            uploadClient.newCall(uploadReq).execute().use { resp ->
                if (!resp.isSuccessful) throw FdmException("照片 OSS 上传失败 (HTTP ${resp.code})")
            }
        }
        return previewAttachment(ossKey)
    }

    private suspend fun previewAttachment(ossKey: String): String {
        val env = api(
            "/student/attendance/previewAttachment",
            buildJsonObject { put("ossKey", ossKey) },
        )
        val url = when (val d = env["datas"]) {
            is JsonPrimitive -> d.contentOrNull
            is JsonObject -> d.str("url")
            else -> null
        }
        return url?.takeIf { it.isNotBlank() } ?: throw FdmException("获取照片访问地址失败")
    }

    /** 提交查寝签到 */
    suspend fun submitSign(
        signInstanceWid: String,
        longitude: Double,
        latitude: Double,
        isMalposition: Int,
        abnormalReason: String,
        signPhotoUrl: String,
        position: String,
    ) {
        api(
            "/student/attendance/submitSign",
            buildJsonObject {
                put("signInstanceWid", signInstanceWid)
                put("longitude", longitude)
                put("latitude", latitude)
                put("isMalposition", isMalposition)
                put("abnormalReason", abnormalReason)
                put("signPhotoUrl", signPhotoUrl)
                put("position", position)
                put("ticket", "")
                put("uaIsCpadaily", false)
                put("deviceId", "")
                put("systemName", "")
                put("systemVersion", "")
                put("model", "")
            },
        )
    }

    private suspend fun api(path: String, body: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(baseUrl + path)
            .post(body.toString().toRequestBody(jsonMediaType))
            .header("User-Agent", UA)
            .header("Content-Type", "application/json;charset=UTF-8")
            .header("X-Requested-With", "XMLHttpRequest")
            .build()

        sessionClient.newCall(req).execute().use { resp ->
            if (resp.code in 300..399) throw FdmException("查寝会话已失效 (HTTP ${resp.code})", isAuth = true)
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                if (resp.code >= 500) throw IOException("查寝服务繁忙 (HTTP ${resp.code})")
                throw FdmException("查寝请求失败 (HTTP ${resp.code})")
            }

            val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                ?: throw FdmException("会话失效（非 JSON 响应）", isAuth = true)

            val code = (obj["code"] as? JsonPrimitive)?.contentOrNull
            val datas = obj["datas"] as? JsonObject

            val hasLoginFlag = (datas?.get("WEC-HASLOGIN") as? JsonPrimitive)?.contentOrNull
            if (hasLoginFlag.equals("false", ignoreCase = true)) {
                throw FdmException("查寝会话脱钩（WEC-HASLOGIN=false）", isAuth = true)
            }

            if (code != "0") {
                val msg = (obj["message"] as? JsonPrimitive)?.contentOrNull.orEmpty().ifBlank { "操作失败" }
                val isAuth = (code != null && HEX_32.matches(code)) ||
                    msg.contains("登录") || msg.contains("权限") || msg.contains("失效")
                throw FdmException(msg, isAuth = isAuth)
            }

            if (path.contains("getStuIntervalMonths") && (datas?.get("rows") as? JsonArray).isNullOrEmpty()) {
                throw FdmException("会话探活返回空壳", isAuth = true)
            }
            obj
        }
    }

    private fun getNoRedirect(url: String): Pair<Int, String?> {
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", UA)
            .build()
        sessionClient.newCall(req).execute().use { resp ->
            return resp.code to resp.header("Location")
        }
    }

    private fun resolveUrl(base: String, location: String): String =
        base.toHttpUrl().resolve(location)?.toString() ?: location

    private fun extractQueryParam(url: String, name: String): String? =
        Regex("[?&]$name=([^&#]*)").find(url)?.groupValues?.get(1)

    private fun JsonObject.datasObj(): JsonObject = this["datas"] as? JsonObject ?: buildJsonObject {}

    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.intOrZero(key: String): Int =
        (this[key] as? JsonPrimitive)?.intOrNull ?: str(key).toIntOrNull() ?: 0

    private fun parseTasks(datas: JsonObject): List<FdmTask> {
        val out = mutableListOf<FdmTask>()
        fun collect(field: String, category: FdmCategory) {
            (datas[field] as? JsonArray)?.forEach { el ->
                (el as? JsonObject)?.let { obj ->
                    out.add(
                        FdmTask(
                            category = category,
                            stuSignWid = obj.str("stuSignWid"),
                            signInstanceWid = obj.str("signInstanceWid"),
                            signWid = obj.str("signWid"),
                            taskName = obj.str("taskName"),
                            senderUserName = obj.str("senderUserName"),
                            beginTime = obj.str("singleTaskBeginTime"),
                            endTime = obj.str("singleTaskEndTime"),
                            rateSignDate = obj.str("rateSignDate"),
                            isLate = obj.str("late") == "1",
                        ),
                    )
                }
            }
        }
        collect("signedTasks", FdmCategory.SIGNED)
        collect("unSignedTasks", FdmCategory.UNSIGNED)
        collect("leaveTasks", FdmCategory.LEAVE)
        collect("registerLeaveTasks", FdmCategory.REGISTER_LEAVE)
        return out
    }

    private fun JsonObject.toDetail(): FdmTaskDetail {
        val fences = (this["signPlaceSelected"] as? JsonArray)?.mapNotNull { el ->
            (el as? JsonObject)?.let { p ->
                val lng = p.str("longitude").toDoubleOrNull()
                val lat = p.str("latitude").toDoubleOrNull()
                if (lng == null || lat == null) null
                else FdmFence(
                    address = p.str("address"),
                    longitude = lng,
                    latitude = lat,
                    radius = p.str("radius").toDoubleOrNull() ?: 0.0,
                )
            }
        }.orEmpty()
        val photoTip = (this["photograph"] as? JsonArray)?.firstOrNull()
            ?.let { (it as? JsonObject)?.str("content") }.orEmpty()

        return FdmTaskDetail(
            signMode = intOrZero("signMode"),
            isPhoto = intOrZero("isPhoto") == 1,
            photoTip = photoTip,
            fences = fences,
            allowOutOfFence = intOrZero("signCondition") == 1,
            signInstanceWid = str("signInstanceWid"),
            taskName = str("taskName"),
            senderUserName = str("senderUserName"),
            beginTime = str("singleTaskBeginTime"),
            endTime = str("singleTaskEndTime"),
        )
    }
}
