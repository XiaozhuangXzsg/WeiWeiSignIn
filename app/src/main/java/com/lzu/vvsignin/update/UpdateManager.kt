package com.lzu.vvsignin.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.lzu.vvsignin.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

@Serializable
data class NoticeManifest(
    val latestVersion: String = "",
    val apkUrl: String = "",
    val releasePageUrl: String = "",
    val changelog: String = "",
    val forceUpdate: Boolean = false,
    val noticeId: String = "",
    val noticeTitle: String = "",
    val noticeBody: String = "",
)

data class UpdateCheckResult(
    val hasUpdate: Boolean,
    val latestVersion: String,
    val changelog: String,
    val apkUrl: String,
    val releasePageUrl: String,
    val forceUpdate: Boolean,
    val noticeId: String,
    val noticeTitle: String,
    val noticeBody: String,
)

object SemVer {
    /** 比较语义化版本号：remote > current 时返回 true（自动忽略前缀 v/V 与后缀） */
    fun isNewer(remote: String, current: String): Boolean {
        val r = parse(remote)
        val c = parse(current)
        val maxLen = maxOf(r.size, c.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    private fun parse(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore('-')
        if (cleaned.isBlank()) return emptyList()
        return cleaned.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
    }
}

/**
 * GitHub 静默更新检测 + 开发者主动推送管理器：
 * 1) 优先通过多源加速拉取仓库根目录 notice.json（可随时主动推公告/强更）；
 * 2) 兜底查询 GitHub Releases latest API（仅发 Release 也可自动检测）；
 * 3) 支持应用内直下 APK 并通过 FileProvider 安全拉起系统安装器。
 */
class UpdateManager(
    private val repo: String = BuildConfig.GITHUB_REPO,
    private val currentVersion: String = BuildConfig.VERSION_NAME,
    private val client: OkHttpClient = defaultClient(),
    private val customNoticeUrls: List<String>? = null,
    private val customReleaseApiUrl: String? = null,
) {

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private val json = Json { ignoreUnknownKeys = true }

    private fun noticeUrls(): List<String> = customNoticeUrls ?: listOf(
        "https://cdn.jsdelivr.net/gh/$repo@main/notice.json",
        "https://ghfast.top/https://raw.githubusercontent.com/$repo/main/notice.json",
        "https://raw.githubusercontent.com/$repo/main/notice.json",
    )

    private fun releaseApiUrl(): String =
        customReleaseApiUrl ?: "https://api.github.com/repos/$repo/releases/latest"

    suspend fun checkForUpdates(): Result<UpdateCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            val notice = fetchNoticeManifest()
            val release = fetchLatestRelease()

            val bestVersion = listOfNotNull(
                notice?.latestVersion?.takeIf { it.isNotBlank() },
                release?.latestVersion?.takeIf { it.isNotBlank() },
            ).maxWithOrNull { a, b ->
                when {
                    SemVer.isNewer(a, b) -> 1
                    SemVer.isNewer(b, a) -> -1
                    else -> 0
                }
            }.orEmpty()

            val useRelease = release != null && (notice == null || SemVer.isNewer(release.latestVersion, notice.latestVersion))
            val apkUrl = if (useRelease) {
                release!!.apkUrl.ifBlank { notice?.apkUrl.orEmpty() }
            } else {
                notice?.apkUrl.orEmpty().ifBlank { release?.apkUrl.orEmpty() }
            }
            val changelog = if (useRelease) {
                release!!.changelog.ifBlank { notice?.changelog.orEmpty() }
            } else {
                notice?.changelog.orEmpty().ifBlank { release?.changelog.orEmpty() }
            }
            val releasePage = notice?.releasePageUrl.orEmpty()
                .ifBlank { release?.releasePageUrl.orEmpty() }
                .ifBlank { "https://github.com/$repo/releases" }

            if (notice == null && release == null) {
                error("无法连接 GitHub 或加速源，请稍后重试")
            }

            UpdateCheckResult(
                hasUpdate = bestVersion.isNotBlank() && SemVer.isNewer(bestVersion, currentVersion),
                latestVersion = bestVersion.ifBlank { currentVersion },
                changelog = changelog.ifBlank { "常规稳定性优化与兼容性改进" },
                apkUrl = apkUrl,
                releasePageUrl = releasePage,
                forceUpdate = notice?.forceUpdate == true,
                noticeId = notice?.noticeId.orEmpty(),
                noticeTitle = notice?.noticeTitle.orEmpty(),
                noticeBody = notice?.noticeBody.orEmpty(),
            )
        }
    }

    private fun fetchNoticeManifest(): NoticeManifest? {
        for (url in noticeUrls()) {
            val parsed = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", "WeiWeiSignIn/$currentVersion")
                    .header("Cache-Control", "no-cache")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty().trim()
                    if (body.startsWith("{")) json.decodeFromString<NoticeManifest>(body) else null
                }
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun fetchLatestRelease(): NoticeManifest? = runCatching {
        val req = Request.Builder()
            .url(releaseApiUrl())
            .get()
            .header("User-Agent", "WeiWeiSignIn/$currentVersion")
            .header("Accept", "application/vnd.github+json")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val obj = json.parseToJsonElement(resp.body?.string().orEmpty()) as? JsonObject ?: return@use null
            val tag = (obj["tag_name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val body = (obj["body"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val htmlUrl = (obj["html_url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val apkAsset = (obj["assets"] as? JsonArray)?.firstNotNullOfOrNull { el ->
                val a = el as? JsonObject ?: return@firstNotNullOfOrNull null
                val name = (a["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val dl = (a["browser_download_url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (name.endsWith(".apk", ignoreCase = true) && dl.isNotBlank()) dl else null
            }.orEmpty()
            if (tag.isBlank()) return@use null
            NoticeManifest(
                latestVersion = tag.removePrefix("v").removePrefix("V"),
                apkUrl = apkAsset,
                releasePageUrl = htmlUrl,
                changelog = body,
            )
        }
    }.getOrNull()

    /** 下载 APK 到应用私有 cacheDir/updates/ 目录（带国内代理自动回退） */
    suspend fun downloadApk(
        context: Context,
        rawUrl: String,
        onProgress: (Int) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(rawUrl.startsWith("https://") || rawUrl.startsWith("http://")) { "无效的 APK 下载地址" }
            val candidates = if (rawUrl.contains("github.com") && !rawUrl.contains("ghfast.top")) {
                listOf("https://ghfast.top/$rawUrl", rawUrl)
            } else {
                listOf(rawUrl)
            }

            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val target = File(dir, "weiwei-update.apk")
            var lastError: Throwable? = null

            for (url in candidates) {
                try {
                    val req = Request.Builder()
                        .url(url)
                        .get()
                        .header("User-Agent", "WeiWeiSignIn/$currentVersion")
                        .build()
                    val dlClient = client.newBuilder()
                        .readTimeout(90, TimeUnit.SECONDS)
                        .build()
                    dlClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val body = resp.body ?: error("响应体为空")
                        val total = body.contentLength()
                        val tmp = File(dir, "weiwei-update.apk.tmp")
                        body.byteStream().use { input ->
                            FileOutputStream(tmp).use { output ->
                                val buf = ByteArray(16 * 1024)
                                var readSum = 0L
                                var lastPct = -1
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    output.write(buf, 0, n)
                                    readSum += n
                                    if (total > 0) {
                                        val pct = ((readSum * 100) / total).toInt().coerceIn(0, 100)
                                        if (pct != lastPct) {
                                            lastPct = pct
                                            onProgress(pct)
                                        }
                                    }
                                }
                            }
                        }
                        if (target.exists()) target.delete()
                        if (!tmp.renameTo(target)) {
                            tmp.copyTo(target, overwrite = true)
                            tmp.delete()
                        }
                        onProgress(100)
                        return@runCatching target
                    }
                } catch (e: Exception) {
                    lastError = e
                }
            }
            throw lastError ?: IllegalStateException("APK 下载失败")
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
