package cn.nynu.campusdemo.feature.map

import cn.nynu.campusdemo.feature.map.MapCameraMath.screenX
import cn.nynu.campusdemo.feature.map.MapCameraMath.screenY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StaticBasePolicyTest {
    private val policy = StaticBasePolicy()

    @Test fun defaultPolicyReservesFifteenPercentMarginWithinBudget() {
        val size = staticBaseSize(1080, 2400, policy, coarseBytes = 640L * 360 * 4)
        assertNotNull(size)
        size!!
        assertEquals(162, size.marginX)
        assertEquals(360, size.marginY)
        assertEquals(1404, size.bitmapW)
        assertEquals(3120, size.bitmapH)
        assertEquals(size.bitmapW.toLong() * size.bitmapH * 4L, size.bytes)
        assertTrue(size.bytes <= policy.maxBaseBytes)
        // 旧图 + 构建中新图 + 简化底图都在总预算内。
        assertTrue(size.bytes * 2 + 640L * 360 * 4 <= policy.maxTotalBytes)
    }

    @Test fun budgetShrinksMarginInsteadOfExceedingHardLimit() {
        val tight = policy.copy(maxBaseBytes = 12L * 1024 * 1024, maxTotalBytes = 30L * 1024 * 1024)
        val size = staticBaseSize(1080, 2400, tight)
        assertNotNull(size)
        size!!
        assertTrue(size.bytes <= tight.maxBaseBytes)
        assertTrue(size.bitmapW < 1404)
        assertTrue(size.marginX >= 0 && size.marginY >= 0)
        // 边距收缩仍保留至少一部分预绘（12MB 比视口 10.4MB 大）。
        assertTrue(size.marginX > 0)
    }

    @Test fun viewportLargerThanBudgetDisablesCache() {
        assertNull(staticBaseSize(1080, 2400, policy.copy(maxBaseBytes = 8L * 1024 * 1024)))
        assertNull(staticBaseSize(5000, 8000, policy))
        assertNull(staticBaseSize(0, 100, policy))
        assertNull(staticBaseSize(1080, 2400, policy.copy(enabled = false)))
        // 总预算不足时即使单图上限够也会收缩或禁用。
        assertNull(staticBaseSize(1080, 2400, policy.copy(maxTotalBytes = 16L * 1024 * 1024)))
    }

    @Test fun coarseBitmapFollowsCampusAspectAndRejectsInvalidBounds() {
        val wide = coarseBitmapSize(MapBounds(-1000f, -500f, 0f, 0f))!!
        assertEquals(640, wide[0])
        assertEquals(320, wide[1])
        val tall = coarseBitmapSize(MapBounds(0f, 0f, 500f, 1000f))!!
        assertEquals(320, tall[0])
        assertEquals(640, tall[1])
        assertNull(coarseBitmapSize(MapBounds(0f, 0f, 0f, 10f)))
        assertNull(coarseBitmapSize(MapBounds(10f, 0f, 0f, 10f)))
        assertNull(coarseBitmapSize(MapBounds(0f, 0f, 100f, 100f), 0))
    }

    @Test fun staticBaseEqualsViewportWhenCameraMatches() {
        val baseCam = MapCamera(100f, 200f, 2f)
        val size = staticBaseSize(1000, 2000, policy)!!
        val dst = staticBaseDstRect(baseCam, baseCam, size.bitmapW, size.bitmapH, 1000f, 2000f)
        assertEquals(-size.marginX.toFloat(), dst.x, 1e-4f)
        assertEquals(-size.marginY.toFloat(), dst.y, 1e-4f)
        assertEquals(size.bitmapW.toFloat(), dst.width, 1e-4f)
        assertEquals(size.bitmapH.toFloat(), dst.height, 1e-4f)
    }

    @Test fun everyCachedPixelMapsToSameWorldPointUnderCurrentCamera() {
        val baseCam = MapCamera(120f, -40f, 2.5f)
        val cam = MapCamera(90f, -10f, 4.1f)
        val viewW = 1000f
        val viewH = 2000f
        val marginX = 150
        val marginY = 300
        val bitmapW = (viewW + 2 * marginX).toInt()
        val bitmapH = (viewH + 2 * marginY).toInt()
        val dst = staticBaseDstRect(cam, baseCam, bitmapW, bitmapH, viewW, viewH)
        val ratio = cam.scale / baseCam.scale
        for ((px, py) in listOf(0 to 0, 600 to 1200, bitmapW to bitmapH, 137 to 1901)) {
            // 位图像素在缓存相机下对应的世界坐标：
            val wx = baseCam.cx + (px - bitmapW / 2f) / baseCam.scale
            val wy = baseCam.cy - (py - bitmapH / 2f) / baseCam.scale
            val expectedX = viewW / 2f + (wx - cam.cx) * cam.scale
            val expectedY = viewH / 2f - (wy - cam.cy) * cam.scale
            assertEquals(expectedX, dst.x + px * ratio, 2e-3f)
            assertEquals(expectedY, dst.y + py * ratio, 2e-3f)
            // 与全局相机投影函数一致，保证动态层（标签/点位/高亮）与静态底图同帧对齐：
            assertEquals(screenX(wx, cam, viewW), dst.x + px * ratio, 2e-3f)
            assertEquals(screenY(wy, cam, viewH), dst.y + py * ratio, 2e-3f)
        }
    }

    @Test fun panDeltaProjectsCameraCenterByScaleDifference() {
        val baseCam = MapCamera(0f, 0f, 2f)
        val cam = MapCamera(50f, -20f, 2f)
        val dst = staticBaseDstRect(cam, baseCam, 1000, 2000, 1000f, 2000f)
        // 相机中心向东 50 米、向南 20 米：底图应向左 100px、向上 40px。
        assertEquals(-100f, dst.x, 1e-4f)
        assertEquals(-40f, dst.y, 1e-4f)
        assertEquals(1000f, dst.width, 1e-4f)
        assertEquals(2000f, dst.height, 1e-4f)
    }

    @Test fun coarseBaseRectMatchesWorldBoundsProjection() {
        val cam = MapCamera(30f, -15f, 1.75f)
        val bounds = MapBounds(-200f, -300f, 400f, 250f)
        val dst = coarseBaseDstRect(cam, bounds, 1000f, 2200f)
        assertEquals(screenX(bounds.minX, cam, 1000f), dst.x, 1e-4f)
        assertEquals(screenY(bounds.maxY, cam, 2200f), dst.y, 1e-4f)
        assertEquals(bounds.width * cam.scale, dst.width, 1e-4f)
        assertEquals(bounds.height * cam.scale, dst.height, 1e-4f)
    }

    @Test fun environmentKeyDetectsThemeSizeDensityAndDataChanges() {
        val key = StaticBaseKey("v1", mapPalette(false), 1080, 2400, 2.75f, 10f, 20f, 1.5f, 162, 360)
        assertTrue(key.sameEnvironment(key.copy(cx = -300f, cy = 80f, scale = 3.2f)))
        assertFalse(key.sameEnvironment(key.copy(dataVersion = "v2")))
        assertFalse(key.sameEnvironment(key.copy(palette = mapPalette(true))))
        assertFalse(key.sameEnvironment(key.copy(viewW = 1000)))
        assertFalse(key.sameEnvironment(key.copy(viewH = 2000)))
        assertFalse(key.sameEnvironment(key.copy(density = 3f)))
        assertFalse(key.sameEnvironment(key.copy(marginX = 0)))
    }

    @Test fun dynamicPolicyUsesApprovedHighMemoryExperimentValues() {
        val high = deviceStaticBasePolicy(memoryClassMb = 384, lowRamDevice = false, screenMaxDimPx = 2400)
        assertEquals(0.30f, high.marginFraction, 1e-6f)
        assertEquals(40L * 1024 * 1024, high.maxBaseBytes)
        assertEquals(96L * 1024 * 1024, high.maxTotalBytes)
        assertEquals(1536, high.coarseMaxDim)
        assertEquals(50L, high.debounceMs)
        assertTrue(high.gestureIntervalMs in 80L..120L)
        val size = staticBaseSize(1080, 2400, high)
        assertNotNull(size)
        size!!
        // 高内存 40MiB 单图预算下保留约 30% 边距：1728x3840 ≈ 25.3MiB。
        assertEquals(1728, size.bitmapW)
        assertEquals(3840, size.bitmapH)
        assertTrue(size.bytes <= high.maxBaseBytes)
        assertTrue(size.bytes * 2 + 1536L * 683 * 4 <= high.maxTotalBytes)
    }

    @Test fun dynamicPolicyFallsBackConservativelyForLowMemoryDevices() {
        val low = deviceStaticBasePolicy(memoryClassMb = 512, lowRamDevice = true, screenMaxDimPx = 2400)
        assertTrue(low.marginFraction <= 0.15f)
        assertTrue(low.maxBaseBytes <= 16L * 1024 * 1024)
        assertTrue(low.maxTotalBytes <= 32L * 1024 * 1024)
        assertTrue(low.coarseMaxDim <= 640)
        assertEquals(0L, low.gestureIntervalMs)
        val mid = deviceStaticBasePolicy(memoryClassMb = 160, lowRamDevice = false, screenMaxDimPx = 2400)
        assertTrue(mid.marginFraction in 0.15f..0.24f)
        assertTrue(mid.maxBaseBytes in 16L * 1024 * 1024..28L * 1024 * 1024)
        assertTrue(mid.maxBaseBytes < highMemoryBase())
    }

    private fun highMemoryBase() = 40L * 1024 * 1024

    @Test fun coverageHelperAllowsReusingBaseOnlyWhenViewportFullyInsideWithSafetyMargin() {
        val policy = deviceStaticBasePolicy(384, false, 2400)
        val size = staticBaseSize(1080, 2400, policy)!!
        val base = StaticBaseKey("v1", mapPalette(false), 1080, 2400, 2.75f, 100f, 200f, 2f, size.marginX, size.marginY)
        val env = base.copy(cx = 0f, cy = 0f)
        // 边距 30% = 324px/720px；安全边 4% 视口（43.2px/96px）后仍允许一定平移。
        assertTrue(staticBaseCovers(base, size.bitmapW, size.bitmapH, MapCamera(100f, 200f, 2f), 1080, 2400, env))
        assertTrue(staticBaseCovers(base, size.bitmapW, size.bitmapH, MapCamera(200f, 250f, 2f), 1080, 2400, env))
        // 超出可覆盖边界 → 必须提前重建。
        assertFalse(staticBaseCovers(base, size.bitmapW, size.bitmapH, MapCamera(480f, 200f, 2f), 1080, 2400, env))
        assertFalse(staticBaseCovers(base, size.bitmapW, size.bitmapH, MapCamera(100f, 200f, 2.2f), 1080, 2400, env))
        assertFalse(staticBaseCovers(base, size.bitmapW, size.bitmapH, MapCamera(100f, 200f, 2f), 1080, 2400,
            env.copy(palette = mapPalette(true))))
    }

    @Test fun staleGestureFrameIsReusedOnlyWhenClearlyCloserToLatestCamera() {
        val env = StaticBaseKey("v1", mapPalette(false), 1080, 2400, 2.75f, 0f, 0f, 1f, 324, 720)
        val cam = MapCamera(0f, 0f, 1.10f)
        // 当前底图比例 0.90（误差约 20%），新完成的手势中间帧比例 1.08（误差约 1.8%）→ 允许复用发布。
        assertTrue(staticBaseImproves(env.copy(scale = 1.08f), env.copy(scale = 0.90f), cam, 1080, 2400, env))
        // 新结果反而更偏离当前相机 → 不发布。
        assertFalse(staticBaseImproves(env.copy(scale = 0.82f), env.copy(scale = 1.08f), cam, 1080, 2400, env))
        // 落后过多（>45% 缩放误差）的陈旧结果丢弃。
        assertFalse(staticBaseImproves(env.copy(scale = 1.80f), null, cam, 1080, 2400, env))
        // 环境不一致不发布。
        assertFalse(staticBaseImproves(env.copy(scale = 1.08f, palette = mapPalette(true)), null, cam, 1080, 2400, env))
        // 仅视口中心更近、但比例一致时不做“中间帧替换”（纯平移仍由完整覆盖判定 covers 控制，避免频繁换图）。
        val cam2 = MapCamera(0f, 0f, 1f)
        assertFalse(staticBaseImproves(env.copy(cx = 10f), env.copy(cx = 120f), cam2, 1080, 2400, env))
        // 环境不匹配的旧底图视为无可用底图，只要新帧偏差可接受即可发布。
        assertTrue(staticBaseImproves(env.copy(cx = 10f, scale = 1f), env.copy(cx = 10f, palette = mapPalette(true)), cam2, 1080, 2400, env))
    }
}
