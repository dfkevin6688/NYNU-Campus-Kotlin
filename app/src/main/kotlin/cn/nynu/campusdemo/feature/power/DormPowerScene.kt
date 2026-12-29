package cn.nynu.campusdemo.feature.power

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate

/** Original vector artwork, pinned to the bottom-right of the real reading. */
@Composable
internal fun DormPowerScene(night: Boolean, modifier: Modifier) {
    Canvas(modifier) {
        val factor = minOf(size.width / 180f, size.height / 168f)
        translate(size.width - 180f * factor, size.height - 168f * factor) {
            scale(factor, pivot = Offset.Zero) { dormCourtyard(night) }
        }
    }
}

internal fun DrawScope.dormCourtyard(night: Boolean) {
    fun ink(day: Long, evening: Long) = Color(if (night) evening else day)
    fun block(c: Color, x: Int, y: Int, w: Int, h: Int, radius: Float = 0f) =
        drawRoundRect(c, Offset(x.toFloat(), y.toFloat()), Size(w.toFloat(), h.toFloat()), CornerRadius(radius))
    fun circle(c: Color, x: Int, y: Int, radius: Float) =
        drawCircle(c, radius, Offset(x.toFloat(), y.toFloat()))
    val cream = ink(0xFFFFF8E8, 0xFF768BA8)
    val clay = ink(0xFFE8A175, 0xFF655C76)
    val wall = ink(0xFFFFDDB0, 0xFF586F90)
    val sill = ink(0xFFBB7654, 0xFF263D62)
    val glass = ink(0xFF6FAFC3, 0xFF1A3052)
    val metal = ink(0xFF517C87, 0xFF233957)
    val leaves = ink(0xFF4BAC88, 0xFF185866)
    val shade = ink(0xFF278C7E, 0xFF103B4A)
    val mint = ink(0xFF87D6A3, 0xFF31807D)
    val sun = ink(0xFFFFC350, 0xFFFFE5A7)
    val orbX = if (night) 137 else 135
    circle(sun.copy(alpha = .13f), orbX, 30, 26f)
    circle(sun.copy(alpha = .22f), orbX, 30, 20f)
    circle(sun, orbX, 30, 14f)
    if (night) {
        circle(Color(0xFF284870), orbX + 5, 25, 12f)
        for ((x,y) in listOf(36 to 24, 65 to 41, 98 to 14, 164 to 55, 159 to 17)) {
            block(sun, x, y - 2, 1, 5)
            block(sun, x - 2, y, 5, 1)
        }
    } else {
        val white = Color(0xFFF7FDFF)
        for ((x,y) in listOf(25 to 46, 80 to 24)) {
            circle(white, x + 11, y, 7f)
            circle(white, x + 20, y - 3, 10f)
            circle(white, x + 31, y, 6f)
            block(white, x, y, 42, 7, 4f)
        }
    }
    // Courtyard trees behind the shaded side of the building.
    circle(mint, 171, 116, 36f)
    circle(leaves, 155, 122, 30f)
    circle(shade, 179, 131, 26f)
    block(mint, 20, 149, 180, 32, 16f)
    block(clay, 48, 61, 107, 94)
    block(wall, 48, 61, 87, 94)
    block(clay, 70, 50, 34, 9)
    block(cream, 68, 49, 37, 4, 1f)
    block(sill, 48, 62, 107, 4)
    block(cream, 43, 57, 117, 6, 2f)
    block(clay, 134, 57, 26, 6, 2f)
    for (floor in 0..2) {
        val y = 70 + 27 * floor
        block(sill, 142, y + 1, 7, 15, 1f)
        block(glass, 142, y + 3, 5, 13)
        for (unit in 0..2) {
            val x = 53 + 27 * unit
            if (floor == 2 && unit == 1) {
                block(sill, x - 1, y + 5, 22, 26)
                block(metal, x + 2, y + 7, 16, 24)
                block(if (night) sun else glass, x + 3, y + 7, 14, 5)
                block(cream, x - 6, y + 3, 32, 4, 1f)
                block(cream, x - 4, 151, 28, 4)
                continue
            }
            val lampOn = night && (unit + 2 * floor) % 3 != 0
            if (lampOn) circle(sun.copy(alpha = .18f), x + 10, y + 10, 15f)
            block(cream, x, y, 20, 19, 1f)
            block(if (lampOn) sun else glass, x + 2, y + 2, 16, 15)
            block(if (lampOn) Color(0xFFFFBE68) else metal, x + 2, y + 2, 16, 3)
            block(cream, x + 9, y + 2, 2, 15)
            // A balcony with railings and one laundry line.
            block(sill, x - 2, y + 21, 24, 3, 1f)
            block(cream, x - 3, y + 19, 26, 3, 1f)
            block(metal, x - 1, y + 12, 22, 1)
            for (bar in 0..5) block(metal, x + bar * 4, y + 13, 1, 6)
            if (floor == 1 && unit == 0) {
                block(ink(0xFFFF8077, 0xFFB46B69), x, y + 12, 8, 9, 1f)
                block(cream, x, y + 18, 8, 1)
                translate(x + 10f, y + 12f) {
                    drawPath(Path().apply {
                        moveTo(0f, 3f); lineTo(3f, 0f); lineTo(8f, 0f); lineTo(11f, 3f)
                        lineTo(9f, 5f); lineTo(8f, 4f); lineTo(8f, 9f); lineTo(3f, 9f)
                        lineTo(3f, 4f); lineTo(2f, 5f); close()
                    }, ink(0xFFFFFAEB, 0xFF96A2C7))
                }
            }
        }
    }
    // Curved path, sunlit tree crowns, and a low hedge in front.
    drawPath(Path().apply {
        moveTo(77f, 155f); lineTo(104f, 155f); lineTo(128f, 169f)
        lineTo(55f, 169f); close()
    }, cream)
    for ((x,y) in listOf(36 to 114, 154 to 122)) {
        block(sill, x - 2, y, 5, 157 - y, 2f)
        circle(shade, x, y + 3, 17f)
        circle(leaves, x - 3, y - 4, 16f)
        circle(mint, x - 6, y - 12, 10f)
        drawLine(shade, Offset(x.toFloat(), y + 18f), Offset(x - 6f, y + 7f), 2f)
    }
    for (x in listOf(14, 30, 46, 60, 135, 150, 168, 179)) {
        circle(shade, x, 164, 13f)
        circle(leaves, x - 4, 160, 9f)
    }
}
