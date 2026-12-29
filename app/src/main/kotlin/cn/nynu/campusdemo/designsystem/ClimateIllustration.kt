package cn.nynu.campusdemo.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate

internal data class ClimateLook(val start: Color, val end: Color, val ink: Color, val button: Color)

internal fun climateLook(mode: String, on: Boolean, dark: Boolean): ClimateLook {
    val match = if (on) mode else "off"
    val values = if (dark) when (match) {
        "cool" -> longArrayOf(0xFF183857, 0xFF1A3049, 0xFFB1DCFF, 0xFF294B6D)
        "heat" -> longArrayOf(0xFF49312D, 0xFF2D2B39, 0xFFFFBE8D, 0xFF563D38)
        "dry" -> longArrayOf(0xFF16404A, 0xFF172E43, 0xFF90E5E6, 0xFF25505B)
        "fan" -> longArrayOf(0xFF1B3E42, 0xFF182E40, 0xFF9FE7CA, 0xFF28534E)
        "auto" -> longArrayOf(0xFF293758, 0xFF212D49, 0xFFC7D6FF, 0xFF3C4D77)
        else -> longArrayOf(0xFF283B51, 0xFF1B2D42, 0xFFB9CDEA, 0xFF364C66)
    } else when (match) {
        "cool" -> longArrayOf(0xFFDAF0FF, 0xFFEDF7FF, 0xFF0864AC, 0xFFFCFEFF)
        "heat" -> longArrayOf(0xFFFFE4CB, 0xFFFFF4EC, 0xFFA24A17, 0xFFFFFCF8)
        "dry" -> longArrayOf(0xFFD6F3F5, 0xFFECFAFA, 0xFF0E6875, 0xFFFAFFFF)
        "fan" -> longArrayOf(0xFFD9F4E8, 0xFFEDF9F3, 0xFF126D58, 0xFFFBFFFD)
        "auto" -> longArrayOf(0xFFDFE8FF, 0xFFF2F6FF, 0xFF374E9B, 0xFFFCFDFF)
        else -> longArrayOf(0xFFE3ECF5, 0xFFF1F6FB, 0xFF405C79, 0xFFFAFCFF)
    }
    return ClimateLook(Color(values[0]), Color(values[1]), Color(values[2]), Color(values[3]))
}

/** Static wall unit illustration, driven by remote settings rather than equipment telemetry. */
@Composable
internal fun WallClimateIllustration(mode: String, on: Boolean, dark: Boolean, accent: Color, modifier: Modifier) {
    Canvas(modifier) {
        val k = minOf(size.width / 252f, size.height / 110f)
        translate((size.width - 252f * k) / 2f, (size.height - 110f * k) / 2f) {
            scale(k, pivot = Offset.Zero) { drawClimateUnit(mode, on, dark, accent) }
        }
    }
}

private fun DrawScope.drawClimateUnit(mode: String, on: Boolean, dark: Boolean, accent: Color) {
    val shadow = if (dark) Color(0xFF071725) else Color(0xFF547791)
    val edge = if (dark) Color(0xFF7892AD) else Color(0xFFB4C9DC)
    val top = if (dark) Color(0xFFCDDFED) else Color(0xFFFFFFFF)
    val bottom = if (dark) Color(0xFF778DA9) else Color(0xFFDEEBF6)
    fun block(color: Color, x: Float, y: Float, width: Float, height: Float, radius: Float) =
        drawRoundRect(color, Offset(x, y), Size(width, height), CornerRadius(radius))
    fun line(color: Color, x: Float, y: Float, endX: Float, endY: Float, width: Float = 1f) =
        drawLine(color, Offset(x, y), Offset(endX, endY), width, StrokeCap.Round)
    fun drop(x: Float, y: Float, w: Float) {
        val outline = Path().apply {
            moveTo(x, y - w); cubicTo(x + w, y + 1, x + w, y + w, x, y + w)
            cubicTo(x - w, y + w, x - w, y + 1, x, y - w); close()
        }
        drawPath(outline, accent.copy(alpha = .58f), style = Stroke(1.4f))
    }
    fun flake(x: Float, y: Float, r: Float) {
        val color = accent.copy(alpha = .64f)
        line(color, x, y - r, x, y + r, 1.6f)
        line(color, x - r * .86f, y - r * .5f, x + r * .86f, y + r * .5f, 1.6f)
        line(color, x - r * .86f, y + r * .5f, x + r * .86f, y - r * .5f, 1.6f)
    }

    // Wall mount and illuminated appliance casing.
    block(shadow.copy(alpha = .10f), 32f, 15f, 194f, 58f, 15f)
    block(shadow.copy(alpha = .20f), 26f, 12f, 200f, 57f, 14f)
    val casing = Path().apply {
        moveTo(38f, 7f); lineTo(212f, 7f)
        quadraticTo(226f, 7f, 226f, 21f); lineTo(224f, 46f)
        quadraticTo(223f, 63f, 204f, 64f); lineTo(48f, 64f)
        quadraticTo(29f, 63f, 28f, 46f); lineTo(26f, 21f)
        quadraticTo(26f, 7f, 38f, 7f); close()
    }
    drawPath(casing, Brush.verticalGradient(listOf(top, bottom), 7f, 64f))
    drawPath(casing, edge, style = Stroke(1.2f))
    line(Color.White.copy(alpha = .6f), 45f, 12f, 208f, 12f)
    line(edge, 38f, 45f, 214f, 45f)
    val indicator = if (on) Color(0xFF298D66) else shadow.copy(alpha = .27f)
    block(shadow.copy(alpha = .15f), 188f, 24f, 22f, 9f, 4f)
    drawCircle(indicator, 2.1f, Offset(201f, 28.5f))
    drawCircle(edge, 1.1f, Offset(194f, 28.5f))

    if (!on) {
        // A closed vane is visibly different from the open recessed grille.
        block(edge, 44f, 51f, 164f, 7f, 3f)
        block(bottom, 44f, 49f, 164f, 6f, 3f)
        return
    }

    block(Color(0xFF314B64), 42f, 48f, 168f, 12f, 4f)
    for (i in 0..19) {
        val x = 48f + i * 8f
        line(edge.copy(alpha = .70f), x, 51f, x - 1.6f, 57f, 1f)
    }
    val vane = Path().apply {
        moveTo(47f, 57f); lineTo(205f, 57f); lineTo(200f, 66f); lineTo(52f, 66f); close()
    }
    drawPath(vane, top)
    drawPath(vane, edge, style = Stroke(1.1f))

    for (i in 0..2) {
        val x = 87f + i * 39f
        val direction = if (i == 0) -1 else if (i == 2) 1 else 0
        val flow = Path().apply {
            moveTo(x, 72f)
            cubicTo(x + direction * 5f, 79f, x - direction * 3f, 86f, x + direction * 15f, 95f)
        }
        drawPath(flow, accent.copy(alpha = .48f - i * .06f), style = Stroke(2f, cap = StrokeCap.Round))
    }
    when (mode) {
        "cool" -> {
            flake(44f, 84f, 7f)
            flake(202f, 88f, 6f)
            flake(64f, 102f, 3f)
        }
        "heat" -> {
            val center = Offset(204f, 86f)
            drawCircle(accent.copy(alpha = .20f), 12f, center)
            drawCircle(accent.copy(alpha = .72f), 6f, center)
            for (i in 0..7) {
                val angle = i * Math.PI / 4
                val unit = Offset(kotlin.math.cos(angle).toFloat(), kotlin.math.sin(angle).toFloat())
                drawLine(accent.copy(alpha = .75f), center + unit * 9f, center + unit * 13f, 1.5f, StrokeCap.Round)
            }
        }
        "dry" -> {
            drop(51f, 84f, 5f)
            drop(191f, 90f, 7f)
            drop(206f, 100f, 3f)
        }
        "fan" -> {
            val swirl = Path().apply {
                moveTo(163f, 98f); lineTo(207f, 98f)
                cubicTo(222f, 98f, 219f, 82f, 211f, 86f)
            }
            drawPath(swirl, accent.copy(alpha = .54f), style = Stroke(1.8f, cap = StrokeCap.Round))
        }
    }
}
