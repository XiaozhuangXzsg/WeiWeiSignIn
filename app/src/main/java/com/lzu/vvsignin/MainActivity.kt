package com.lzu.vvsignin

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lzu.vvsignin.ui.AccountManagerDialog
import com.lzu.vvsignin.ui.CasWebLoginDialog
import com.lzu.vvsignin.ui.DisclaimerDialog
import com.lzu.vvsignin.ui.LoginScreen
import com.lzu.vvsignin.ui.MainScreen
import com.lzu.vvsignin.ui.MainViewModel
import com.lzu.vvsignin.ui.OnboardingTutorialDialog
import com.lzu.vvsignin.ui.PermissionHealth
import com.lzu.vvsignin.ui.UpdateDialog
import com.lzu.vvsignin.ui.inspectPermissions
import com.lzu.vvsignin.ui.theme.VvSignInTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var permissionHealth by mutableStateOf(
        PermissionHealth(notifyGranted = false, exactAlarmGranted = false, batteryIgnored = false, locationGranted = false),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        permissionHealth = inspectPermissions(this)

        setContent {
            val isStoreLoaded by viewModel.isStoreLoaded.collectAsStateWithLifecycle()
            val accounts by viewModel.accounts.collectAsStateWithLifecycle()
            val session by viewModel.session.collectAsStateWithLifecycle()
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val history by viewModel.history.collectAsStateWithLifecycle()
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            var showCasWebDialog by remember { mutableStateOf(false) }
            var casAddingNewAccount by remember { mutableStateOf(false) }
            var showAddGatewayDialog by remember { mutableStateOf(false) }
            var showAccountManager by remember { mutableStateOf(false) }
            var showManualDisclaimer by remember { mutableStateOf(false) }
            var showManualTutorial by remember { mutableStateOf(false) }

            VvSignInTheme(themeMode = settings.themeMode) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize()) {
                    if (!isStoreLoaded) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else if (accounts.isEmpty() || !session.isLoggedIn) {
                        LoginScreen(
                            uiState = uiState,
                            onOpenCasWebLogin = {
                                casAddingNewAccount = true
                                showCasWebDialog = true
                            },
                            onLoginGateway = { u, p, os -> viewModel.loginGateway(u, p, os, addAsNewAccount = true) },
                            onVerifySms = viewModel::verifySmsCode,
                            onResendSms = viewModel::resendSmsCode,
                            onCancelSms = viewModel::cancelSmsStep,
                            onOpenDisclaimer = { showManualDisclaimer = true },
                        )
                    } else {
                        MainScreen(
                            accounts = accounts,
                            session = session,
                            settings = settings,
                            history = history,
                            uiState = uiState,
                            permissionHealth = permissionHealth,
                            nextTriggerLabel = viewModel.nextTriggerLabel(settings),
                            onRefreshPermissions = { permissionHealth = inspectPermissions(this@MainActivity) },
                            onRefreshTasks = { viewModel.refreshTodayTasks() },
                            onCountdownZero = viewModel::onCountdownReachedZero,
                            onRunManualSignIn = viewModel::runManualSignIn,
                            onRunManualSignInAll = viewModel::runManualSignInAllAccounts,
                            onCheckAccountHealth = { viewModel.checkAccountHealthNow(silent = false) },
                            onOpenAccountManager = { showAccountManager = true },
                            onOpenCasReauth = {
                                casAddingNewAccount = false
                                showCasWebDialog = true
                            },
                            onUpdateSettings = viewModel::updateSettings,
                            onAddPhotos = { uris -> viewModel.addPhotos(contentResolver, uris) },
                            onRemovePhoto = viewModel::removePhoto,
                            onTestWebhook = viewModel::testWebhook,
                            onCheckUpdates = { viewModel.checkForUpdates(silent = false) },
                            onDismissBannerNotice = viewModel::dismissBannerNotice,
                            onOpenDisclaimer = { showManualDisclaimer = true },
                            onOpenTutorial = { showManualTutorial = true },
                            onClearHistory = viewModel::clearHistory,
                            onLogout = viewModel::logoutAll,
                            onSnackbarShown = viewModel::clearSnackbar,
                        )
                    }

                    // 首次打开先展示声明弹窗，确认后无缝进入 4 步新手教程指引
                    if (!settings.disclaimerAccepted || showManualDisclaimer) {
                        DisclaimerDialog(
                            isFirstLaunch = !settings.disclaimerAccepted,
                            onAccept = {
                                if (!settings.disclaimerAccepted) viewModel.acceptDisclaimer()
                                showManualDisclaimer = false
                            },
                        )
                    } else if (!settings.tutorialCompleted || showManualTutorial) {
                        OnboardingTutorialDialog(
                            isFirstLaunch = !settings.tutorialCompleted,
                            onFinish = {
                                if (!settings.tutorialCompleted) viewModel.completeTutorial()
                                showManualTutorial = false
                            },
                        )
                    }

                    // 多账号隔离管理面板
                    if (showAccountManager && accounts.isNotEmpty()) {
                        AccountManagerDialog(
                            accounts = accounts,
                            activeAccountId = session.id,
                            onSelectAccount = { id ->
                                viewModel.switchAccount(id)
                                showAccountManager = false
                            },
                            onToggleAuto = viewModel::setAccountAutoEnabled,
                            onRemoveAccount = viewModel::removeAccount,
                            onAddCasAccount = {
                                showAccountManager = false
                                casAddingNewAccount = true
                                showCasWebDialog = true
                            },
                            onAddGatewayAccount = {
                                showAccountManager = false
                                showAddGatewayDialog = true
                            },
                            onDismiss = { showAccountManager = false },
                        )
                    }

                    // 添加新网关隔离账号全屏弹窗（等待登录真正成功后自动关闭，避免吞掉短信验证步骤）
                    if (showAddGatewayDialog) {
                        val initialTick = remember { uiState.gatewayLoginSuccessTick }
                        LaunchedEffect(uiState.gatewayLoginSuccessTick) {
                            if (uiState.gatewayLoginSuccessTick > initialTick) {
                                showAddGatewayDialog = false
                            }
                        }
                        Dialog(
                            onDismissRequest = {
                                viewModel.cancelSmsStep()
                                showAddGatewayDialog = false
                            },
                            properties = DialogProperties(usePlatformDefaultWidth = false),
                        ) {
                            Surface(modifier = Modifier.fillMaxSize()) {
                                LoginScreen(
                                    uiState = uiState,
                                    onOpenCasWebLogin = {
                                        showAddGatewayDialog = false
                                        casAddingNewAccount = true
                                        showCasWebDialog = true
                                    },
                                    onLoginGateway = { u, p, os ->
                                        viewModel.loginGateway(u, p, os, addAsNewAccount = true)
                                    },
                                    onVerifySms = viewModel::verifySmsCode,
                                    onResendSms = viewModel::resendSmsCode,
                                    onCancelSms = {
                                        viewModel.cancelSmsStep()
                                    },
                                    onOpenDisclaimer = { showManualDisclaimer = true },
                                )
                            }
                        }
                    }

                    // 零冲突 CAS 内置微信 UA 官方认证页（添加新号时强制清空旧 Cookie 防串号）
                    if (showCasWebDialog) {
                        CasWebLoginDialog(
                            title = if (casAddingNewAccount) "添加隔离账号" else "刷新当前账号授权",
                            clearCookiesFirst = true,
                            onDismiss = { showCasWebDialog = false },
                            onAuthenticated = { modAuthCas, casTgc ->
                                showCasWebDialog = false
                                viewModel.completeCasWebLogin(modAuthCas, casTgc, addAsNewAccount = casAddingNewAccount)
                            },
                        )
                    }

                    // GitHub 新版本更新弹窗
                    uiState.availableUpdate?.let { update ->
                        UpdateDialog(
                            update = update,
                            downloadProgress = uiState.downloadProgress,
                            onDownloadAndInstall = { viewModel.downloadAndInstallUpdate(this@MainActivity) },
                            onDismiss = viewModel::dismissUpdateDialog,
                        )
                    }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        permissionHealth = inspectPermissions(this)
        viewModel.ensureScheduleSynced()
    }
}
