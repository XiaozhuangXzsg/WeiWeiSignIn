package com.lzu.vvsignin.domain

import com.lzu.vvsignin.data.network.model.FdmFence
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 坐标系转换与地理围栏几何运算：
 * Android LocationManager 返回 WGS-84，辅导猫围栏与签到接口使用 BD-09（百度坐标系）。
 */
object CoordTransform {

    private const val EARTH_RADIUS_METERS = 6371004.0
    private const val SEMI_MAJOR_AXIS = 6378245.0
    private const val EE = 0.00669342162296594323
    private const val X_PI = PI * 3000.0 / 180.0

    fun wgs84ToGcj02(lng: Double, lat: Double): Pair<Double, Double> {
        if (outOfChina(lng, lat)) return lng to lat
        var dLat = transformLat(lng - 105.0, lat - 35.0)
        var dLng = transformLng(lng - 105.0, lat - 35.0)
        val radLat = lat / 180.0 * PI
        var magic = sin(radLat)
        magic = 1 - EE * magic * magic
        val sqrtMagic = sqrt(magic)
        dLat = (dLat * 180.0) / ((SEMI_MAJOR_AXIS * (1 - EE)) / (magic * sqrtMagic) * PI)
        dLng = (dLng * 180.0) / (SEMI_MAJOR_AXIS / sqrtMagic * cos(radLat) * PI)
        return (lng + dLng) to (lat + dLat)
    }

    fun gcj02ToBd09(lng: Double, lat: Double): Pair<Double, Double> {
        val z = sqrt(lng * lng + lat * lat) + 0.00002 * sin(lat * X_PI)
        val theta = atan2(lat, lng) + 0.000003 * cos(lng * X_PI)
        val bdLng = z * cos(theta) + 0.0065
        val bdLat = z * sin(theta) + 0.006
        return round6(bdLng) to round6(bdLat)
    }

    fun wgs84ToBd09(lng: Double, lat: Double): Pair<Double, Double> {
        val (gLng, gLat) = wgs84ToGcj02(lng, lat)
        return gcj02ToBd09(gLng, gLat)
    }

    /** Haversine 球面距离（米），与辅导猫围栏距离口径一致 */
    fun haversineMeters(lng1: Double, lat1: Double, lng2: Double, lat2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** 检查 BD-09 坐标是否命中任一地理围栏（返回命中的围栏） */
    fun findContainingFence(fences: List<FdmFence>, bdLng: Double, bdLat: Double): FdmFence? =
        fences.firstOrNull { fence ->
            fence.radius > 0 && haversineMeters(bdLng, bdLat, fence.longitude, fence.latitude) <= fence.radius
        }

    /** 寻找距离指定坐标最近的地理围栏 */
    fun nearestFence(fences: List<FdmFence>, bdLng: Double, bdLat: Double): FdmFence? =
        fences.minByOrNull { haversineMeters(bdLng, bdLat, it.longitude, it.latitude) }

    /**
     * 在地理围栏内均匀面积随机采样（收缩至 80% 半径避免边界抖动）。
     */
    fun randomPointInFence(fence: FdmFence, random: Random = Random.Default): Pair<Double, Double> {
        val effectiveRadius = (fence.radius * 0.8).coerceAtLeast(0.0)
        if (effectiveRadius <= 0.0) return round6(fence.longitude) to round6(fence.latitude)
        val r = effectiveRadius * sqrt(random.nextDouble())
        val theta = random.nextDouble() * 2.0 * PI
        val dLat = r * cos(theta) / 111320.0
        val latCos = cos(Math.toRadians(fence.latitude)).let { if (abs(it) < 1e-9) 1e-9 else it }
        val dLng = r * sin(theta) / (111320.0 * latCos)
        return round6(fence.longitude + dLng) to round6(fence.latitude + dLat)
    }

    private fun round6(v: Double): Double = round(v * 1_000_000.0) / 1_000_000.0

    private fun outOfChina(lng: Double, lat: Double): Boolean =
        lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271

    private fun transformLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
        ret += (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun transformLng(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
        ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        return ret
    }
}
