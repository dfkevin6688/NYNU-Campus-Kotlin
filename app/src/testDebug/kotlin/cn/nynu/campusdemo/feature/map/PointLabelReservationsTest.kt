package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PointLabelReservationsTest {
    // 只需要布局结果。构造占位时不应读取位图或触发 Android 绘制。
    private val bitmap = Proxy.newProxyInstance(
        ImageBitmap::class.java.classLoader, arrayOf(ImageBitmap::class.java),
    ) { _, method, _ -> error("Unexpected bitmap access: $method") } as ImageBitmap

    private fun marker(icon: Rect, pill: Rect? = null) = PlacedPointMarker(
        PublicPoint(1, "A", "", "", 0f, 0f, 0.0, 0.0, "", "", "", "", "", 0),
        bitmap, icon.center.x, icon.center.y, icon, pill,
    )

    @Test fun emptyPlanKeepsOnlyExistingObstacles() {
        assertTrue(vectorLabelReservations(emptyList(), emptyList()).isEmpty())
        val panel = Rect(0f, 0f, 120f, 12f)
        assertEquals(listOf(panel), vectorLabelReservations(listOf(panel), emptyList()))
    }

    @Test fun iconWithoutTextDoesNotReserveAnExtraBox() {
        val icon = Rect(42f, 20f, 58f, 36f)
        assertEquals(listOf(icon), vectorLabelReservations(emptyList(), listOf(marker(icon))))
    }

    @Test fun onlyAnExistingPillBlocksTextBelowTheIcon() {
        val icon = Rect(42f, 20f, 58f, 36f)
        val pill = Rect(30f, 39f, 70f, 51f)
        val label = Rect(34f, 42f, 66f, 50f).inflate(3f)
        val withoutText = vectorLabelReservations(emptyList(), listOf(marker(icon)))
        val withText = vectorLabelReservations(emptyList(), listOf(marker(icon, pill)))
        assertFalse(withoutText.any { it.overlaps(label) })
        assertTrue(withText.any { it.overlaps(label) })
    }

    @Test fun overlappingRectsKeepObstacleAndMarkerOrderWithoutMutatingInput() {
        val panel = Rect(-4f, 0f, 20f, 12f)
        val icon = Rect(10f, 8f, 24f, 22f)
        val pill = Rect(2f, 25f, 32f, 36f)
        val next = Rect(26f, 28f, 40f, 42f)
        val obstacles = mutableListOf(panel, icon)
        val reserved = vectorLabelReservations(obstacles, listOf(marker(icon, pill), marker(next)))
        assertEquals(listOf(panel, icon, icon, pill, next), reserved)
        assertEquals(listOf(panel, icon), obstacles)
    }
}
