package com.lzu.vvsignin

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lzu.vvsignin.ui.CasWebLoginDialog
import com.lzu.vvsignin.ui.DisclaimerDialog
import com.lzu.vvsignin.ui.LoginScreen
import com.lzu.vvsignin.ui.MainScreen
import com.lzu.vvsignin.ui.MainViewModel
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
            val session by viewModel.session.collectAsStateWithLifecycle()
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val history by viewModel.history.collectAsStateWithLifecycle()
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            var showCasWebDialog by remember { mutableStateOf(false) }
            var showManualDisclaimer by remember { mutableStateOf(false) }

            VvSignInTheme(themeMode = settings.themeMode) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (!session.isLoggedIn) {
                        LoginScreen(
                            uiState = uiState,
                            onOpenCasWebLogin = { showCasWebDialog = true },
                            onLoginGateway = viewModel::loginGateway,
                            onVerifySms = viewModel::verifySmsCode,
                            onResendSms = viewModel::resendSmsCode,
                            onCancelSms = viewModel::cancelSmsStep,
                            onOpenDisclaimer = { showManualDisclaimer = true },
                        )
                    } else {
                        MainScreen(
                            session = session,
                            settings = settings,
                            history = history,
                            uiState = uiState,
                            permissionHealth = permissionHealth,
                            nextTriggerLabel = viewModel.nextTriggerLabel(settings),
                            onRefreshPermissions = { permissionHealth = inspectPermissions(this) },
                            onRefreshTasks = viewModel::refreshTodayTasks,
                            onRunManualSignIn = viewModel::runManualSignIn,
                            onOpenCasReauth = { showCasWebDialog = true },
                            onUpdateSettings = viewModel::updateSettings,
                            onAddPhotos = { uris -> viewModel.addPhotos(contentResolver, uris) },
                            onRemovePhoto = viewModel::removePhoto,
                            onTestWebhook = viewModel::testWebhook,
                            onCheckUpdates = { viewModel.checkForUpdates(silent = false) },
                            onDismissBannerNotice = viewModel::dismissBannerNotice,
                            onOpenDisclaimer = { showManualDisclaimer = true },
                            onClearHistory = viewModel::clearHistory,
                            onLogout = viewModel::logout,
                            onSnackbarShown = viewModel::clearSnackbar,
                        )
                    }

                    // 首次打开自动展示声明弹窗（或手动点击「查看软件声明」）
                    if (!settings.disclaimerAccepted || showManualDisclaimer) {
                        DisclaimerDialog(
                            isFirstLaunch = !settings.disclaimerAccepted,
                            onAccept = {
                                if (!settings.disclaimerAccepted) viewModel.acceptDisclaimer()
                                showManualDisclaimer = false
                            },
                        )
                    }

                    // 零冲突 CAS 内置微信 UA 官方认证页
                    if (showCasWebDialog) {
                        CasWebLoginDialog(
                            clearCookiesFirst = !session.isLoggedIn,
                            onDismiss = { showCasWebDialog = false },
                            onAuthenticated = { modAuthCas, casTgc ->
                                showCasWebDialog = false
                                viewModel.completeCasWebLogin(modAuthCas, casTgc)
                            },
                        )
                    }

                    // GitHub 新版本更新弹窗
                    uiState.availableUpdate?.let { update ->
                        UpdateDialog(
                            update = update,
                            downloadProgress = uiState.downloadProgress,
                            onDownloadAndInstall = { viewModel.downloadAndInstallUpdate(this) },
                            onDismiss = viewModel::dismissUpdateDialog,
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        permissionHealth = inspectPermissions(this)
    }
}
