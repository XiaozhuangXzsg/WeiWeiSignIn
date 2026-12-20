package com.lzu.vvsignin.domain

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat
import com.lzu.vvsignin.data.network.model.FdmFence
import com.lzu.vvsignin.data.storage.LocationMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

data class ResolvedLocation(
    val longitude: Double,
    val latitude: Double,
    val address: String,
    val sourceLabel: String,
    val usedRealGps: Boolean,
)

interface SignLocationResolver {
    suspend fun resolve(fences: List<FdmFence>, mode: LocationMode): ResolvedLocation
}

/**
 * 定位解析器：优先调用系统原生 LocationManager 获取实时位置并转为 BD-09；
 * 若未授权、息屏超时或定位漂移至围栏外，则自动回退到地理围栏 80% 半径内随机点。
 */
class AndroidLocationResolver(
    private val context: Context,
) : SignLocationResolver {

    companion object {
        private const val LOCATION_TIMEOUT_MS = 8_000L
        private const val FRESH_CACHE_MAX_AGE_MS = 120_000L
        // 兰州大学榆中校区兜底参考坐标（仅在服务端未下发任何围栏且无 GPS 时兜底）
        private const val FALLBACK_LNG = 104.156300
        private const val FALLBACK_LAT = 35.943200
        private const val FALLBACK_ADDR = "甘肃省兰州市榆中县夏官营镇"
    }

    override suspend fun resolve(fences: List<FdmFence>, mode: LocationMode): ResolvedLocation {
        if (mode == LocationMode.FENCE_ONLY) {
            return fallbackToFence(fences, reason = "围栏随机")
        }

        if (!hasLocationPermission()) {
            return fallbackToFence(fences, reason = "围栏回退(未授定位权限)")
        }

        val realWgs = fetchRealLocationWgs84()
        if (realWgs == null) {
            return fallbackToFence(fences, reason = "围栏回退(息屏/室内定位超时)")
        }

        val (bdLng, bdLat) = CoordTransform.wgs84ToBd09(realWgs.longitude, realWgs.latitude)
        if (fences.isEmpty()) {
            return ResolvedLocation(
                longitude = bdLng,
                latitude = bdLat,
                address = FALLBACK_ADDR,
                sourceLabel = "真实定位",
                usedRealGps = true,
            )
        }

        val matched = CoordTransform.findContainingFence(fences, bdLng, bdLat)
        if (matched != null) {
            return ResolvedLocation(
                longitude = bdLng,
                latitude = bdLat,
                address = matched.address,
                sourceLabel = "真实定位",
                usedRealGps = true,
            )
        }

        val nearest = CoordTransform.nearestFence(fences, bdLng, bdLat) ?: fences.first()
        val (fLng, fLat) = CoordTransform.randomPointInFence(nearest)
        return ResolvedLocation(
            longitude = fLng,
            latitude = fLat,
            address = nearest.address,
            sourceLabel = "围栏回退(真实定位偏离围栏)",
            usedRealGps = false,
        )
    }

    private fun fallbackToFence(fences: List<FdmFence>, reason: String): ResolvedLocation {
        val targetFence = fences.firstOrNull()
        return if (targetFence != null) {
            val (lng, lat) = CoordTransform.randomPointInFence(targetFence)
            ResolvedLocation(
                longitude = lng,
                latitude = lat,
                address = targetFence.address,
                sourceLabel = reason,
                usedRealGps = false,
            )
        } else {
            ResolvedLocation(
                longitude = FALLBACK_LNG,
                latitude = FALLBACK_LAT,
                address = FALLBACK_ADDR,
                sourceLabel = "$reason(默认坐标)",
                usedRealGps = false,
            )
        }
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchRealLocationWgs84(): Location? {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null

        // 1. 优先复用 2 分钟内足够新鲜的缓存定位
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) {
                add(LocationManager.FUSED_PROVIDER)
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
        }
        if (providers.isEmpty()) return null

        val now = System.currentTimeMillis()
        val freshCached = providers.mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .filter { loc -> (now - loc.time) in 0..FRESH_CACHE_MAX_AGE_MS && loc.accuracy <= 150f }
            .minByOrNull { it.accuracy }
        if (freshCached != null) return freshCached

        // 2. 主动请求单次实时定位（8 秒硬超时，避免阻塞后台签到）
        val primaryProvider = providers.first()
        return withTimeoutOrNull(LOCATION_TIMEOUT_MS) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                requestCurrentLocationApi30(lm, primaryProvider)
            } else {
                requestSingleUpdateLegacy(lm, primaryProvider)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestCurrentLocationApi30(lm: LocationManager, provider: String): Location? =
        suspendCancellableCoroutine { cont ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                cont.resume(null)
                return@suspendCancellableCoroutine
            }
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            runCatching {
                lm.getCurrentLocation(provider, signal, context.mainExecutor) { loc ->
                    if (cont.isActive) cont.resume(loc)
                }
            }.onFailure {
                if (cont.isActive) cont.resume(null)
            }
        }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun requestSingleUpdateLegacy(lm: LocationManager, provider: String): Location? =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        runCatching { lm.removeUpdates(this) }
                        if (cont.isActive) cont.resume(location)
                    }

                    override fun onProviderDisabled(provider: String) {
                        runCatching { lm.removeUpdates(this) }
                        if (cont.isActive) cont.resume(null)
                    }
                }
                cont.invokeOnCancellation { runCatching { lm.removeUpdates(listener) } }
                runCatching {
                    lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
}
