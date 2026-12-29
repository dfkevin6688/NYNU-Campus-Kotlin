package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.designsystem.TabGeometry

class TabGeometryTest {

    private val w = 500f
    private val p = 10f
    private val eps = 1e-4f

    private fun assertNear(expected: Float, actual: Float, msg: String = "") {
        assertEquals(msg, expected, actual, eps)
    }

    // 5 等分，宽度 500，padding 10 → 每格宽 (500 - 2*10) / 5 = 96
    // 中心 x_i = 10 + 96*(i+0.5)

    @Test
    fun midwayBetweenAdjacentTabs() {
        assertNear(106f, TabGeometry.lens(w, p, .5f, .25f, false).first)
    }

    @Test
    fun rapidReversalKeepsCenterAndWidth() {
        val forward = TabGeometry.lens(w, p, 1.75f, 1.5f, false)
        val reverse = TabGeometry.lens(w, p, 1.75f, 2f, false)
        assertNear(forward.first, reverse.first)
        assertNear(forward.second, reverse.second)
    }

    @Test
    fun longJumpCapsStretch() {
        assertNear(TabGeometry.lens(w, p, 2f, 1f, false).second,
            TabGeometry.lens(w, p, 2f, 0f, false).second)
    }

    @Test
    fun springOvershootKeepsEndTabCentered() {
        assertNear(58f, TabGeometry.lens(w, p, -.03f, .1f, false).first)
        assertNear(442f, TabGeometry.lens(w, p, 4.03f, 3.9f, false).first)
    }

    @Test
    fun lens_anchorCentersOnTab() {
        for (i in 0..4) {
            val (cx, half) = TabGeometry.lens(w, p, i.toFloat(), i.toFloat(), false)
            assertNear(p + 96f * (i + 0.5f), cx, "anchor center $i")
            assertTrue("half positive $i", half > 0f)
            assertTrue("half within", half <= 48f + eps)
        }
    }

    @Test
    fun restingLensFillsOneTabAndLeavesTheOuterRimVisible() {
        for (width in listOf(288f, 358f, 520f)) {
            val padding = 4f
            val step = (width - padding * 2) / Destination.entries.size
            for (tab in Destination.entries.indices) {
                val (x, half) = TabGeometry.lens(width, padding, tab.toFloat(), tab.toFloat(), false)
                assertNear(step, half * 2)
                assertNear(padding + step * tab, x - half)
                assertTrue(x + half <= width - padding + eps)
            }
        }
    }

    @Test
    fun lens_stretchesBetweenIndices() {
        // anchor 在 1，trail 到 3（差 2），半宽应比单格时更大
        val (_, halfSingle) = TabGeometry.lens(w, p, 2f, 2f, false)
        val (cxMoving, halfMoving) = TabGeometry.lens(w, p, 1f, 3f, false)
        assertTrue("stretch wider", halfMoving > halfSingle)
        // 滑块中心跟随主弹簧，滞后的边缘只改变宽度。
        assertNear(154f, cxMoving, "moving anchor")
        // 不超出容器：中心 ± 半宽 落在 [0,w]
        assertTrue(cxMoving - halfMoving >= 0f - eps)
        assertTrue(cxMoving + halfMoving <= w + eps)
    }

    @Test
    fun settlesToOriginalWidthAfterTap() {
        val resting = TabGeometry.lens(w, p, 2f, 2f, false).second
        val moving = TabGeometry.lens(w, p, 2f, 1.7f, false).second
        val settling = TabGeometry.lens(w, p, 2f, 1.95f, false).second
        assertTrue(moving > settling && settling > resting)
    }

    @Test
    fun lens_endpointsClampInside() {
        for (a in -1..5) {
            val (cx, half) = TabGeometry.lens(w, p, a.toFloat(), 4f - a, false)
            assertTrue("left in $a", cx - half >= 0f - eps)
            assertTrue("right in $a", cx + half <= w + eps)
        }
    }

    @Test
    fun lens_rtl_mirrors() {
        for (i in 0..4) {
            val (cxL, halfL) = TabGeometry.lens(w, p, i.toFloat(), i.toFloat(), false)
            val (cxR, halfR) = TabGeometry.lens(w, p, i.toFloat(), i.toFloat(), true)
            assertNear(w - cxL, cxR, "rtl mirror center $i")
            assertNear(halfL, halfR, "rtl mirror half $i")
        }
    }

    @Test
    fun lens_movingRtlStretches() {
        val (_, halfSingle) = TabGeometry.lens(w, p, 1f, 1f, true)
        val (cxMoving, halfMoving) = TabGeometry.lens(w, p, 1f, 3f, true)
        assertTrue("rtl stretch wider", halfMoving > halfSingle)
        assertNear(w - 154f, cxMoving, "rtl moving center")
        assertTrue(cxMoving - halfMoving >= 0f - eps)
        assertTrue(cxMoving + halfMoving <= w + eps)
    }

    @Test
    fun zeroWidthBeforeLayoutDoesNotInvertLens() {
        for (width in listOf(0f, 12f, 20f)) {
            val (center, half) = TabGeometry.lens(width, 10f, 4f, 0f, false)
            assertNear(width / 2, center)
            assertNear(0f, half)
        }
    }
}
