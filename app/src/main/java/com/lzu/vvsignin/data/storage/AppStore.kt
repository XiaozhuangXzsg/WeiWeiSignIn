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
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private val Context.vvDataStore: DataStore<Preferences> by preferencesDataStore(name = "vv_signin_prefs")

@Serializable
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

/**
 * 单个完全隔离的账号档案（每个账号拥有独立 id、Cookie、deviceId、自动开关、签到日期与健康状态）。
 */
@Serializable
data class AuthSession(
    val id: String = UUID.randomUUID().toString(),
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
    val autoEnabled: Boolean = true,
    val lastSuccessDate: String = "",
    val lastSuccessTime: String = "",
    val lastHealthCheckAt: Long = 0L,
    val lastHealthOk: Boolean = true,
    val lastHealthSummary: String = "等待首次账号状态检测",
    val lastSsoTouchAt: Long = 0L,
    val lastRefreshDiagnostic: String = "",
) {
    val isLoggedIn: Boolean
        get() = when (authMode) {
            AuthMode.CAS_WEB_ZERO_CONFLICT -> fdmModAuthCas.isNotBlank() || casTgc.isNotBlank()
            AuthMode.LZU_GATEWAY -> username.isNotBlank() && loginToken.isNotBlank() && gatewayToken.isNotBlank()
        }

    val displayName: String
        get() = when {
            studentName.isNotBlank() -> studentName
            username.isNotBlank() -> username
            else -> "账号-${id.take(4)}"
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
    val lastSuccessTime: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val extremeKeepAlive: Boolean = false,
    val disclaimerAccepted: Boolean = false,
    val tutorialCompleted: Boolean = false,
    val lastUpdateCheckAt: Long = 0L,
    val lastNotifiedUpdateVersion: String = "",
    val lastSeenNoticeId: String = "",
    val lastHealthCheckAt: Long = 0L,
    val lastHealthOk: Boolean = true,
    val lastHealthSummary: String = "等待首次账号状态检测",
    val lastSsoTouchAt: Long = 0L,
    val lastRefreshDiagnostic: String = "",
) {
    val formattedScheduleTime: String
        get() = "%02d:%02d".format(scheduleHour, scheduleMinute)
}

/**
 * 多账号凭据与配置读写接口（兼顾单账号旧测试无缝兼容）。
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

    // 多账号扩展接口（默认委托单账号，便于老单测假实现零改动兼容）
    suspend fun listAccounts(): List<AuthSession> {
        val cur = getSession()
        return if (cur.isLoggedIn) listOf(cur) else emptyList()
    }

    suspend fun getAccount(accountId: String): AuthSession? =
        listAccounts().firstOrNull { it.id == accountId } ?: getSession().takeIf { it.isLoggedIn }

    suspend fun upsertAccount(account: AuthSession, makeActive: Boolean = false) = saveSession(account)

    suspend fun removeAccount(accountId: String) = clearSession()

    suspend fun setActiveAccount(accountId: String) {}

    suspend fun updateAccountTokens(
        accountId: String,
        loginToken: String,
        gatewayToken: String,
        studentName: String? = null,
    ) = updateTokens(loginToken, gatewayToken, studentName)

    suspend fun updateAccountFdmCookies(
        accountId: String,
        modAuthCas: String,
        casTgc: String? = null,
        studentName: String? = null,
        ssoTouchAt: Long? = null,
        diagnostic: String? = null,
    ) = updateFdmCookies(modAuthCas, casTgc, studentName)

    suspend fun updateAccountCasDiagnostics(
        accountId: String,
        ssoTouchAt: Long? = null,
        diagnostic: String,
    ) {}

    suspend fun markAccountSuccessDate(accountId: String, yyyyMmDd: String) = markSuccessDate(yyyyMmDd)

    suspend fun updateAccountHealth(
        accountId: String,
        checkedAt: Long,
        isHealthy: Boolean,
        summary: String,
    ) {}

    suspend fun setAccountAutoEnabled(accountId: String, enabled: Boolean) {}
}

class AppStore(
    private val context: Context,
    private val cipher: SecretCipher = AndroidKeystoreCipher(),
) : CredentialStore {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private object Keys {
        // 多账号整表硬件加密存储
        val ENC_ACCOUNTS_JSON = stringPreferencesKey("enc_accounts_json")
        val ACTIVE_ACCOUNT_ID = stringPreferencesKey("active_account_id")

        // 兼容 v1/v2.0 单账号旧键（用于首次升级自动无感迁移）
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
        val LAST_SUCCESS_TIME = stringPreferencesKey("last_success_time")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val EXTREME_KEEP_ALIVE = booleanPreferencesKey("extreme_keep_alive")
        val DISCLAIMER_ACCEPTED = booleanPreferencesKey("disclaimer_accepted")
        val TUTORIAL_COMPLETED = booleanPreferencesKey("tutorial_completed")
        val LAST_UPDATE_CHECK_AT = longPreferencesKey("last_update_check_at")
        val LAST_NOTIFIED_UPDATE_VERSION = stringPreferencesKey("last_notified_update_version")
        val LAST_SEEN_NOTICE_ID = stringPreferencesKey("last_seen_notice_id")
        val LAST_HEALTH_CHECK_AT = longPreferencesKey("last_health_check_at")
        val LAST_HEALTH_OK = booleanPreferencesKey("last_health_ok")
        val LAST_HEALTH_SUMMARY = stringPreferencesKey("last_health_summary")
    }

    val accountsFlow: Flow<List<AuthSession>> = context.vvDataStore.data.map { prefs -> prefs.decodeAccounts() }
    val sessionFlow: Flow<AuthSession> = context.vvDataStore.data.map { prefs -> prefs.resolveActiveSession() }
    val settingsFlow: Flow<AppSettings> = context.vvDataStore.data.map { prefs -> prefs.toSettings() }

    private fun Preferences.decodeAccounts(): List<AuthSession> {
        val rawEnc = this[Keys.ENC_ACCOUNTS_JSON].orEmpty()
        if (rawEnc.isNotBlank()) {
            val plain = cipher.decrypt(rawEnc)
            val parsed = runCatching { json.decodeFromString<List<AuthSession>>(plain) }.getOrNull()
            if (parsed != null) return parsed.filter { it.isLoggedIn }
        }
        // 自动无缝兼容迁移 v1/v2.0 旧单账号凭据
        val legacy = decodeLegacySingleSession()
        return if (legacy.isLoggedIn) listOf(legacy) else emptyList()
    }

    private fun Preferences.resolveActiveSession(): AuthSession {
        val list = decodeAccounts()
        if (list.isEmpty()) return AuthSession()
        val activeId = this[Keys.ACTIVE_ACCOUNT_ID].orEmpty()
        return list.firstOrNull { it.id == activeId } ?: list.first()
    }

    private fun Preferences.decodeLegacySingleSession(): AuthSession {
        val storedMode = this[Keys.AUTH_MODE]
        val loginToken = cipher.decrypt(this[Keys.ENC_LOGIN_TOKEN].orEmpty())
        val modAuthCas = cipher.decrypt(this[Keys.ENC_MOD_AUTH_CAS].orEmpty())
        val casTgc = cipher.decrypt(this[Keys.ENC_CAS_TGC].orEmpty())
        val resolvedMode = when {
            !storedMode.isNullOrBlank() -> runCatching { AuthMode.valueOf(storedMode) }.getOrDefault(AuthMode.CAS_WEB_ZERO_CONFLICT)
            loginToken.isNotBlank() && modAuthCas.isBlank() && casTgc.isBlank() -> AuthMode.LZU_GATEWAY
            else -> AuthMode.CAS_WEB_ZERO_CONFLICT
        }
        return AuthSession(
            id = "primary-migrated",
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
            autoEnabled = true,
            lastSuccessDate = this[Keys.LAST_SUCCESS_DATE].orEmpty(),
            lastSuccessTime = this[Keys.LAST_SUCCESS_TIME].orEmpty(),
            lastHealthCheckAt = this[Keys.LAST_HEALTH_CHECK_AT] ?: 0L,
            lastHealthOk = this[Keys.LAST_HEALTH_OK] ?: true,
            lastHealthSummary = this[Keys.LAST_HEALTH_SUMMARY] ?: "等待首次账号状态检测",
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
        lastSuccessTime = this[Keys.LAST_SUCCESS_TIME].orEmpty(),
        themeMode = runCatching {
            ThemeMode.valueOf(this[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
        }.getOrDefault(ThemeMode.SYSTEM),
        extremeKeepAlive = this[Keys.EXTREME_KEEP_ALIVE] ?: false,
        disclaimerAccepted = this[Keys.DISCLAIMER_ACCEPTED] ?: false,
        tutorialCompleted = this[Keys.TUTORIAL_COMPLETED] ?: false,
        lastUpdateCheckAt = this[Keys.LAST_UPDATE_CHECK_AT] ?: 0L,
        lastNotifiedUpdateVersion = this[Keys.LAST_NOTIFIED_UPDATE_VERSION].orEmpty(),
        lastSeenNoticeId = this[Keys.LAST_SEEN_NOTICE_ID].orEmpty(),
        lastHealthCheckAt = this[Keys.LAST_HEALTH_CHECK_AT] ?: 0L,
        lastHealthOk = this[Keys.LAST_HEALTH_OK] ?: true,
        lastHealthSummary = this[Keys.LAST_HEALTH_SUMMARY] ?: "等待首次账号状态检测",
    )

    override suspend fun listAccounts(): List<AuthSession> =
        context.vvDataStore.data.first().decodeAccounts()

    override suspend fun getAccount(accountId: String): AuthSession? =
        listAccounts().firstOrNull { it.id == accountId }

    override suspend fun getSession(): AuthSession =
        context.vvDataStore.data.first().resolveActiveSession()

    override suspend fun ensureDeviceId(): String = UUID.randomUUID().toString()

    override suspend fun saveSession(session: AuthSession) {
        upsertAccount(session, makeActive = true)
    }

    override suspend fun upsertAccount(account: AuthSession, makeActive: Boolean) {
        val normalized = account.copy(
            id = account.id.ifBlank { UUID.randomUUID().toString() },
            deviceId = account.deviceId.ifBlank { UUID.randomUUID().toString() },
        )
        context.vvDataStore.edit { prefs ->
            val current = prefs.decodeAccounts().toMutableList()
            val idx = current.indexOfFirst { it.id == normalized.id }
            if (idx >= 0) {
                current[idx] = normalized
            } else {
                current.add(normalized)
            }
            prefs[Keys.ENC_ACCOUNTS_JSON] = cipher.encrypt(json.encodeToString(current))
            if (makeActive || prefs[Keys.ACTIVE_ACCOUNT_ID].isNullOrBlank()) {
                prefs[Keys.ACTIVE_ACCOUNT_ID] = normalized.id
            }
            clearLegacyKeys(prefs)
        }
    }

    override suspend fun removeAccount(accountId: String) {
        context.vvDataStore.edit { prefs ->
            val updated = prefs.decodeAccounts().filterNot { it.id == accountId }
            if (updated.isEmpty()) {
                prefs.remove(Keys.ENC_ACCOUNTS_JSON)
                prefs.remove(Keys.ACTIVE_ACCOUNT_ID)
                prefs.remove(Keys.LAST_SUCCESS_DATE)
                prefs.remove(Keys.LAST_SUCCESS_TIME)
            } else {
                prefs[Keys.ENC_ACCOUNTS_JSON] = cipher.encrypt(json.encodeToString(updated))
                if (prefs[Keys.ACTIVE_ACCOUNT_ID] == accountId) {
                    prefs[Keys.ACTIVE_ACCOUNT_ID] = updated.first().id
                }
            }
            clearLegacyKeys(prefs)
        }
    }

    override suspend fun setActiveAccount(accountId: String) {
        context.vvDataStore.edit { prefs ->
            val list = prefs.decodeAccounts()
            if (list.any { it.id == accountId }) {
                prefs[Keys.ACTIVE_ACCOUNT_ID] = accountId
            }
        }
    }

    override suspend fun updateTokens(loginToken: String, gatewayToken: String, studentName: String?) {
        val active = getSession()
        if (active.isLoggedIn) {
            updateAccountTokens(active.id, loginToken, gatewayToken, studentName)
        }
    }

    override suspend fun updateAccountTokens(
        accountId: String,
        loginToken: String,
        gatewayToken: String,
        studentName: String?,
    ) {
        mutateAccount(accountId) { acc ->
            acc.copy(
                loginToken = loginToken,
                gatewayToken = gatewayToken,
                studentName = if (!studentName.isNullOrBlank()) studentName else acc.studentName,
            )
        }
    }

    override suspend fun updateFdmCookies(modAuthCas: String, casTgc: String?, studentName: String?) {
        val active = getSession()
        if (active.isLoggedIn) {
            updateAccountFdmCookies(active.id, modAuthCas, casTgc, studentName)
        }
    }

    override suspend fun updateAccountFdmCookies(
        accountId: String,
        modAuthCas: String,
        casTgc: String?,
        studentName: String?,
        ssoTouchAt: Long?,
        diagnostic: String?,
    ) {
        mutateAccount(accountId) { acc ->
            acc.copy(
                fdmModAuthCas = modAuthCas,
                casTgc = if (!casTgc.isNullOrBlank()) casTgc else acc.casTgc,
                studentName = if (!studentName.isNullOrBlank()) studentName else acc.studentName,
                lastSsoTouchAt = ssoTouchAt ?: acc.lastSsoTouchAt,
                lastRefreshDiagnostic = diagnostic ?: acc.lastRefreshDiagnostic,
            )
        }
    }

    override suspend fun updateAccountCasDiagnostics(
        accountId: String,
        ssoTouchAt: Long?,
        diagnostic: String,
    ) {
        mutateAccount(accountId) { acc ->
            acc.copy(
                lastSsoTouchAt = ssoTouchAt ?: acc.lastSsoTouchAt,
                lastRefreshDiagnostic = diagnostic,
            )
        }
    }

    override suspend fun markSuccessDate(yyyyMmDd: String) {
        val active = getSession()
        if (active.isLoggedIn) {
            markAccountSuccessDate(active.id, yyyyMmDd)
        }
    }

    override suspend fun markAccountSuccessDate(accountId: String, yyyyMmDd: String) {
        val hhMm = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        context.vvDataStore.edit { prefs ->
            val current = prefs.decodeAccounts().map { acc ->
                if (acc.id == accountId) {
                    acc.copy(lastSuccessDate = yyyyMmDd, lastSuccessTime = hhMm)
                } else acc
            }
            if (current.isNotEmpty()) {
                prefs[Keys.ENC_ACCOUNTS_JSON] = cipher.encrypt(json.encodeToString(current))
                clearLegacyKeys(prefs)
            }
            prefs[Keys.LAST_SUCCESS_DATE] = yyyyMmDd
            prefs[Keys.LAST_SUCCESS_TIME] = hhMm
        }
    }

    override suspend fun updateAccountHealth(
        accountId: String,
        checkedAt: Long,
        isHealthy: Boolean,
        summary: String,
    ) {
        mutateAccount(accountId) { acc ->
            acc.copy(
                lastHealthCheckAt = checkedAt,
                lastHealthOk = isHealthy,
                lastHealthSummary = summary,
            )
        }
    }

    override suspend fun setAccountAutoEnabled(accountId: String, enabled: Boolean) {
        mutateAccount(accountId) { acc -> acc.copy(autoEnabled = enabled) }
    }

    override suspend fun clearSession() {
        context.vvDataStore.edit { prefs ->
            prefs.remove(Keys.ENC_ACCOUNTS_JSON)
            prefs.remove(Keys.ACTIVE_ACCOUNT_ID)
            prefs.remove(Keys.LAST_SUCCESS_DATE)
            prefs.remove(Keys.LAST_SUCCESS_TIME)
            clearLegacyKeys(prefs)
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
            prefs[Keys.LAST_SUCCESS_TIME] = updated.lastSuccessTime
            prefs[Keys.THEME_MODE] = updated.themeMode.name
            prefs[Keys.EXTREME_KEEP_ALIVE] = updated.extremeKeepAlive
            prefs[Keys.DISCLAIMER_ACCEPTED] = updated.disclaimerAccepted
            prefs[Keys.TUTORIAL_COMPLETED] = updated.tutorialCompleted
            prefs[Keys.LAST_UPDATE_CHECK_AT] = updated.lastUpdateCheckAt
            prefs[Keys.LAST_NOTIFIED_UPDATE_VERSION] = updated.lastNotifiedUpdateVersion
            prefs[Keys.LAST_SEEN_NOTICE_ID] = updated.lastSeenNoticeId
            prefs[Keys.LAST_HEALTH_CHECK_AT] = updated.lastHealthCheckAt
            prefs[Keys.LAST_HEALTH_OK] = updated.lastHealthOk
            prefs[Keys.LAST_HEALTH_SUMMARY] = updated.lastHealthSummary
        }
    }

    private suspend fun mutateAccount(accountId: String, transform: (AuthSession) -> AuthSession) {
        context.vvDataStore.edit { prefs ->
            val list = prefs.decodeAccounts()
            if (list.isEmpty()) return@edit
            val updated = list.map { if (it.id == accountId) transform(it) else it }
            prefs[Keys.ENC_ACCOUNTS_JSON] = cipher.encrypt(json.encodeToString(updated))
            clearLegacyKeys(prefs)
        }
    }

    private fun clearLegacyKeys(prefs: androidx.datastore.preferences.core.MutablePreferences) {
        prefs.remove(Keys.AUTH_MODE)
        prefs.remove(Keys.ENC_USERNAME)
        prefs.remove(Keys.ENC_PASSWORD)
        prefs.remove(Keys.ENC_LOGIN_TOKEN)
        prefs.remove(Keys.ENC_GATEWAY_TOKEN)
        prefs.remove(Keys.STUDENT_NAME)
        prefs.remove(Keys.ENC_MOD_AUTH_CAS)
        prefs.remove(Keys.ENC_CAS_TGC)
    }
}
