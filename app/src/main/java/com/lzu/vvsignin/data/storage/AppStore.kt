package com.lzu.vvsignin.data.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.vvDataStore: DataStore<Preferences> by preferencesDataStore(name = "vv_signin_prefs")

enum class AuthMode(val label: String, val badge: String) {
    CAS_WEB_ZERO_CONFLICT(
        label = "零冲突 CAS 模式（推荐）",
        badge = "零冲突 · 不顶兰大 App",
    ),
    LZU_GATEWAY(
        label = "兰大网关全自动模式",
        badge = "网关模式",
    ),
}

enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    VESNA_LIGHT("初春霜白"),
    VESNA_DARK("至冬星夜"),
}

enum class LocationMode(val label: String, val description: String) {
    REAL_GPS_THEN_FENCE_FALLBACK(
        label = "真实定位优先（失败回退围栏）",
        description = "优先获取手机真实位置并转 BD-09；若息屏超时或偏离围栏则自动改用围栏 80% 半径内随机点",
    ),
    FENCE_ONLY(
        label = "仅用围栏内随机点",
        description = "跳过系统定位请求，直接从任务围栏 80% 半径内均匀随机取点，最快且免定位权限",
    ),
}

enum class PhotoPickMode(val label: String) {
    RANDOM("随机选图"),
    ROTATE("按天轮换"),
    FIXED("固定首张"),
}

enum class WebhookType(val label: String, val hint: String) {
    NONE("关闭远程推送", ""),
    PUSHPLUS("PushPlus（微信推送）", "填写 PushPlus Token"),
    SERVERCHAN("Server酱 Turbo", "填写 SendKey（如 SCT...）"),
    WECOM_BOT("企业微信群机器人", "填写机器人 Webhook URL 或 Key"),
    CUSTOM_WEBHOOK("自定义 Webhook", "填写完整 HTTPS POST 地址"),
}

data class AuthSession(
    val authMode: AuthMode = AuthMode.CAS_WEB_ZERO_CONFLICT,
    val username: String = "",
    val password: String = "",
    val deviceId: String = "",
    val loginToken: String = "",
    val gatewayToken: String = "",
    val studentName: String = "",
    val fdmModAuthCas: String = "",
    val casTgc: String = "",
    val gatewayAppOs: Int = 1,
) {
    val isLoggedIn: Boolean
        get() = when (authMode) {
            AuthMode.CAS_WEB_ZERO_CONFLICT -> fdmModAuthCas.isNotBlank() || casTgc.isNotBlank()
            AuthMode.LZU_GATEWAY -> username.isNotBlank() && loginToken.isNotBlank() && gatewayToken.isNotBlank()
        }
}

data class AppSettings(
    val autoEnabled: Boolean = true,
    val scheduleHour: Int = 21,
    val scheduleMinute: Int = 5,
    val randomJitterSeconds: Int = 0,
    val locationMode: LocationMode = LocationMode.REAL_GPS_THEN_FENCE_FALLBACK,
    val photoPickMode: PhotoPickMode = PhotoPickMode.RANDOM,
    val fixedPhotoName: String = "",
    val webhookType: WebhookType = WebhookType.NONE,
    val webhookTarget: String = "",
    val notifyOnSuccess: Boolean = true,
    val notifyOnSkip: Boolean = false,
    val lastSuccessDate: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val extremeKeepAlive: Boolean = false,
    val disclaimerAccepted: Boolean = false,
    val lastUpdateCheckAt: Long = 0L,
    val lastSeenNoticeId: String = "",
) {
    val formattedScheduleTime: String
        get() = "%02d:%02d".format(scheduleHour, scheduleMinute)
}

/**
 * 凭据与配置读写接口（便于核心引擎做纯 JVM 单元测试）。
 */
interface CredentialStore {
    suspend fun getSession(): AuthSession
    suspend fun ensureDeviceId(): String
    suspend fun saveSession(session: AuthSession)
    suspend fun updateTokens(loginToken: String, gatewayToken: String, studentName: String? = null)
    suspend fun updateFdmCookies(modAuthCas: String, casTgc: String? = null, studentName: String? = null)
    suspend fun clearSession()
    suspend fun getSettings(): AppSettings
    suspend fun markSuccessDate(yyyyMmDd: String)
}

class AppStore(
    private val context: Context,
    private val cipher: SecretCipher = AndroidKeystoreCipher(),
) : CredentialStore {

    private object Keys {
        val AUTH_MODE = stringPreferencesKey("auth_mode")
        val ENC_USERNAME = stringPreferencesKey("enc_username")
        val ENC_PASSWORD = stringPreferencesKey("enc_password")
        val DEVICE_ID = stringPreferencesKey("device_id")
        val ENC_LOGIN_TOKEN = stringPreferencesKey("enc_login_token")
        val ENC_GATEWAY_TOKEN = stringPreferencesKey("enc_gateway_token")
        val STUDENT_NAME = stringPreferencesKey("student_name")
        val ENC_MOD_AUTH_CAS = stringPreferencesKey("enc_mod_auth_cas")
        val ENC_CAS_TGC = stringPreferencesKey("enc_cas_tgc")
        val GATEWAY_APP_OS = intPreferencesKey("gateway_app_os")

        val AUTO_ENABLED = booleanPreferencesKey("auto_enabled")
        val SCHEDULE_HOUR = intPreferencesKey("schedule_hour")
        val SCHEDULE_MINUTE = intPreferencesKey("schedule_minute")
        val RANDOM_JITTER = intPreferencesKey("random_jitter_sec")
        val LOCATION_MODE = stringPreferencesKey("location_mode")
        val PHOTO_PICK_MODE = stringPreferencesKey("photo_pick_mode")
        val FIXED_PHOTO_NAME = stringPreferencesKey("fixed_photo_name")
        val WEBHOOK_TYPE = stringPreferencesKey("webhook_type")
        val ENC_WEBHOOK_TARGET = stringPreferencesKey("enc_webhook_target")
        val NOTIFY_ON_SUCCESS = booleanPreferencesKey("notify_on_success")
        val NOTIFY_ON_SKIP = booleanPreferencesKey("notify_on_skip")
        val LAST_SUCCESS_DATE = stringPreferencesKey("last_success_date")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val EXTREME_KEEP_ALIVE = booleanPreferencesKey("extreme_keep_alive")
        val DISCLAIMER_ACCEPTED = booleanPreferencesKey("disclaimer_accepted")
        val LAST_UPDATE_CHECK_AT = longPreferencesKey("last_update_check_at")
        val LAST_SEEN_NOTICE_ID = stringPreferencesKey("last_seen_notice_id")
    }

    val sessionFlow: Flow<AuthSession> = context.vvDataStore.data.map { prefs -> prefs.toSession() }
    val settingsFlow: Flow<AppSettings> = context.vvDataStore.data.map { prefs -> prefs.toSettings() }

    private fun Preferences.toSession(): AuthSession {
        val storedMode = this[Keys.AUTH_MODE]
        val loginToken = cipher.decrypt(this[Keys.ENC_LOGIN_TOKEN].orEmpty())
        val modAuthCas = cipher.decrypt(this[Keys.ENC_MOD_AUTH_CAS].orEmpty())
        val casTgc = cipher.decrypt(this[Keys.ENC_CAS_TGC].orEmpty())
        // 兼容 v1.0 升级用户：若旧版存有 loginToken 且未写过 AUTH_MODE，保持兼容
        val resolvedMode = when {
            !storedMode.isNullOrBlank() -> runCatching { AuthMode.valueOf(storedMode) }.getOrDefault(AuthMode.CAS_WEB_ZERO_CONFLICT)
            loginToken.isNotBlank() && modAuthCas.isBlank() && casTgc.isBlank() -> AuthMode.LZU_GATEWAY
            else -> AuthMode.CAS_WEB_ZERO_CONFLICT
        }
        return AuthSession(
            authMode = resolvedMode,
            username = cipher.decrypt(this[Keys.ENC_USERNAME].orEmpty()),
            password = cipher.decrypt(this[Keys.ENC_PASSWORD].orEmpty()),
            deviceId = this[Keys.DEVICE_ID].orEmpty(),
            loginToken = loginToken,
            gatewayToken = cipher.decrypt(this[Keys.ENC_GATEWAY_TOKEN].orEmpty()),
            studentName = this[Keys.STUDENT_NAME].orEmpty(),
            fdmModAuthCas = modAuthCas,
            casTgc = casTgc,
            gatewayAppOs = (this[Keys.GATEWAY_APP_OS] ?: 1).coerceIn(1, 2),
        )
    }

    private fun Preferences.toSettings(): AppSettings = AppSettings(
        autoEnabled = this[Keys.AUTO_ENABLED] ?: true,
        scheduleHour = (this[Keys.SCHEDULE_HOUR] ?: 21).coerceIn(0, 23),
        scheduleMinute = (this[Keys.SCHEDULE_MINUTE] ?: 5).coerceIn(0, 59),
        randomJitterSeconds = (this[Keys.RANDOM_JITTER] ?: 0).coerceIn(0, 300),
        locationMode = runCatching {
            LocationMode.valueOf(this[Keys.LOCATION_MODE] ?: LocationMode.REAL_GPS_THEN_FENCE_FALLBACK.name)
        }.getOrDefault(LocationMode.REAL_GPS_THEN_FENCE_FALLBACK),
        photoPickMode = runCatching {
            PhotoPickMode.valueOf(this[Keys.PHOTO_PICK_MODE] ?: PhotoPickMode.RANDOM.name)
        }.getOrDefault(PhotoPickMode.RANDOM),
        fixedPhotoName = this[Keys.FIXED_PHOTO_NAME].orEmpty(),
        webhookType = runCatching {
            WebhookType.valueOf(this[Keys.WEBHOOK_TYPE] ?: WebhookType.NONE.name)
        }.getOrDefault(WebhookType.NONE),
        webhookTarget = cipher.decrypt(this[Keys.ENC_WEBHOOK_TARGET].orEmpty()),
        notifyOnSuccess = this[Keys.NOTIFY_ON_SUCCESS] ?: true,
        notifyOnSkip = this[Keys.NOTIFY_ON_SKIP] ?: false,
        lastSuccessDate = this[Keys.LAST_SUCCESS_DATE].orEmpty(),
        themeMode = runCatching {
            ThemeMode.valueOf(this[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
        }.getOrDefault(ThemeMode.SYSTEM),
        extremeKeepAlive = this[Keys.EXTREME_KEEP_ALIVE] ?: false,
        disclaimerAccepted = this[Keys.DISCLAIMER_ACCEPTED] ?: false,
        lastUpdateCheckAt = this[Keys.LAST_UPDATE_CHECK_AT] ?: 0L,
        lastSeenNoticeId = this[Keys.LAST_SEEN_NOTICE_ID].orEmpty(),
    )

    override suspend fun getSession(): AuthSession = context.vvDataStore.data.first().toSession()

    override suspend fun ensureDeviceId(): String {
        val current = context.vvDataStore.data.first()[Keys.DEVICE_ID].orEmpty()
        if (current.isNotBlank()) return current
        val generated = UUID.randomUUID().toString()
        context.vvDataStore.edit { it[Keys.DEVICE_ID] = generated }
        return generated
    }

    override suspend fun saveSession(session: AuthSession) {
        val devId = session.deviceId.ifBlank { ensureDeviceId() }
        context.vvDataStore.edit { prefs ->
            prefs[Keys.AUTH_MODE] = session.authMode.name
            prefs[Keys.ENC_USERNAME] = cipher.encrypt(session.username)
            prefs[Keys.ENC_PASSWORD] = cipher.encrypt(session.password)
            prefs[Keys.DEVICE_ID] = devId
            prefs[Keys.ENC_LOGIN_TOKEN] = cipher.encrypt(session.loginToken)
            prefs[Keys.ENC_GATEWAY_TOKEN] = cipher.encrypt(session.gatewayToken)
            prefs[Keys.STUDENT_NAME] = session.studentName
            prefs[Keys.ENC_MOD_AUTH_CAS] = cipher.encrypt(session.fdmModAuthCas)
            prefs[Keys.ENC_CAS_TGC] = cipher.encrypt(session.casTgc)
            prefs[Keys.GATEWAY_APP_OS] = session.gatewayAppOs.coerceIn(1, 2)
        }
    }

    override suspend fun updateTokens(loginToken: String, gatewayToken: String, studentName: String?) {
        context.vvDataStore.edit { prefs ->
            prefs[Keys.ENC_LOGIN_TOKEN] = cipher.encrypt(loginToken)
            prefs[Keys.ENC_GATEWAY_TOKEN] = cipher.encrypt(gatewayToken)
            if (!studentName.isNullOrBlank()) {
                prefs[Keys.STUDENT_NAME] = studentName
            }
        }
    }

    override suspend fun updateFdmCookies(modAuthCas: String, casTgc: String?, studentName: String?) {
        context.vvDataStore.edit { prefs ->
            prefs[Keys.ENC_MOD_AUTH_CAS] = cipher.encrypt(modAuthCas)
            if (!casTgc.isNullOrBlank()) {
                prefs[Keys.ENC_CAS_TGC] = cipher.encrypt(casTgc)
            }
            if (!studentName.isNullOrBlank()) {
                prefs[Keys.STUDENT_NAME] = studentName
            }
        }
    }

    override suspend fun clearSession() {
        context.vvDataStore.edit { prefs ->
            prefs.remove(Keys.AUTH_MODE)
            prefs.remove(Keys.ENC_USERNAME)
            prefs.remove(Keys.ENC_PASSWORD)
            prefs.remove(Keys.ENC_LOGIN_TOKEN)
            prefs.remove(Keys.ENC_GATEWAY_TOKEN)
            prefs.remove(Keys.STUDENT_NAME)
            prefs.remove(Keys.ENC_MOD_AUTH_CAS)
            prefs.remove(Keys.ENC_CAS_TGC)
            prefs.remove(Keys.LAST_SUCCESS_DATE)
        }
    }

    override suspend fun getSettings(): AppSettings = context.vvDataStore.data.first().toSettings()

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        context.vvDataStore.edit { prefs ->
            val updated = transform(prefs.toSettings())
            prefs[Keys.AUTO_ENABLED] = updated.autoEnabled
            prefs[Keys.SCHEDULE_HOUR] = updated.scheduleHour.coerceIn(0, 23)
            prefs[Keys.SCHEDULE_MINUTE] = updated.scheduleMinute.coerceIn(0, 59)
            prefs[Keys.RANDOM_JITTER] = updated.randomJitterSeconds.coerceIn(0, 300)
            prefs[Keys.LOCATION_MODE] = updated.locationMode.name
            prefs[Keys.PHOTO_PICK_MODE] = updated.photoPickMode.name
            prefs[Keys.FIXED_PHOTO_NAME] = updated.fixedPhotoName
            prefs[Keys.WEBHOOK_TYPE] = updated.webhookType.name
            prefs[Keys.ENC_WEBHOOK_TARGET] = cipher.encrypt(updated.webhookTarget.trim())
            prefs[Keys.NOTIFY_ON_SUCCESS] = updated.notifyOnSuccess
            prefs[Keys.NOTIFY_ON_SKIP] = updated.notifyOnSkip
            prefs[Keys.LAST_SUCCESS_DATE] = updated.lastSuccessDate
            prefs[Keys.THEME_MODE] = updated.themeMode.name
            prefs[Keys.EXTREME_KEEP_ALIVE] = updated.extremeKeepAlive
            prefs[Keys.DISCLAIMER_ACCEPTED] = updated.disclaimerAccepted
            prefs[Keys.LAST_UPDATE_CHECK_AT] = updated.lastUpdateCheckAt
            prefs[Keys.LAST_SEEN_NOTICE_ID] = updated.lastSeenNoticeId
        }
    }

    override suspend fun markSuccessDate(yyyyMmDd: String) {
        context.vvDataStore.edit { it[Keys.LAST_SUCCESS_DATE] = yyyyMmDd }
    }
}
