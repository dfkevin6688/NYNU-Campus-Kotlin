package cn.nynu.campusdemo.feature.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/** P1.5 定位核心：坐标链、状态机、平滑/跳变/过期、校园边界、方向投影与按钮状态。 */
class CampusMapLocationTest {
    private val originLon = 112.48251
    private val originLat = 32.9751
    private val projector = CampusLocationProjector(originLon, originLat)
    private val cov = CampusCoverage(MapBounds(-400f, -400f, 400f, 400f))

    private fun testGeoref() = ObliqueGeoref(
        offsetLon = 112.480324517, offsetLat = 32.973144578,
        a = 7.4239892e-6, b = 8.5685302e-6, c = -3.952226e-6, d = 3.4845254e-6,
        rasterOriginX = 1.2521417e7, rasterOriginY = 3.8916838e6,
    )

    private fun fixAt(x: Float, y: Float, accuracy: Float, timestampMs: Long, source: String = "gps"): WgsFix {
        val wgs = projector.localToWgs(x, y)!!
        return WgsFix(wgs[0], wgs[1], accuracy, timestampMs, source)
    }

    private fun newTracker(): MapLocationTracker = MapLocationTracker().apply {
        setPermission(LocationPermissionLevel.FINE, true)
        setSystemEnabled(true)
        setSourceAvailable(true)
    }

    @Test fun wgs84ToCampusLocalMatchesBuildProjectorAndDisplayChainHasNoRoofLift() {
        // 与 build_map_data.py Projector 相同公式：kx = 111320*cos(lat0), ky = 110540
        val p = projector.wgsToLocal(originLon + 0.01, originLat + 0.01)!!
        assertEquals(111320.0 * Math.cos(Math.toRadians(originLat)) * 0.01, p[0], 0.05)
        assertEquals(1105.4, p[1], 0.05)
        val back = projector.localToWgs(p[0].toFloat(), p[1].toFloat())!!
        assertEquals(originLon + 0.01, back[0], 1e-7)
        assertEquals(originLat + 0.01, back[1], 1e-7)
        // 东区南门矢量 WGS84 坐标 → 校园米制 → 反算应回到原经纬度（矢量与定位同一基准）
        val gate = projector.wgsToLocal(112.48949470561429, 32.97624932854857)!!
        val gateBack = projector.localToWgs(gate[0].toFloat(), gate[1].toFloat())!!
        assertEquals(112.48949470561429, gateBack[0], 1e-7)
        assertEquals(32.97624932854857, gateBack[1], 1e-7)
        // 2.5D：显示坐标 = 地面局部米制；45°：显示坐标 = georef.toRasterMeters；不加入任何屋顶抬升/修正
        val georef = testGeoref()
        val vector = MapLocationGeometry.displayPoint(gate[0].toFloat(), gate[1].toFloat(), false, georef)
        assertTrue(gate[0].toFloat() == vector[0] && gate[1].toFloat() == vector[1])
        val raster = MapLocationGeometry.displayPoint(gate[0].toFloat(), gate[1].toFloat(), true, georef)
        val expected = georef.toRasterMeters(gate[0].toFloat(), gate[1].toFloat())
        assertEquals(expected[0], raster[0], 0.001f)
        assertEquals(expected[1], raster[1], 0.001f)
        // 不同高度不会改变定位点：本接口只接收地面局部坐标，没有 height/lift 参数
        assertFalse(projector.valid.not())
        assertFalse(CampusLocationProjector(0.0, 0.0).valid)
        assertNull(projector.wgsToLocal(Double.NaN, 32.9))
    }

    @Test fun accuracyRingFollowsRasterAffineAndHeadingVectorIsProjected() {
        val georef = testGeoref()
        val lx = 120f; val ly = -80f; val acc = 30f
        val vectorRing = MapLocationGeometry.accuracyRing(lx, ly, acc, false, georef)
        var vMinX = Float.MAX_VALUE; var vMaxX = -Float.MAX_VALUE; var vMinY = Float.MAX_VALUE; var vMaxY = -Float.MAX_VALUE
        var i = 0
        while (i < vectorRing.size) {
            vMinX = minOf(vMinX, vectorRing[i]); vMaxX = maxOf(vMaxX, vectorRing[i])
            vMinY = minOf(vMinY, vectorRing[i + 1]); vMaxY = maxOf(vMaxY, vectorRing[i + 1]); i += 2
        }
        assertEquals(2 * acc, vMaxX - vMinX, 1.5f)
        assertEquals(2 * acc, vMaxY - vMinY, 1.5f)

        val rasterRing = MapLocationGeometry.accuracyRing(lx, ly, acc, true, georef)
        var rMinX = Float.MAX_VALUE; var rMaxX = -Float.MAX_VALUE; var rMinY = Float.MAX_VALUE; var rMaxY = -Float.MAX_VALUE
        i = 0
        while (i < rasterRing.size) {
            rMinX = minOf(rMinX, rasterRing[i]); rMaxX = maxOf(rMaxX, rasterRing[i])
            rMinY = minOf(rMinY, rasterRing[i + 1]); rMaxY = maxOf(rMaxY, rasterRing[i + 1]); i += 2
        }
        // 期望范围：地面圆经仿射后的包围盒；行范数 = 两个基向量像的合成（剪切下极值不在正方向）
        val center = georef.toRasterMeters(lx, ly)
        val bx = georef.toRasterMeters(lx + 1f, ly); val by = georef.toRasterMeters(lx, ly + 1f)
        val jx = floatArrayOf(bx[0] - center[0], by[0] - center[0])
        val jy = floatArrayOf(bx[1] - center[1], by[1] - center[1])
        val exSpanX = 2f * acc * hypot(jx[0], jx[1])
        val exSpanY = 2f * acc * hypot(jy[0], jy[1])
        assertEquals(exSpanX, rMaxX - rMinX, 2.0f)
        assertEquals(exSpanY, rMaxY - rMinY, 2.0f)
        // 45° 仿射横向/纵向尺度不同 → 精度范围不是简单平面圆
        val aspectVector = (vMaxX - vMinX) / (vMaxY - vMinY)
        val aspectRaster = (rMaxX - rMinX) / (rMaxY - rMinY)
        assertTrue(abs(aspectVector - 1f) < 1e-3f)
        assertTrue(abs(aspectRaster - aspectVector) > 0.03f)

        // 朝向：矢量图正北=屏幕向上，正东=向右；45°图由 georef 对方向向量做局部仿射
        val northVec = MapLocationGeometry.headingScreenVector(0f, lx, ly, false, georef)
        assertEquals(0f, northVec[0], 1e-4f); assertEquals(-1f, northVec[1], 1e-4f)
        val eastVec = MapLocationGeometry.headingScreenVector(90f, lx, ly, false, georef)
        assertEquals(1f, eastVec[0], 1e-4f); assertEquals(0f, eastVec[1], 1e-4f)
        val rasterNorth = MapLocationGeometry.headingScreenVector(0f, lx, ly, true, georef)
        val rasterEast = MapLocationGeometry.headingScreenVector(90f, lx, ly, true, georef)
        assertEquals(1f, hypot(rasterNorth[0], rasterNorth[1]), 1e-4f)
        assertEquals(1f, hypot(rasterEast[0], rasterEast[1]), 1e-4f)
        // 仿射带旋转/错切：45°图上“正北”在屏幕上不再严格竖直
        assertTrue(abs(rasterNorth[0]) > 0.05f)
        val unit = MapLocationGeometry.headingScreenVector(45f, lx, ly, true, georef)
        assertEquals(1f, hypot(unit[0], unit[1]), 1e-4f)
        // 零精度/非法参数不生成环
        assertTrue(MapLocationGeometry.accuracyRing(lx, ly, 0f, true, georef).isEmpty())
    }

    @Test fun trackerCoversPermissionSystemSourceAndAccuracyStates() {
        val t = MapLocationTracker()
        assertEquals(MapLocationStatus.NOT_REQUESTED, t.snapshot(0L).status)
        assertFalse(t.snapshot(0L).markerVisible)

        t.setPermission(LocationPermissionLevel.NONE, true)
        assertEquals(MapLocationStatus.DENIED, t.snapshot(0L).status)

        t.setPermission(LocationPermissionLevel.COARSE, true)
        assertEquals(MapLocationStatus.COARSE_ONLY, t.snapshot(0L).status)
        assertFalse(t.snapshot(0L).markerVisible)

        t.setPermission(LocationPermissionLevel.FINE, true)
        t.setSystemEnabled(false)
        assertEquals(MapLocationStatus.SYSTEM_DISABLED, t.snapshot(0L).status)

        t.setSystemEnabled(true)
        t.setSourceAvailable(false)
        assertEquals(MapLocationStatus.UNAVAILABLE, t.snapshot(0L).status)
        t.setSourceAvailable(true)
        assertEquals(MapLocationStatus.LOCATING, t.snapshot(0L).status)

        val now = 1_000_000L
        val good = t.onFix(fixAt(10f, 20f, 8f, now), now, projector, cov)
        assertEquals(MapLocationStatus.ACTIVE, good.status)
        assertTrue(good.markerVisible)
        assertEquals(10f, good.localX!!, 0.01f)
        assertEquals(20f, good.localY!!, 0.01f)
        assertTrue(good.smoothed)

        // 精度 80m → 定位精度较低，但仍展示（大范围精度圈 + 虚线）；精度 >150m 的定位不采用
        val lowNow = now + 2000
        val low = t.onFix(fixAt(12f, 20f, 80f, lowNow), lowNow, projector, cov)
        assertEquals(MapLocationStatus.LOW_ACCURACY, low.status)
        assertTrue(low.markerVisible)
        assertTrue(low.accuracyM!! > 40f)
        val badNow = lowNow + 2000
        val ignored = t.onFix(fixAt(300f, 300f, 220f, badNow), badNow, projector, cov)
        assertEquals(MapLocationStatus.LOW_ACCURACY, ignored.status)
        assertTrue(hypot((ignored.localX ?: 0f) - 300f, (ignored.localY ?: 0f) - 300f) > 100f)

        // 权限运行中被撤销：清空位置并且不显示蓝点
        t.setPermission(LocationPermissionLevel.NONE, true)
        val denied = t.snapshot(badNow)
        assertEquals(MapLocationStatus.DENIED, denied.status)
        assertFalse(denied.markerVisible)
        assertNull(denied.localX)
    }

    @Test fun trackerRejectsOldCacheOutOfOrderAndHandlesStaleThenRecovery() {
        val t = newTracker()
        val now = 2_000_000L
        // 旧缓存：11s 前 > 10s 不接受
        assertEquals(MapLocationStatus.LOCATING, t.onFix(fixAt(0f, 0f, 10f, now - 11_000), now, projector, cov).status)
        // 正常点
        val a = t.onFix(fixAt(0f, 0f, 10f, now), now, projector, cov)
        assertEquals(MapLocationStatus.ACTIVE, a.status)
        // 乱序旧时间戳忽略
        val old = t.onFix(fixAt(80f, 80f, 10f, now - 2_000), now + 500, projector, cov)
        assertTrue(hypot(old.localX!! - 0f, old.localY!! - 0f) < 0.1f)
        // 12s 后无新定位 → 信号丢失，位置不再作为当前位置展示
        val stale = t.onTick(now + 12_500, cov)
        assertEquals(MapLocationStatus.SIGNAL_LOST, stale.status)
        assertFalse(stale.markerVisible)
        assertNull(stale.localX)
        assertNull(stale.fix)
        // 恢复：新点到达重新有效
        val rec = t.onFix(fixAt(5f, 2f, 9f, now + 13_000), now + 13_000, projector, cov)
        assertEquals(MapLocationStatus.ACTIVE, rec.status)
        assertTrue(rec.markerVisible)
    }

    @Test fun stationaryJitterIsReducedWalkingFollowsCloselyAndSingleJumpIsRejected() {
        val t = newTracker()
        var now = 3_000_000L
        t.onFix(fixAt(0f, 0f, 10f, now), now, projector, cov)
        // 静止抖动：原始点在 ±1.8m 来回，平滑后应明显小于原始幅度
        var maxSmoothed = 0f
        for (k in 0 until 10) {
            now += 1700
            val raw = if (k % 2 == 0) 1.8f else -1.8f
            val s = t.onFix(fixAt(raw, 0f, 10f, now), now, projector, cov)
            maxSmoothed = maxOf(maxSmoothed, abs(s.localX ?: 0f))
        }
        assertTrue("静止抖动应被抑制，maxSmoothed=$maxSmoothed", maxSmoothed < 1.2f)

        // 步行：每 1.7s 东移 5m；平滑位置应跟随（不过度滞后）
        t.onFix(fixAt(0f, 0f, 8f, now), now, projector, cov)
        var lastOut = 0f
        for (k in 1..8) {
            now += 1700
            val s = t.onFix(fixAt(5f * k, 0f, 8f, now), now, projector, cov)
            assertEquals(MapLocationStatus.ACTIVE, s.status)
            lastOut = s.localX!!
            assertTrue("k=$k out=$lastOut", lastOut > 5f * (k - 1) - 7f)
        }
        assertTrue("步行滞后不应过大 out=$lastOut", abs(40f - lastOut) < 8f)

        // 异常跳变：单次 600m 跳变被挂起拒绝；下一次回到原位照常接受
        val beforeJump = lastOut
        now += 1700
        val rejected = t.onFix(fixAt(640f, 0f, 10f, now), now, projector, cov)
        assertTrue("单次跳变应被拒绝", abs((rejected.localX ?: 0f) - beforeJump) < 20f)
        now += 1700
        val back = t.onFix(fixAt(40f, 0f, 8f, now), now, projector, cov)
        assertTrue(abs((back.localX ?: 0f) - 40f) < 8f)

        // 连续第二个一致远点才接受跳变（信号重新捕获/真实瞬移）；测试时放到校园外以验证不被吸附
        now += 1700
        val t2 = newTracker()
        t2.onFix(fixAt(0f, 0f, 10f, now), now, projector, cov)
        now += 1700
        val firstFar = t2.onFix(fixAt(5000f, 0f, 15f, now), now, projector, cov)
        assertTrue(abs(firstFar.localX ?: 0f) < 1f)
        now += 1700
        val secondFar = t2.onFix(fixAt(5003f, 1f, 15f, now), now, projector, cov)
        assertEquals(MapLocationStatus.OUT_OF_CAMPUS, secondFar.status)
        assertFalse(secondFar.markerVisible)
        assertTrue("不得吸附到最近楼栋/校门 x=${secondFar.localX}", (secondFar.localX ?: 0f) > 3000f)
    }

    @Test fun campusCoverageUsesAccuracyAwareHysteresisAndNeverSnapsOutsideFix() {
        val t = newTracker()
        var now = 4_000_000L
        // 校园边界内 400m 框；边缘内 5m、精度 20m → 仍在校园内
        var s = t.onFix(fixAt(395f, 0f, 20f, now), now, projector, cov)
        assertEquals(MapLocationStatus.ACTIVE, s.status)
        // 外部 45m（容差 20+回滞25=45）→ 刚好不超过，保持在内
        now += 1700
        s = t.onFix(fixAt(445f, 0f, 20f, now), now, projector, cov)
        assertEquals(MapLocationStatus.ACTIVE, s.status)
        // 再远一点 → 校外
        now += 1700
        s = t.onFix(fixAt(455f, 0f, 20f, now), now, projector, cov)
        assertEquals(MapLocationStatus.OUT_OF_CAMPUS, s.status)
        assertFalse(s.markerVisible)
        assertTrue("蓝点不吸附/不显示在校内 x=${s.localX}", (s.localX ?: 0f) > 430f)
        // 回到边界外 30m：从外侧进入只允许 20m 容差 → 仍校外（不来回抖动）
        now += 1700
        s = t.onFix(fixAt(430f, 0f, 20f, now), now, projector, cov)
        assertEquals(MapLocationStatus.OUT_OF_CAMPUS, s.status)
        // 回到边界外 10m 并稳定几个点（平滑收敛后）→ 重新进入校园
        var reenter = s
        for (i in 0 until 5) {
            now += 1700
            reenter = t.onFix(fixAt(410f, 0f, 20f, now), now, projector, cov)
        }
        assertEquals(MapLocationStatus.ACTIVE, reenter.status)
        assertTrue(reenter.markerVisible)
    }

    @Test fun headingFilterWrapsSmoothlyAndButtonDescriptionsReflectStates() {
        val f = MapHeadingFilter()
        assertNull(f.update(null))
        assertNull(f.update(Float.NaN))
        assertEquals(350f, f.update(350f)!!, 0.01f)
        val wrapped = f.update(10f)!!
        // 350 → 10 走最短 20° 弧，不应绕 340°；首次平滑后应更接近 350
        assertTrue(wrapped > 350f || wrapped < 10f)
        val diff = minOf(abs(wrapped - 350f), 360f - abs(wrapped - 350f))
        assertTrue(diff < 15f)
        assertEquals(355f, headingToTrueNorth(0f, -5f), 0.01f)
        assertEquals(180f, headingToTrueNorth(185f, -5f), 0.01f)
        assertEquals(24f, headingToTrueNorth(-350f, 14f), 0.01f)
        // 磁偏角函数在无原点时不伪造
        assertEquals(0f, MapHeadingSensor.campusDeclination(0.0, 0.0), 0.001f)

        assertTrue(locationButtonDescription(MapLocationStatus.NOT_REQUESTED, false, null).contains("请求位置权限"))
        assertTrue(locationButtonDescription(MapLocationStatus.DENIED, false, null).contains("被拒绝"))
        assertTrue(locationButtonDescription(MapLocationStatus.COARSE_ONLY, false, null).contains("大致位置"))
        assertTrue(locationButtonDescription(MapLocationStatus.LOCATING, false, null) == "正在定位")
        assertTrue(locationButtonDescription(MapLocationStatus.ACTIVE, false, 12f).contains("已定位"))
        assertTrue(locationButtonDescription(MapLocationStatus.LOW_ACCURACY, false, 80f).contains("80"))
        assertTrue(locationButtonDescription(MapLocationStatus.LOW_ACCURACY, true, 80f).contains("跟随") && locationButtonDescription(MapLocationStatus.LOW_ACCURACY, true, 80f).contains("较低"))
        assertTrue(locationButtonDescription(MapLocationStatus.ACTIVE, true, 12f) == "正在跟随当前位置")
        assertTrue(locationButtonDescription(MapLocationStatus.OUT_OF_CAMPUS, false, null).contains("不在校园地图范围内"))
        assertTrue(locationButtonDescription(MapLocationStatus.SIGNAL_LOST, false, null).contains("暂时丢失"))
        assertNotNull(locationButtonDescription(MapLocationStatus.UNAVAILABLE, false, null))
    }
}
