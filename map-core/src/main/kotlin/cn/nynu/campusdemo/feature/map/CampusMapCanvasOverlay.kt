package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.hypot

/** 地图昼夜配色：浅色陆地为米白底，水面浅蓝、绿地低饱和、普通楼体灰蓝；选中对象用主色描边。 */

/**
 * P1.5 用户位置蓝点：始终按地面物理位置画（与屋顶锚点/选中胶囊明显区分）。
 * 精度圈按当前图层坐标变换绘制：2.5D 为地面圆；45° 实景为 georef 仿射后的椭圆多边形。
 * 朝向扇形使用 georef 方向投影；进入室内时调用方不绘制。只认 [MapLocationSnapshot.markerVisible]。
 */
fun DrawScope.drawUserLocationOverlay(
    snapshot: MapLocationSnapshot,
    rasterMode: Boolean,
    georef: ObliqueGeoref?,
    cam: MapCamera,
    w: Float,
    h: Float,
    palette: MapPalette,
    headingDeg: Float?,
    headingReliable: Boolean,
) {
    if (!snapshot.markerVisible) return
    val lx = snapshot.localX ?: return
    val ly = snapshot.localY ?: return
    val display = MapLocationGeometry.displayPoint(lx, ly, rasterMode, georef)
    val sx = MapCameraMath.screenX(display[0], cam, w)
    val sy = MapCameraMath.screenY(display[1], cam, h)
    val dp = 1.dp.toPx()
    if (sx < -240f * dp || sx > w + 240f * dp || sy < -240f * dp || sy > h + 240f * dp) return
    val dark = palette.land.luminance() < 0.45f
    val accent = if (dark) Color(0xFF62B1FF) else Color(0xFF1A73E8)
    val accuracy = (snapshot.accuracyM ?: 30f).coerceIn(3f, 600f)
    val low = snapshot.status == MapLocationStatus.LOW_ACCURACY

    // 精度范围（跟随实际地图比例与 45° 仿射形变）
    val ring = MapLocationGeometry.accuracyRing(lx, ly, accuracy, rasterMode, georef)
    if (ring.size >= 6) {
        val path = Path()
        var i = 0
        while (i + 1 < ring.size) {
            val px = MapCameraMath.screenX(ring[i], cam, w)
            val py = MapCameraMath.screenY(ring[i + 1], cam, h)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            i += 2
        }
        path.close()
        drawPath(path, accent.copy(alpha = if (low) .08f else .13f))
        val stroke = if (low) {
            Stroke(1.4f * dp, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f * dp, 5f * dp)))
        } else {
            Stroke(1.4f * dp)
        }
        drawPath(path, accent.copy(alpha = if (low) .42f else .55f), style = stroke)
    }

    // 朝向扇形（旋转矢量可用且可靠时）
    if (headingReliable && headingDeg != null && headingDeg.isFinite()) {
        val dir = MapLocationGeometry.headingScreenVector(headingDeg, lx, ly, rasterMode, georef)
        val base = kotlin.math.atan2(dir[1].toDouble(), dir[0].toDouble())
        val half = Math.toRadians(MapLocationTuning.HEADING_HALF_ANGLE_DEG.toDouble())
        val len = MapLocationTuning.HEADING_LENGTH_DP * dp
        val fan = Path()
        fan.moveTo(sx, sy)
        for (k in 0..10) {
            val a = base - half + (2.0 * half) * k / 10.0
            fan.lineTo(sx + (kotlin.math.cos(a) * len).toFloat(), sy + (kotlin.math.sin(a) * len).toFloat())
        }
        fan.close()
        drawPath(fan, accent.copy(alpha = if (low) .16f else .24f))
    }

    // 蓝点：轻阴影 + 白描边 + 蓝色实心
    drawCircle(Color.Black.copy(alpha = .18f), radius = 11f * dp, center = Offset(sx, sy + 1.6f * dp))
    drawCircle(Color.White, radius = 10f * dp, center = Offset(sx, sy))
    drawCircle(accent, radius = 7f * dp, center = Offset(sx, sy))
    drawCircle(Color.White.copy(alpha = .20f), radius = 2.2f * dp, center = Offset(sx - 2.2f * dp, sy - 2.2f * dp))
}

/**
 * P2.5 官方在线全景/航拍点位：蓝色圆形“360”=地面全景，橙色圆形“航拍”=航拍全景（形状+文字+颜色同时区分）。
 * 仅在用户打开对应图层时绘制；与点选共用 [planPanoramaMarkers]，密集时只画不重叠的点（选中优先）。
 * 地面点与定位同链路：局部米制 → 实景 georef 栅格米制（不做屋顶抬升）。
 */
fun DrawScope.drawPanoramaMarkers(
    plan: List<PlacedPanoramaMarker>,
    palette: MapPalette,
    painter: MapLabelPainter,
    w: Float,
    h: Float,
    avoidTop: Float = 0f,
    avoidBottom: Float = 0f,
) {
    if (plan.isEmpty()) return
    val dp = 1.dp.toPx()
    for (m in plan.sortedBy { if (it.selected) 1 else 0 }) {
        val s = m.scene
        val p = Offset(m.x, m.y)
        val r = m.radiusPx
        val fill = if (s.kind == PanoramaKind.GROUND) Color(0xFF1565C0) else Color(0xFFD96A00)
        drawCircle(Color.Black.copy(alpha = .18f), radius = r + 2f * dp, center = Offset(p.x, p.y + 1.4f * dp))
        drawCircle(Color.White, radius = r + 2.2f * dp, center = p)
        if (m.selected) drawCircle(palette.selectEdge, radius = r + 3.6f * dp, center = p, style = Stroke(1.8f * dp))
        drawCircle(fill, radius = r, center = p)
        val glyph = if (s.kind == PanoramaKind.GROUND) "360" else "航拍"
        val glyphLayout = painter.layout(glyph, Color.White, if (m.selected) 9.5f else 8.5f, bold = true)
        drawText(
            glyphLayout,
            topLeft = Offset(p.x - glyphLayout.size.width / 2f, p.y - glyphLayout.size.height / 2f),
        )
        if (m.selected) {
            val nameLayout = painter.layout(s.displayName, Color.White, 11.5f, bold = true)
            val padH = 7f * dp
            val padV = 4f * dp
            val pillW = nameLayout.size.width + padH * 2
            val pillH = nameLayout.size.height + padV * 2
            val left = (p.x - pillW / 2f).coerceIn(4f * dp, (w - pillW - 4f * dp).coerceAtLeast(4f * dp))
            var top = p.y + r + 6f * dp
            if (top + pillH > h - avoidBottom - 4f * dp) top = p.y - r - 6f * dp - pillH
            top = top.coerceAtLeast(avoidTop + 4f * dp)
            val pill = Rect(left, top, left + pillW, top + pillH)
            drawRoundRect(
                color = Color(0xFF0D3556),
                topLeft = pill.topLeft, size = Size(pill.width, pill.height),
                cornerRadius = CornerRadius(8f * dp, 8f * dp),
            )
            drawRoundRect(
                color = Color.White, topLeft = pill.topLeft, size = Size(pill.width, pill.height),
                cornerRadius = CornerRadius(8f * dp, 8f * dp), style = Stroke(1.2f * dp),
            )
            drawText(nameLayout, topLeft = Offset(pill.left + padH, pill.top + padV))
        }
    }
}
