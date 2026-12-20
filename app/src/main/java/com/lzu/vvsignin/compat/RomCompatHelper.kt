package com.lzu.vvsignin.compat

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

enum class RomFamily(
    val displayName: String,
    val keepAliveGuide: String,
) {
    XIAOMI(
        displayName = "小米 / 红米 (HyperOS / MIUI)",
        keepAliveGuide = "1. 打开「应用设置 → 权限管理 → 自启动」勾选薇薇签到\n2. 省电策略改为「无限制」\n3. 多任务卡片下滑加锁（防一键清理）",
    ),
    OPPO_ONEPLUS(
        displayName = "OPPO / 一加 / 真我 (ColorOS)",
        keepAliveGuide = "1. 电池 → 应用耗电管理 → 薇薇签到 → 开启「允许完全后台行为」与「允许应用自启动」\n2. 多任务卡片点击右上角「锁定」",
    ),
    VIVO(
        displayName = "vivo / iQOO (OriginOS / FuntouchOS)",
        keepAliveGuide = "1. i管家 → 应用管理 → 权限管理 → 自启动 → 允许薇薇签到\n2. 电池 → 后台耗电管理 → 选择「允许后台高耗电」",
    ),
    HUAWEI(
        displayName = "华为 (EMUI / HarmonyOS 2~4)",
        keepAliveGuide = "1. 手机管家 → 应用启动管理 → 找到薇薇签到关闭「自动管理」\n2. 手动全开「允许自启动、允许关联启动、允许后台活动」",
    ),
    HONOR(
        displayName = "荣耀 (MagicOS)",
        keepAliveGuide = "1. 系统管家 → 应用启动管理 → 关闭薇薇签到的「自动管理」\n2. 手动开启自启动与后台活动权限",
    ),
    MEIZU(
        displayName = "魅族 (Flyme)",
        keepAliveGuide = "1. 手机管家 → 权限管理 → 后台管理 → 设为「允许后台运行」",
    ),
    SAMSUNG(
        displayName = "三星 (OneUI)",
        keepAliveGuide = "1. 电池 → 后台使用限制 → 将薇薇签到加入「永不休眠的应用」\n2. 应用信息 → 电池 → 选「不受限制」",
    ),
    GENERIC(
        displayName = "标准 Android / 其他品牌",
        keepAliveGuide = "1. 开启「忽略电池优化」与「精确闹钟」权限\n2. 若系统有应用自启动管理，请将薇薇签到加入白名单",
    ),
}

/**
 * 国产安卓全厂商兼容路由：识别 ROM 家族并提供一键跳转自启动 / 后台耗电白名单页，
 * 任何厂商私有组件名不可用时平滑降级到系统应用详情页，绝不崩溃。
 */
object RomCompatHelper {

    fun detectCurrentRom(): RomFamily =
        detectRomFamily(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty(), Build.DISPLAY.orEmpty())

    fun detectRomFamily(manufacturer: String, brand: String, display: String): RomFamily {
        val m = "$manufacturer $brand $display".lowercase()
        return when {
            "xiaomi" in m || "redmi" in m || "poco" in m || "miui" in m || "hyperos" in m -> RomFamily.XIAOMI
            "oneplus" in m || "oppo" in m || "realme" in m || "coloros" in m -> RomFamily.OPPO_ONEPLUS
            "vivo" in m || "iqoo" in m || "originos" in m -> RomFamily.VIVO
            "honor" in m || "magic" in m -> RomFamily.HONOR
            "huawei" in m || "harmony" in m || "emui" in m -> RomFamily.HUAWEI
            "meizu" in m || "flyme" in m -> RomFamily.MEIZU
            "samsung" in m -> RomFamily.SAMSUNG
            else -> RomFamily.GENERIC
        }
    }

    /** 一键跳转当前厂商的自启动 / 后台启动管理页，失败自动兜底应用详情页 */
    fun openAutoStartSettings(context: Context): Boolean {
        val candidates = when (detectCurrentRom()) {
            RomFamily.XIAOMI -> listOf(
                ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            )
            RomFamily.OPPO_ONEPLUS -> listOf(
                ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"),
                ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
                ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            )
            RomFamily.VIVO -> listOf(
                ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            )
            RomFamily.HUAWEI -> listOf(
                ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            )
            RomFamily.HONOR -> listOf(
                ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            )
            RomFamily.MEIZU -> listOf(
                ComponentName("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"),
            )
            RomFamily.SAMSUNG -> listOf(
                ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                ComponentName("com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            )
            RomFamily.GENERIC -> emptyList()
        }

        for (cn in candidates) {
            val intent = Intent().apply {
                component = cn
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val started = runCatching {
                if (context.packageManager.resolveActivity(intent, 0) != null) {
                    context.startActivity(intent)
                    true
                } else false
            }.getOrDefault(false)
            if (started) return true
        }

        return openAppDetails(context)
    }

    fun openAppDetails(context: Context): Boolean = runCatching {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
