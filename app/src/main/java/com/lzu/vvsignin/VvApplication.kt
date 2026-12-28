package com.lzu.vvsignin

import android.app.Application
import com.lzu.vvsignin.data.network.FdmApi
import com.lzu.vvsignin.data.network.HeadlessCasRefresher
import com.lzu.vvsignin.data.network.LzuGatewayApi
import com.lzu.vvsignin.data.storage.AppStore
import com.lzu.vvsignin.data.storage.PhotoLibrary
import com.lzu.vvsignin.data.storage.SignHistoryStore
import com.lzu.vvsignin.domain.AndroidLocationResolver
import com.lzu.vvsignin.domain.SignInEngine
import com.lzu.vvsignin.notify.LocalNotifier
import com.lzu.vvsignin.notify.RemoteNotifier
import com.lzu.vvsignin.scheduler.AlarmScheduler
import com.lzu.vvsignin.update.UpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(application: Application) {
    val store = AppStore(application)
    val historyStore = SignHistoryStore(application)
    val photoLibrary = PhotoLibrary(application)
    val gatewayApi = LzuGatewayApi()
    val fdmApi = FdmApi()
    val locationResolver = AndroidLocationResolver(application)
    val localNotifier = LocalNotifier(application)
    val remoteNotifier = RemoteNotifier()
    val scheduler = AlarmScheduler(application)
    val updateManager = UpdateManager()

    val casRefresher = HeadlessCasRefresher(application)

    val engine = SignInEngine(
        store = store,
        gatewayApi = gatewayApi,
        fdmApi = fdmApi,
        locationResolver = locationResolver,
        photoProvider = photoLibrary,
        historySink = historyStore,
        fdmApiFactory = { FdmApi() },
        casRefresher = casRefresher,
    )
}

class VvApplication : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.localNotifier.ensureChannels()
        container.scheduler.ensureDailyMaintenanceScheduled()
        // 每次冷启动自动自愈校验每日闹钟，彻底杜绝覆盖安装/系统清理后底层闹钟丢失但前端倒计时仍在跑的假象
        appScope.launch {
            runCatching {
                val accounts = container.store.listAccounts()
                val settings = container.store.getSettings()
                if (accounts.isNotEmpty() && settings.autoEnabled) {
                    container.scheduler.scheduleDaily(settings)
                }
            }
        }
    }
}
