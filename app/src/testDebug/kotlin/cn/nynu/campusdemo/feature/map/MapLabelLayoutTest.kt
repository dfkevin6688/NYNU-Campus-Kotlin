package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapLabelLayoutTest {
    @Test fun planningBoundsExpandThirtyPercentOnEverySide() {
        val cam = MapCamera(100f, -50f, 2f)
        val plan = labelPlanningBounds(cam, 1000f, 2000f)
        // 视口半宽 500px/2=250m，四周各扩展 30% 视口宽 300px/2=150m → 半宽 400m；纵向同理 800m。
        assertEquals(100f - 400f, plan.minX, 0.01f)
        assertEquals(100f + 400f, plan.maxX, 0.01f)
        assertEquals(-50f - 800f, plan.minY, 0.01f)
        assertEquals(-50f + 800f, plan.maxY, 0.01f)
        assertTrue(labelBoundsContained(labelPlanningBounds(cam, 500f, 900f), plan))
    }

    @Test fun coverageBufferReusesLayoutWhilePanningAndTriggersIncrementalFillNearEdge() {
        val cam = MapCamera(0f, 0f, 2f)
        val w = 1000f
        val h = 2000f
        val planning = labelPlanningBounds(cam, w, h)
        val coverage = labelCoverageBounds(planning, cam, w, h)
        // 覆盖范围比规划范围每侧再大 35% 视口：半宽 400m + 175m = 575m，半高 800m + 350m = 1150m。
        assertEquals(575f, coverage.maxX, 0.01f)
        assertEquals(1150f, coverage.maxY, 0.01f)
        val trigger = labelTriggerBounds(coverage, cam, w, h)
        assertEquals(575f - 60f, trigger.maxX, 0.01f)
        assertEquals(1150f - 120f, trigger.maxY, 0.01f)

        // 同一比例尺纯平移：缓存覆盖内直接复用；接近触发带之前不需要重新规划。
        val smallPan = MapCamera(50f, 0f, 2f)
        assertTrue(labelBoundsContained(labelPlanningBounds(smallPan, w, h), coverage))
        assertTrue(labelBoundsContained(labelPlanningBounds(smallPan, w, h), trigger))

        // 平移接近缓存边界：规划区域仍被覆盖但已进入提前补充触发带。
        val nearEdge = MapCamera(0f, 250f, 2f)
        assertTrue(labelBoundsContained(labelPlanningBounds(nearEdge, w, h), coverage))
        assertFalse(labelBoundsContained(labelPlanningBounds(nearEdge, w, h), trigger))

        // 平移超出缓存：必须重建/扩展覆盖范围。
        val farPan = MapCamera(0f, 500f, 2f)
        assertFalse(labelBoundsContained(labelPlanningBounds(farPan, w, h), coverage))
        val extended = coverage.union(labelCoverageBounds(labelPlanningBounds(farPan, w, h), farPan, w, h))
        assertTrue(labelBoundsContained(labelPlanningBounds(farPan, w, h), extended))
        assertTrue(extended.maxY > coverage.maxY)
    }

    @Test fun rankLevelHysteresisPreventsFlickerNearCriticalWidths() {
        assertEquals(1, labelRankLevel(0, 1500f))
        assertEquals(2, labelRankLevel(0, 1000f))
        assertEquals(3, labelRankLevel(0, 500f))

        // 等级 1 缩放到 1400 附近：进入 1302 前保持 1，越过才升到 2；等级 2 回缩超过 1498 才回 1。
        assertEquals(1, labelRankLevel(1, 1400f))
        assertEquals(1, labelRankLevel(1, 1310f))
        assertEquals(2, labelRankLevel(1, 1290f))
        assertEquals(2, labelRankLevel(2, 1400f))
        assertEquals(2, labelRankLevel(2, 1490f))
        assertEquals(1, labelRankLevel(2, 1510f))

        // 等级 2/3 的 760 边界同样带滞回：2 需 <706.8 才升 3；3 需 >813.2 才回 2。
        assertEquals(2, labelRankLevel(2, 720f))
        assertEquals(3, labelRankLevel(2, 700f))
        assertEquals(3, labelRankLevel(3, 800f))
        assertEquals(2, labelRankLevel(3, 830f))
        // 一次跨越两个等级也能直接收敛到目标等级。
        assertEquals(1, labelRankLevel(3, 2000f))
        assertEquals(3, labelRankLevel(1, 400f))
    }

    @Test fun partiallyVisibleLabelsAreKeptAndClippedInsteadOfHidden() {
        val clip = Rect(0f, 100f, 1080f, 2000f)
        // 建筑锚点/文字只露出一部分：仍视为可见，允许自然裁剪。
        assertTrue(labelRectVisible(Rect(-30f, 400f, 50f, 430f), clip))
        assertTrue(labelRectVisible(Rect(1040f, 400f, 1120f, 430f), clip))
        assertTrue(labelRectVisible(Rect(500f, 1980f, 600f, 2040f), clip))
        assertTrue(labelRectVisible(Rect(500f, 60f, 600f, 120f), clip))
        // 完全在裁剪区域之外才隐藏；紧贴边界不绘制。
        assertFalse(labelRectVisible(Rect(1090f, 400f, 1200f, 430f), clip))
        assertFalse(labelRectVisible(Rect(-120f, 400f, -10f, 430f), clip))
        assertFalse(labelRectVisible(Rect(500f, -40f, 600f, 90f), clip))
        assertFalse(labelRectVisible(Rect(500f, 2020f, 600f, 2050f), clip))
        assertFalse(labelRectVisible(Rect(0f, 400f, 1080f, 400f), clip))
    }
}
