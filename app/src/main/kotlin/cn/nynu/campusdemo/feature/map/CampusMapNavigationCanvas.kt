package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp

/**
 * P4.2 地图路线绘制：
 * - 室外路线：主题蓝 (#1565C0 浅色底 / #6FB7FF 深色底) + 白色外描边，圆端圆角；
 *   实景模式逐点经 georef 投影到地面位置（不做屋顶抬升），与定位蓝点同链路。
 * - 已走路线（动态导航原型）用低对比灰蓝区分，剩余路线保持主题蓝。
 * - 起终点用“起/终”文字圆标区分（绿/红 + 白边）。
 * - 室内路线按楼层绘制在当前楼层平面坐标系（世界坐标变换内绘制）。
 */
internal fun DrawScope.drawOutdoorNavigationRoute(
    route: NavRoute?,
    progress: NavProgress?,
    rasterMode: Boolean,
    georef: ObliqueGeoref?,
    cam: MapCamera,
    w: Float,
    h: Float,
    palette: MapPalette,
    painter: MapLabelPainter,
) {
    if (route == null || !route.ok || route.points.size < 4) return
    val dark = palette.land.luminance() < 0.45f
    val blue = if (dark) Color(0xFF6FB7FF) else Color(0xFF1565C0)
    val casing = if (dark) Color(0xFF0B2033) else Color.White
    val walkedColor = if (dark) Color(0xFF9AA8B5) else Color(0xFF8C9AAA)
    val dp = 1.dp.toPx()

    fun screenPath(flat: FloatArray): Path {
        val path = Path()
        var i = 0
        var first = true
        while (i + 1 < flat.size) {
            val pt = MapLocationGeometry.displayPoint(flat[i], flat[i + 1], rasterMode, georef)
            val sx = MapCameraMath.screenX(pt[0], cam, w)
            val sy = MapCameraMath.screenY(pt[1], cam, h)
            if (first) { path.moveTo(sx, sy); first = false } else path.lineTo(sx, sy)
            i += 2
        }
        return path
    }

    val remaining = progress?.remainingPoints?.takeIf { it.size >= 4 } ?: route.points
    val remPath = screenPath(remaining)
    // 路线阴影/外描边 → 主体蓝
    drawPath(remPath, Color.Black.copy(alpha = .16f), style = Stroke(width = 12f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(remPath, casing.copy(alpha = .95f), style = Stroke(width = 10.5f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(remPath, blue, style = Stroke(width = 6.2f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round))

    val walked = progress?.walkedPoints
    if (walked != null && walked.size >= 4) {
        val wp = screenPath(walked)
        drawPath(wp, casing.copy(alpha = .85f), style = Stroke(width = 7.5f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(wp, walkedColor, style = Stroke(width = 4.4f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    // 起点标记（已开始导航且已走过一段时仍显示起点位置；到达后显示终点高亮）
    if (progress == null || progress.walkedPoints.isEmpty()) {
        drawRouteEndpointMarker(route.startX, route.startY, rasterMode, georef, cam, w, h, "起", Color(0xFF1E8E5A), painter, dp)
    } else if (walked != null && walked.size >= 2) {
        drawRouteEndpointMarker(walked[0], walked[1], rasterMode, georef, cam, w, h, "起", Color(0xFF1E8E5A), painter, dp)
    }
    val arrived = progress?.arrived == true
    drawRouteEndpointMarker(
        route.endX, route.endY, rasterMode, georef, cam, w, h, "终",
        if (arrived) Color(0xFF1E8E5A) else Color(0xFFC8382E), painter, dp,
    )
}

private fun DrawScope.drawRouteEndpointMarker(
    x: Float, y: Float, rasterMode: Boolean, georef: ObliqueGeoref?,
    cam: MapCamera, w: Float, h: Float, glyph: String, fill: Color,
    painter: MapLabelPainter, dp: Float,
) {
    val pt = MapLocationGeometry.displayPoint(x, y, rasterMode, georef)
    val sx = MapCameraMath.screenX(pt[0], cam, w)
    val sy = MapCameraMath.screenY(pt[1], cam, h)
    if (sx < -60f * dp || sx > w + 60f * dp || sy < -60f * dp || sy > h + 60f * dp) return
    val r = 12f * dp
    drawCircle(Color.Black.copy(alpha = .18f), radius = r + 2f * dp, center = Offset(sx, sy + 1.4f * dp))
    drawCircle(Color.White, radius = r + 2f * dp, center = Offset(sx, sy))
    drawCircle(fill, radius = r, center = Offset(sx, sy))
    val layout = painter.layout(glyph, Color.White, 10.5f, bold = true)
    drawText(layout, topLeft = Offset(sx - layout.size.width / 2f, sy - layout.size.height / 2f))
}

/** 室内路线（当前楼层）：与 drawIndoorScene 相同的世界坐标变换。 */
internal fun DrawScope.drawIndoorNavigationRoute(
    route: IndoorRoute?,
    level: Int,
    cam: MapCamera,
    palette: MapPalette,
    painter: MapLabelPainter,
) {
    val poly = route?.levelPolyline(level) ?: return
    val w = size.width
    val h = size.height
    val dp = 1.dp.toPx()
    withTransform({
        translate(w / 2f, h / 2f)
        scale(cam.scale, -cam.scale, pivot = Offset.Zero)
        translate(-cam.cx, -cam.cy)
    }) {
        val world = 1f / cam.scale.coerceAtLeast(0.0001f)
        val path = Path()
        var i = 0
        var first = true
        while (i + 1 < poly.size) {
            if (first) { path.moveTo(poly[i], poly[i + 1]); first = false } else path.lineTo(poly[i], poly[i + 1])
            i += 2
        }
        drawPath(path, palette.land.copy(alpha = .9f), style = Stroke(width = 9f * dp * world, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(path, Color(0xFF1565C0), style = Stroke(width = 5.2f * dp * world, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val n = poly.size
        val r = 4.2f * dp * world
        drawCircle(Color.White, radius = r + 1.5f * dp * world, center = Offset(poly[0], poly[1]))
        drawCircle(Color(0xFF1E8E5A), radius = r, center = Offset(poly[0], poly[1]))
        drawCircle(Color.White, radius = r + 1.5f * dp * world, center = Offset(poly[n - 2], poly[n - 1]))
        drawCircle(Color(0xFFC8382E), radius = r, center = Offset(poly[n - 2], poly[n - 1]))
    }
}

/** 绘制和点选共同使用屏幕坐标的避让区域。只保留可见路段，防止楼名或图标被路线盖住。 */
internal fun MapScaffold.markerObstacles(cam: MapCamera): List<Rect> {
    val route = state.navRoute
    if (route == null || !route.ok) return listOf(toolBounds)
    val stroke = with(density) { 7.dp.toPx() }
    val screen = Rect(0f, avoidTop, mapWidth, height - avoidBottom)
    val areas = arrayListOf(toolBounds)
    var previous: Offset? = null
    val points = route.points
    for (i in 0 until points.lastIndex step 2) {
        val p = MapLocationGeometry.displayPoint(points[i], points[i + 1], rasterMode, georef)
        val point = Offset(MapCameraMath.screenX(p[0], cam, mapWidth), MapCameraMath.screenY(p[1], cam, height))
        if (i == 0 || i + 2 == points.size) areas.add(Rect(point, 2f * stroke))
        previous?.let { start ->
            val area = Rect(minOf(start.x, point.x), minOf(start.y, point.y),
                maxOf(start.x, point.x), maxOf(start.y, point.y)).inflate(stroke)
            if (area.overlaps(screen)) areas.add(area)
        }
        previous = point
    }
    return areas
}
