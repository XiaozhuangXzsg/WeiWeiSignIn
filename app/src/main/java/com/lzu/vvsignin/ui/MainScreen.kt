package com.lzu.vvsignin.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.lzu.vvsignin.BuildConfig
import com.lzu.vvsignin.R
import com.lzu.vvsignin.compat.RomCompatHelper
import com.lzu.vvsignin.data.network.model.FdmCategory
import com.lzu.vvsignin.data.network.model.FdmTask
import com.lzu.vvsignin.data.storage.AppSettings
import com.lzu.vvsignin.data.storage.AuthMode
import com.lzu.vvsignin.data.storage.AuthSession
import com.lzu.vvsignin.data.storage.LocationMode
import com.lzu.vvsignin.data.storage.PhotoPickMode
import com.lzu.vvsignin.data.storage.SignHistoryEntry
import com.lzu.vvsignin.data.storage.SignLogStatus
import com.lzu.vvsignin.data.storage.ThemeMode
import com.lzu.vvsignin.data.storage.WebhookType
import com.lzu.vvsignin.ui.theme.SignErrorRed
import com.lzu.vvsignin.ui.theme.SignSuccessGreen
import com.lzu.vvsignin.ui.theme.SignWarnOrange
import com.lzu.vvsignin.ui.theme.VesnaGold
import com.lzu.vvsignin.scheduler.AlarmScheduler
import com.lzu.vvsignin.widget.SignInWidgetUpdater
import android.widget.Toast
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

data class PermissionHealth(
    val notifyGranted: Boolean,
    val exactAlarmGranted: Boolean,
    val batteryIgnored: Boolean,
    val locationGranted: Boolean,
)

fun inspectPermissions(context: Context): PermissionHealth {
    val notify = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    } else true

    val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()

    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    val battery = pm.isIgnoringBatteryOptimizations(context.packageName)

    val loc = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

    return PermissionHealth(notify, exact, battery, loc)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    accounts: List<AuthSession>,
    session: AuthSession,
    settings: AppSettings,
    history: List<SignHistoryEntry>,
    uiState: MainUiState,
    permissionHealth: PermissionHealth,
    nextTriggerLabel: String,
    onRefreshPermissions: () -> Unit,
    onRefreshTasks: () -> Unit,
    onCountdownZero: () -> Unit = {},
    onRunManualSignIn: () -> Unit,
    onRunManualSignInAll: () -> Unit,
    onCheckAccountHealth: () -> Unit,
    onOpenAccountManager: () -> Unit,
    onOpenCasReauth: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onAddPhotos: (List<Uri>) -> Unit,
    onRemovePhoto: (File) -> Unit,
    onTestWebhook: (WebhookType, String) -> Unit,
    onCheckUpdates: () -> Unit,
    onDismissBannerNotice: () -> Unit,
    onOpenDisclaimer: () -> Unit,
    onOpenTutorial: () -> Unit,
    onClearHistory: () -> Unit,
    onLogout: () -> Unit,
    onSnackbarShown: () -> Unit,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.snackbarMessage) {
        val msg = uiState.snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            onSnackbarShown()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenAccountManager)
                            .padding(end = 6.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Image(
                            painter = painterResource(R.drawable.vesna_avatar),
                            contentDescription = null,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .border(1.5.dp, VesnaGold, CircleShape),
                        )
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("薇薇签到", fontWeight = FontWeight.Bold)
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    Icons.Default.ExpandMore,
                                    contentDescription = "切换或管理多账号",
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            val userDesc = buildString {
                                append(session.displayName)
                                if (accounts.size > 1) append(" (共${accounts.size}号)")
                                append(" · ")
                                append(session.authMode.badge)
                            }
                            Text(
                                text = userDesc,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenAccountManager) {
                        Icon(Icons.Default.Group, contentDescription = "多账号管理")
                    }
                    IconButton(onClick = onOpenDisclaimer) {
                        Icon(Icons.Default.Info, contentDescription = "关于与声明")
                    }
                    IconButton(onClick = { showLogoutDialog = true }) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = "清空全部账号")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Home, contentDescription = null) },
                    label = { Text("首页") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("设置") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.History, contentDescription = null) },
                    label = { Text("日志") },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (selectedTab) {
                0 -> HomeTab(
                    accounts = accounts,
                    session = session,
                    settings = settings,
                    uiState = uiState,
                    permissionHealth = permissionHealth,
                    nextTriggerLabel = nextTriggerLabel,
                    onToggleAuto = { enabled -> onUpdateSettings { it.copy(autoEnabled = enabled) } },
                    onRefreshPermissions = onRefreshPermissions,
                    onRefreshTasks = onRefreshTasks,
                    onCountdownZero = onCountdownZero,
                    onRunManualSignIn = onRunManualSignIn,
                    onRunManualSignInAll = onRunManualSignInAll,
                    onCheckAccountHealth = onCheckAccountHealth,
                    onOpenAccountManager = onOpenAccountManager,
                    onOpenCasReauth = onOpenCasReauth,
                    onDismissBannerNotice = onDismissBannerNotice,
                )

                1 -> SettingsTab(
                    settings = settings,
                    photos = uiState.photos,
                    isTestingWebhook = uiState.isTestingWebhook,
                    isCheckingUpdate = uiState.isCheckingUpdate,
                    onUpdateSettings = onUpdateSettings,
                    onAddPhotos = onAddPhotos,
                    onRemovePhoto = onRemovePhoto,
                    onTestWebhook = onTestWebhook,
                    onCheckUpdates = onCheckUpdates,
                    onOpenDisclaimer = onOpenDisclaimer,
                    onOpenTutorial = onOpenTutorial,
                )

                else -> HistoryTab(
                    history = history,
                    onClearHistory = onClearHistory,
                )
            }
        }
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text("退出登录") },
            text = { Text("将清除本机加密保存的登录会话、兜底照片并取消所有定时任务，确定退出吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLogoutDialog = false
                        onLogout()
                    },
                ) { Text("确定退出", color = SignErrorRed) }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) { Text("取消") }
            },
        )
    }
}

@SuppressLint("BatteryLife")
@Composable
private fun HomeTab(
    accounts: List<AuthSession>,
    session: AuthSession,
    settings: AppSettings,
    uiState: MainUiState,
    permissionHealth: PermissionHealth,
    nextTriggerLabel: String,
    onToggleAuto: (Boolean) -> Unit,
    onRefreshPermissions: () -> Unit,
    onRefreshTasks: () -> Unit,
    onCountdownZero: () -> Unit,
    onRunManualSignIn: () -> Unit,
    onRunManualSignInAll: () -> Unit,
    onCheckAccountHealth: () -> Unit,
    onOpenAccountManager: () -> Unit,
    onOpenCasReauth: () -> Unit,
    onDismissBannerNotice: () -> Unit,
) {
    val context = LocalContext.current
    val romFamily = remember { RomCompatHelper.detectCurrentRom() }
    var showRomGuide by remember { mutableStateOf(false) }

    // 仅在前台展示时每秒刷新一次倒计时（退至后台自动取消协程，0 耗电）
    var remainingMs by remember(settings.autoEnabled, settings.scheduleHour, settings.scheduleMinute) {
        mutableLongStateOf(
            AlarmScheduler.computeCountdownMillis(settings.scheduleHour, settings.scheduleMinute, System.currentTimeMillis()),
        )
    }
    LaunchedEffect(settings.autoEnabled, settings.scheduleHour, settings.scheduleMinute) {
        var prevRem = remainingMs
        while (settings.autoEnabled) {
            val curRem = AlarmScheduler.computeCountdownMillis(
                settings.scheduleHour,
                settings.scheduleMinute,
                System.currentTimeMillis(),
            )
            remainingMs = curRem
            // 检测倒计时恰好跨越 00:00:00 进入次日，立即通知 ViewModel 兜底校验并准点补签
            if (prevRem in 1L..5_000L && curRem > 3_600_000L) {
                onCountdownZero()
            }
            prevRem = curRem
            delay(1_000L)
        }
    }

    val notifyPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onRefreshPermissions() }

    val locPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { onRefreshPermissions() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        uiState.activeBannerNotice?.let { (title, body) ->
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                    border = BorderStroke(1.dp, VesnaGold.copy(alpha = 0.6f)),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(Icons.Default.Campaign, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(2.dp))
                            Text(body, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = onDismissBannerNotice, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "关闭公告", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        // 薇斯纳渐变主状态卡片
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primaryContainer,
                                MaterialTheme.colorScheme.secondaryContainer,
                            ),
                        ),
                    )
                    .border(1.dp, VesnaGold.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
                    .padding(18.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (settings.autoEnabled) "后台零常驻自动打卡已开启" else "自动打卡已暂停",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = "下次执行：$nextTriggerLabel",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            if (settings.autoEnabled) {
                                Spacer(Modifier.height(6.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f))
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = "倒计时：${AlarmScheduler.formatCountdown(remainingMs)}",
                                        style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            val enabledCount = accounts.count { it.autoEnabled }
                            Text(
                                text = if (accounts.size > 1) {
                                    "多账号串行托管：$enabledCount/${accounts.size} 个账号已启用 · 平时 0 占用"
                                } else {
                                    "平时 0 内存常驻 · 兜底双保险（+15m 闹钟 & WorkManager）"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                            )
                        }
                        Switch(checked = settings.autoEnabled, onCheckedChange = onToggleAuto)
                    }

                    // 当前账号健康状态检测行（独立按账号记录）
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val healthTimeStr = remember(session.lastHealthCheckAt) {
                            if (session.lastHealthCheckAt > 0L) {
                                SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(session.lastHealthCheckAt))
                            } else "未检测"
                        }
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = if (session.lastHealthOk) Icons.Default.HealthAndSafety else Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = if (session.lastHealthOk) SignSuccessGreen else SignWarnOrange,
                                modifier = Modifier.size(18.dp),
                            )
                            Column {
                                Text(
                                    text = session.lastHealthSummary,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (session.lastHealthOk) MaterialTheme.colorScheme.onPrimaryContainer else SignWarnOrange,
                                )
                                Text(
                                    text = "55分钟精准双保活 + 每日体检 · 上次：$healthTimeStr",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
                                )
                                if (session.lastRefreshDiagnostic.isNotBlank()) {
                                    Text(
                                        text = session.lastRefreshDiagnostic,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.62f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        TextButton(
                            onClick = onCheckAccountHealth,
                            enabled = !uiState.isCheckingHealth,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) {
                            Text(
                                text = if (uiState.isCheckingHealth) "检测中..." else "立即检测",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onOpenAccountManager, contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Icon(Icons.Default.Group, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "多账号隔离管理 (${accounts.size}个)",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (session.authMode == AuthMode.CAS_WEB_ZERO_CONFLICT) {
                            TextButton(onClick = onOpenCasReauth, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text("刷新当前授权", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }

        // 全厂商防杀与权限自检卡片
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("息屏防杀与权限自检", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                text = "已识别机型：${romFamily.displayName}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        TextButton(onClick = { showRomGuide = !showRomGuide }) {
                            Text(if (showRomGuide) "收起指南" else "防杀指南")
                        }
                    }

                    if (showRomGuide) {
                        Text(
                            text = romFamily.keepAliveGuide,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                                .padding(10.dp),
                        )
                    }

                    PermissionRow(
                        title = "系统通知权限",
                        subtitle = "用于推送签到成功与异常强提醒",
                        granted = permissionHealth.notifyGranted,
                        onFix = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notifyPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                    )
                    PermissionRow(
                        title = "精确闹钟权限",
                        subtitle = "内核级 RTC 准点唤醒（划掉卡片依然触发）",
                        granted = permissionHealth.exactAlarmGranted,
                        onFix = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                            data = Uri.parse("package:${context.packageName}")
                                        },
                                    )
                                }
                            }
                        },
                    )
                    PermissionRow(
                        title = "忽略电池优化（省电白名单）",
                        subtitle = "防止息屏 Doze 冻结闹钟与网络请求",
                        granted = permissionHealth.batteryIgnored,
                        onFix = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                        data = Uri.parse("package:${context.packageName}")
                                    },
                                )
                            }
                        },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.BatterySaver,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text("厂商自启动与后台白名单", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text("防一键清理后台后失效（强烈推荐开启）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(
                            onClick = { RomCompatHelper.openAutoStartSettings(context) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Text("去配置", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    PermissionRow(
                        title = "定位权限（可选）",
                        subtitle = "优先真实定位；未授权或超时自动回退围栏随机点",
                        granted = permissionHealth.locationGranted,
                        onFix = {
                            locPermLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                ),
                            )
                        },
                    )
                }
            }
        }

        // 今日查寝任务看板
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("今日晚点名任务", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        TextButton(onClick = onRefreshTasks, enabled = !uiState.isRunningAction) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("刷新")
                        }
                    }

                    Text(
                        text = uiState.todayTasksHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    uiState.todayTasks.forEach { task -> TaskItemRow(task) }

                    Button(
                        onClick = onRunManualSignIn,
                        enabled = !uiState.isRunningAction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        if (uiState.isRunningAction) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("正在连通辅导猫...")
                        } else {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (accounts.size > 1) "立即签到（当前账号）" else "立即检测 / 手动签到")
                        }
                    }

                    if (accounts.size > 1) {
                        OutlinedButton(
                            onClick = onRunManualSignInAll,
                            enabled = !uiState.isRunningAction,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.Group, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("全部已启账号一键串行签到")
                        }
                    }
                }
            }
        }

        // 桌面小组件一键添加卡片（1×1 / 高1宽2）
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, VesnaGold.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.Widgets, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("桌面签到小组件（0 耗电）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = "实时显示今日签到状态，支持桌面直接一键手动签到（1×1 未签点整卡直签；高 1 宽 2 带独立按钮）。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                val ok = SignInWidgetUpdater.requestPinWidget(context, is2x1 = false)
                                if (!ok) {
                                    Toast.makeText(context, "请长按手机桌面空白处 → 添加插件 → 选择「薇薇签到 (1×1)」", Toast.LENGTH_LONG).show()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("添加 1×1 小组件") }
                        Button(
                            onClick = {
                                val ok = SignInWidgetUpdater.requestPinWidget(context, is2x1 = true)
                                if (!ok) {
                                    Toast.makeText(context, "请长按手机桌面空白处 → 添加插件 → 选择「薇薇签到 (高1宽2)」", Toast.LENGTH_LONG).show()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("添加高1宽2") }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    onFix: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.WarningAmber,
            contentDescription = null,
            tint = if (granted) SignSuccessGreen else SignWarnOrange,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!granted) {
            OutlinedButton(onClick = onFix, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                Text("去开启", style = MaterialTheme.typography.labelMedium)
            }
        } else {
            Text("正常", style = MaterialTheme.typography.labelMedium, color = SignSuccessGreen)
        }
    }
}

@Composable
private fun TaskItemRow(task: FdmTask) {
    val badgeColor = when (task.category) {
        FdmCategory.SIGNED -> SignSuccessGreen
        FdmCategory.UNSIGNED -> SignWarnOrange
        FdmCategory.LEAVE, FdmCategory.REGISTER_LEAVE -> MaterialTheme.colorScheme.primary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(task.taskName.ifBlank { "晚点名任务" }, fontWeight = FontWeight.SemiBold)
            Text(
                text = "时段：${task.timeRange}  创建人：${task.senderUserName}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = task.category.label,
            color = badgeColor,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun SettingsTab(
    settings: AppSettings,
    photos: List<File>,
    isTestingWebhook: Boolean,
    isCheckingUpdate: Boolean,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onAddPhotos: (List<Uri>) -> Unit,
    onRemovePhoto: (File) -> Unit,
    onTestWebhook: (WebhookType, String) -> Unit,
    onCheckUpdates: () -> Unit,
    onOpenDisclaimer: () -> Unit,
    onOpenTutorial: () -> Unit,
) {
    val context = LocalContext.current
    var showTimeDialog by remember { mutableStateOf(false) }
    var webhookTypeDraft by remember(settings.webhookType) { mutableStateOf(settings.webhookType) }
    var webhookTargetDraft by remember(settings.webhookTarget) { mutableStateOf(settings.webhookTarget) }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10),
    ) { uris ->
        if (uris.isNotEmpty()) onAddPhotos(uris)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 原神·薇斯纳主题外观切换
        item {
            Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("薇斯纳主题外观", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { onUpdateSettings { it.copy(themeMode = mode) } },
                                label = { Text(mode.label) },
                            )
                        }
                    }
                }
            }
        }

        // 定时调度与老机型可选常驻开关
        item {
            Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("定时调度与低功耗保活", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showTimeDialog = true }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("每日自动打卡时间", style = MaterialTheme.typography.bodyMedium)
                            Text("点击修改小时与分钟（默认 21:05）", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            text = settings.formattedScheduleTime,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    HorizontalDivider()
                    Text(
                        text = "随机延迟抖动：${settings.randomJitterSeconds} 秒（0 表示准点执行）",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Slider(
                        value = settings.randomJitterSeconds.toFloat(),
                        onValueChange = { v ->
                            val snapped = (v / 15f).roundToInt() * 15
                            onUpdateSettings { it.copy(randomJitterSeconds = snapped) }
                        },
                        valueRange = 0f..180f,
                        steps = 11,
                    )
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("老机型极端防杀常驻守护", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "默认关闭（0 内存、0 耗电）。仅在极端严苛老手机连精确闹钟都被拦截时开启",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.extremeKeepAlive,
                            onCheckedChange = { v -> onUpdateSettings { it.copy(extremeKeepAlive = v) } },
                        )
                    }
                }
            }
        }

        // 定位策略
        item {
            Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("定位坐标策略", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    LocationMode.entries.forEach { mode ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onUpdateSettings { it.copy(locationMode = mode) } }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            RadioButton(
                                selected = settings.locationMode == mode,
                                onClick = { onUpdateSettings { it.copy(locationMode = mode) } },
                            )
                            Column(modifier = Modifier.padding(top = 6.dp)) {
                                Text(mode.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(mode.description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }

        // 拍照兜底相册
        item {
            Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("拍照查寝兜底照片库（可选）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                text = "已预置 ${photos.size} 张；仅遇拍照任务时去 EXIF 微扰动上传",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                        ) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("添加")
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PhotoPickMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.photoPickMode == mode,
                                onClick = { onUpdateSettings { it.copy(photoPickMode = mode) } },
                                label = { Text(mode.label) },
                            )
                        }
                    }

                    if (photos.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(photos, key = { it.name }) { file ->
                                val bmp = remember(file.absolutePath) { BitmapFactory.decodeFile(file.absolutePath) }
                                Box(modifier = Modifier.size(84.dp)) {
                                    if (bmp != null) {
                                        Image(
                                            bitmap = bmp.asImageBitmap(),
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(10.dp)),
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(4.dp)
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .background(Color.Black.copy(alpha = 0.65f))
                                            .clickable { onRemovePhoto(file) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "删除照片", tint = Color.White, modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 通知与远程推送
        item {
            Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.NotificationsActive, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("通知与远程推送", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("签到成功时发通知", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = settings.notifyOnSuccess,
                            onCheckedChange = { v -> onUpdateSettings { it.copy(notifyOnSuccess = v) } },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("无任务/已签跳过时也发通知", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = settings.notifyOnSkip,
                            onCheckedChange = { v -> onUpdateSettings { it.copy(notifyOnSkip = v) } },
                        )
                    }
                    HorizontalDivider()
                    Text("远程推送渠道（可选，默认关闭）", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                    Column {
                        WebhookType.entries.forEach { type ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        webhookTypeDraft = type
                                        onUpdateSettings { it.copy(webhookType = type) }
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = webhookTypeDraft == type,
                                    onClick = {
                                        webhookTypeDraft = type
                                        onUpdateSettings { it.copy(webhookType = type) }
                                    },
                                )
                                Text(type.label, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    if (webhookTypeDraft != WebhookType.NONE) {
                        OutlinedTextField(
                            value = webhookTargetDraft,
                            onValueChange = { webhookTargetDraft = it },
                            label = { Text(webhookTypeDraft.hint) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(
                                onClick = {
                                    onUpdateSettings {
                                        it.copy(webhookType = webhookTypeDraft, webhookTarget = webhookTargetDraft.trim())
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text("保存配置") }
                            Button(
                                onClick = { onTestWebhook(webhookTypeDraft, webhookTargetDraft) },
                                enabled = !isTestingWebhook,
                                modifier = Modifier.weight(1f),
                            ) { Text(if (isTestingWebhook) "发送中..." else "保存并测试") }
                        }
                    }
                }
            }
        }

        // 更新检测、关于声明与同作者课表软件推广
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, VesnaGold.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("版本更新与关于 · 兰大数学院 zza", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = "当前版本：v${BuildConfig.VERSION_NAME}（每天静默扫描 GitHub 新版本与公告，有更新立即推送）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = onCheckUpdates,
                            enabled = !isCheckingUpdate,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (isCheckingUpdate) "检查中..." else "检查 GitHub 更新")
                        }
                        OutlinedButton(
                            onClick = onOpenDisclaimer,
                            modifier = Modifier.weight(1f),
                        ) { Text("查看软件声明") }
                    }
                    OutlinedButton(
                        onClick = onOpenTutorial,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("重新查看新手上手教程")
                    }
                    OutlinedButton(
                        onClick = { openExternalUrl(context, BuildConfig.GITHUB_REPO_URL) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("薇薇签到 GitHub 仓库")
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                    }
                    Button(
                        onClick = { openExternalUrl(context, BuildConfig.SCHEDULE_REPO_URL) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("推荐同作者课表软件：Schedule")
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }

    if (showTimeDialog) {
        var h by remember { mutableIntStateOf(settings.scheduleHour) }
        var m by remember { mutableIntStateOf(settings.scheduleMinute) }
        AlertDialog(
            onDismissRequest = { showTimeDialog = false },
            title = { Text("设置每日打卡时间") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("当前设定：%02d:%02d".format(h, m), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("小时：$h")
                    Slider(value = h.toFloat(), onValueChange = { h = it.roundToInt() }, valueRange = 0f..23f)
                    Text("分钟：$m")
                    Slider(value = m.toFloat(), onValueChange = { m = it.roundToInt() }, valueRange = 0f..59f)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUpdateSettings { it.copy(scheduleHour = h, scheduleMinute = m) }
                        showTimeDialog = false
                    },
                ) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showTimeDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun HistoryTab(
    history: List<SignHistoryEntry>,
    onClearHistory: () -> Unit,
) {
    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.US) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("最近 ${history.size} 条执行日志", style = MaterialTheme.typography.titleSmall)
            if (history.isNotEmpty()) {
                TextButton(onClick = onClearHistory) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("清空")
                }
            }
        }

        if (history.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无签到记录", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(history, key = { it.id }) { entry ->
                    val statusColor = when (entry.status) {
                        SignLogStatus.SUCCESS, SignLogStatus.ALREADY_SIGNED -> SignSuccessGreen
                        SignLogStatus.NO_ACTIVE_TASK -> MaterialTheme.colorScheme.primary
                        SignLogStatus.MANUAL_REQUIRED, SignLogStatus.NEED_SMS, SignLogStatus.NEED_CAS_RELOGIN -> SignWarnOrange
                        SignLogStatus.FAILED -> SignErrorRed
                    }
                    Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                val accTag = if (entry.accountName.isNotBlank()) "[${entry.accountName}] " else ""
                                Text(
                                    text = "$accTag${entry.triggerSource} · ${entry.status.name}",
                                    color = statusColor,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = timeFmt.format(Date(entry.timestampMillis)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(entry.summary, style = MaterialTheme.typography.bodyMedium)
                            val meta = buildList {
                                if (entry.locationSource.isNotBlank()) add("定位：${entry.locationSource}")
                                if (entry.durationMs > 0) add("耗时：${entry.durationMs}ms")
                            }.joinToString("  |  ")
                            if (meta.isNotBlank()) {
                                Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}
