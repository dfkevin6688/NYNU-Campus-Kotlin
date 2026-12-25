package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectedLabelPlacementTest {
    private val dp = 3f
    private val dot = Offset(300f, 600f)

    private fun keepOut(d: Offset) = Rect(d.x - 11f * dp, d.y - 11f * dp, d.x + 11f * dp, d.y + 11f * dp)

    @Test
    fun placesPillAboveDotAndNeverCoversIt() {
        val p = placeSelectedLabel(dot, 180f, 36f, 600f, 1200f, dp)!!
        assertFalse(p.below)
        assertFalse(p.pill.overlaps(keepOut(dot)))
        // 胶囊底边在圆点上方留出 14dp 间隔（不再压住圆点）。
        assertTrue(p.pill.bottom <= dot.y - 14f * dp + 0.01f)
        assertEquals(dot.x, p.pill.center.x, 0.01f)
        // 文字左上角 = 胶囊左上角 + 6dp/3dp 内边距。
        assertEquals(p.pill.left + 6f * dp, p.textTopLeft.x, 0.01f)
        assertEquals(p.pill.top + 3f * dp, p.textTopLeft.y, 0.01f)
    }

    @Test
    fun flipsBelowWhenNoRoomAbove() {
        val nearTop = Offset(300f, 60f)
        val p = placeSelectedLabel(nearTop, 180f, 36f, 600f, 1200f, dp, avoidTop = 0f, avoidBottom = 0f)!!
        assertTrue(p.below)
        assertFalse(p.pill.overlaps(keepOut(nearTop)))
        assertTrue(p.pill.top >= nearTop.y + 14f * dp - 0.01f)
    }

    @Test
    fun avoidsReservedAreasThenFallsBackGracefully() {
        val first = placeSelectedLabel(dot, 180f, 36f, 600f, 1200f, dp)!!
        val blocked = placeSelectedLabel(dot, 180f, 36f, 600f, 1200f, dp, 0f, 0f, listOf(first.pill))!!
        assertFalse(blocked.pill.overlaps(first.pill))
        assertFalse(blocked.pill.overlaps(keepOut(dot)))
        // 上方三个候选位都被占时翻到下方。
        val above = Rect(first.pill.left, first.pill.top, first.pill.right, first.pill.bottom)
        val wide = Rect(0f, above.top, 600f, above.bottom)
        val below = placeSelectedLabel(dot, 180f, 36f, 600f, 1200f, dp, 0f, 0f, listOf(wide))!!
        assertTrue(below.below)
        assertFalse(below.pill.overlaps(keepOut(dot)))
    }

    @Test
    fun clampsIntoViewportNearEdges() {
        val edge = Offset(30f, 600f)
        val p = placeSelectedLabel(edge, 180f, 36f, 600f, 1200f, dp)!!
        assertTrue(p.pill.left >= 4f * dp - 0.01f)
        assertTrue(p.pill.right <= 600f - 4f * dp + 0.01f)
        assertFalse(p.pill.overlaps(keepOut(edge)))
    }

    @Test
    fun returnsNullWhenDotOutsideClipOrPillTooWide() {
        assertNull(placeSelectedLabel(Offset(-20f, 600f), 180f, 36f, 600f, 1200f, dp))
        assertNull(placeSelectedLabel(Offset(300f, 10f), 180f, 36f, 600f, 1200f, dp, avoidTop = 40f))
        assertNull(placeSelectedLabel(dot, 700f, 36f, 600f, 1200f, dp))
        assertNull(placeSelectedLabel(Offset(Float.NaN, 600f), 180f, 36f, 600f, 1200f, dp))
        assertNull(placeSelectedLabel(Offset(300f, 1200f), 180f, 36f, 600f, 1200f, dp, avoidBottom = 40f))
    }
}
