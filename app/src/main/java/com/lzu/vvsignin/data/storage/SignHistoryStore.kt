package com.lzu.vvsignin.data.storage

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
enum class SignLogStatus {
    SUCCESS,
    ALREADY_SIGNED,
    NO_ACTIVE_TASK,
    MANUAL_REQUIRED,
    NEED_SMS,
    NEED_CAS_RELOGIN,
    FAILED,
}

@Serializable
data class SignHistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestampMillis: Long = System.currentTimeMillis(),
    val accountId: String = "",
    val accountName: String = "",
    val triggerSource: String,
    val status: SignLogStatus,
    val taskName: String = "",
    val summary: String,
    val locationSource: String = "",
    val durationMs: Long = 0L,
    val detail: String = "",
)

interface HistorySink {
    suspend fun append(entry: SignHistoryEntry)
}

/**
 * 签到历史日志本地存储（最多保留最近 100 条，脱敏记录不落密码/Token/精确坐标）。
 */
class SignHistoryStore(context: Context) : HistorySink {

    companion object {
        private const val MAX_ENTRIES = 100
    }

    private val file = File(context.filesDir, "sign_history.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()

    private val _entries = MutableStateFlow<List<SignHistoryEntry>>(readSync())
    val entries: StateFlow<List<SignHistoryEntry>> = _entries.asStateFlow()

    private fun readSync(): List<SignHistoryEntry> {
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<SignHistoryEntry>>(file.readText(Charsets.UTF_8))
        }.getOrDefault(emptyList())
    }

    override suspend fun append(entry: SignHistoryEntry) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val updated = (listOf(entry) + readSync()).take(MAX_ENTRIES)
                writeAtomic(updated)
                _entries.value = updated
            }
        }
    }

    suspend fun clear() {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching { file.delete() }
                _entries.value = emptyList()
            }
        }
    }

    private fun writeAtomic(list: List<SignHistoryEntry>) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.encodeToString(list), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }
}
