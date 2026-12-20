package com.lzu.vvsignin.domain

import com.lzu.vvsignin.data.network.model.FdmFence
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class CoordTransformTest {

    @Test
    fun wgs84ToBd09ForLzuYuzhongCampusHasExpectedOffset() {
        val wgsLng = 104.149200
        val wgsLat = 35.940100
        val (bdLng, bdLat) = CoordTransform.wgs84ToBd09(wgsLng, wgsLat)

        // 中国境内 WGS-84 转 BD-09 通常向东北方向偏移几百米（~400m - 1200m）
        val shiftMeters = CoordTransform.haversineMeters(wgsLng, wgsLat, bdLng, bdLat)
        assertTrue("Expected BD-09 shift in 150..1500m, got $shiftMeters", shiftMeters in 150.0..1500.0)
        assertTrue(bdLng > wgsLng)
        assertTrue(bdLat > wgsLat)
    }

    @Test
    fun randomPointInFenceAlwaysWithin80PercentRadius() {
        val fence = FdmFence(
            address = "甘肃省兰州市榆中县夏官营镇",
            longitude = 104.156300,
            latitude = 35.943200,
            radius = 300.0,
        )
        val rng = Random(42)
        repeat(1000) {
            val (lng, lat) = CoordTransform.randomPointInFence(fence, rng)
            val dist = CoordTransform.haversineMeters(fence.longitude, fence.latitude, lng, lat)
            assertTrue("Sampled point distance $dist exceeds 80% radius (245m tolerance)", dist <= 245.0)
        }
    }

    @Test
    fun fenceContainmentChecksAccurately() {
        val fence = FdmFence("榆中宿舍", 104.1563, 35.9432, 200.0)
        assertNotNull(CoordTransform.findContainingFence(listOf(fence), 104.1564, 35.9433))
        assertNull(CoordTransform.findContainingFence(listOf(fence), 104.2000, 35.9900))
    }
}
