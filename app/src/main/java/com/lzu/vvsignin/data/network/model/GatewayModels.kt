package com.lzu.vvsignin.data.network.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Locale

@Serializable
data class GatewayResponse<T>(
    val code: Int = 0,
    val message: String = "",
    val data: T? = null,
)

@Serializable
data class LoginData(
    @SerialName("login_token") val loginToken: String? = null,
    @SerialName("gateway_token") val gatewayToken: String? = null,
    @SerialName("reset_pwd_token") val resetPwdToken: String? = null,
    @SerialName("need_conf_security") val needConfSecurity: String? = null,
    val ways: List<String>? = null,
    @SerialName("session_id") val sessionId: String? = null,
)

sealed interface GatewayLoginResult {
    data class Success(val loginToken: String, val gatewayToken: String) : GatewayLoginResult
    data class NeedSms(val sessionId: String, val message: String) : GatewayLoginResult
    data class Failure(val message: String, val isNetwork: Boolean = false) : GatewayLoginResult
}

enum class FdmCategory(val label: String) {
    SIGNED("已签到"),
    UNSIGNED("未签到"),
    LEAVE("已请假"),
    REGISTER_LEAVE("免签/登记"),
}

private val fdmTimeFmt = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
}

data class FdmTask(
    val category: FdmCategory,
    val stuSignWid: String,
    val signInstanceWid: String,
    val signWid: String,
    val taskName: String,
    val senderUserName: String,
    val beginTime: String,
    val endTime: String,
    val rateSignDate: String,
    val isLate: Boolean,
) {
    val beginTimeMillis: Long?
        get() = fdmTimeFmt.get()?.let { fmt -> runCatching { fmt.parse(beginTime)?.time }.getOrNull() }

    fun isInSignWindow(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val fmt = fdmTimeFmt.get() ?: return false
        val begin = runCatching { fmt.parse(beginTime)?.time }.getOrNull() ?: return false
        val end = runCatching { fmt.parse(endTime)?.time }.getOrNull() ?: return false
        return nowMillis in begin..end
    }

    fun isSignableAt(nowMillis: Long = System.currentTimeMillis()): Boolean =
        (category == FdmCategory.UNSIGNED || category == FdmCategory.REGISTER_LEAVE) && isInSignWindow(nowMillis)

    val timeRange: String
        get() = "${beginTime.substringAfter(" ")} - ${endTime.substringAfter(" ")}"
}

data class FdmFence(
    val address: String,
    val longitude: Double,
    val latitude: Double,
    val radius: Double,
)

data class FdmTaskDetail(
    val signMode: Int,
    val isPhoto: Boolean,
    val photoTip: String,
    val fences: List<FdmFence>,
    val allowOutOfFence: Boolean,
    val signInstanceWid: String,
    val taskName: String,
    val senderUserName: String,
    val beginTime: String,
    val endTime: String,
) {
    val unsupportedHint: String?
        get() = when (signMode) {
            1, 2, 4 -> "该任务需扫码签到，请前往企业微信手动完成"
            3 -> "该任务需 IoT 设备签到，请前往企业微信手动完成"
            5 -> "该任务需 NFC 签到，请前往企业微信手动完成"
            else -> null
        }
}
