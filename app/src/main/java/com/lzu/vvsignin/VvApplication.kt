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

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.localNotifier.ensureChannels()
        container.scheduler.ensureDailyMaintenanceScheduled()
    }
}
