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


data class PlacedPointMarker(
    val point: PublicPoint,
    val bitmap: ImageBitmap,
    val centerX: Float,
    val centerY: Float,
    val iconRect: Rect,
    val pillRect: Rect? = null,
    val pillLayout: TextLayoutResult? = null,
    val pillTextTopLeft: Offset? = null,
    val selected: Boolean = false,
    val highlighted: Boolean = false,
)

/**
 * 计算本帧实际会画出的公共点标记（图标 + 名称胶囊）。绘制与点选共用同一结果。
 * P1 层级：选中点 → 分类/搜索高亮地点 → 普通公共点；选中的点不受全图隐藏规则影响；
 * 有分类筛选时只画该组地点；图标/胶囊与顶部、底部浮层区域避让。
 */
fun Density.planPointMarkers(
    points: List<PublicPoint>,
    icons: PointIconStore?,
    rasterMode: Boolean,
    georef: ObliqueGeoref?,
    cam: MapCamera,
    w: Float,
    h: Float,
    palette: MapPalette,
    painter: MapLabelPainter,
    selectedPointId: Int = 0,
    highlightedIds: Set<Int> = emptySet(),
    avoidTop: Float = 0f,
    avoidBottom: Float = 0f,
    obstacles: List<Rect> = emptyList(),
    roofPlan: List<PlacedRoofMarker> = emptyList(),
): List<PlacedPointMarker> {
    if (icons == null || points.isEmpty()) return emptyList()
    val iconPx = 22.dp.toPx().toInt().coerceAtLeast(1)
    val full = w / cam.scale
    val filterActive = highlightedIds.isNotEmpty()
    fun priority(p: PublicPoint): Int = when {
        p.id == selectedPointId -> 0
        p.id in highlightedIds -> 1
        else -> 2
    }
    val eligible = points.filter { p ->
        val special = priority(p) < 2
        if (filterActive) special else special || full <= POINT_MARKER_VISIBLE_WIDTH
    }.sortedWith(compareBy({ priority(it) }, { it.order }, { it.id }))
    if (eligible.isEmpty()) return emptyList()
    val margin = 4.dp.toPx()
    val placed = ArrayList<Rect>(eligible.size)
    for (roof in roofPlan) {
        placed.add(roof.pillRect)
        placed.add(Rect(Offset(roof.tipX, roof.tipY), 8.dp.toPx()))
    }
    val out = ArrayList<PlacedPointMarker>(eligible.size)
    for (p in eligible) {
        val pr = priority(p)
        val selected = pr == 0
        val highlighted = pr == 1
        val pos = pointScreenPosition(p, rasterMode, georef, cam, w, h) ?: continue
        if (pos.x < -40f || pos.x > w + 40f || pos.y < -40f || pos.y > h + 40f) continue
        // 顶部搜索/分区与底部卡片覆盖区域不画、也不参与命中（保持绘制与命中一致）
        if (pos.y < avoidTop + 6.dp.toPx() || pos.y > h - avoidBottom - 6.dp.toPx()) continue
        val iconName = if (rasterMode) p.icon3d.ifBlank { p.icon2d } else p.icon2d.ifBlank { p.icon3d }
        val bmp = icons.get(iconName) ?: continue
        val left = kotlin.math.round(pos.x - iconPx / 2f).toInt()
        val top = kotlin.math.round(pos.y - iconPx / 2f).toInt()
        val iconRect = Rect(left.toFloat(), top.toFloat(), left + iconPx.toFloat(), top + iconPx.toFloat())
        if (iconRect.left < 0 || iconRect.right > w || iconRect.top < avoidTop ||
            iconRect.bottom > h - avoidBottom || obstacles.any { it.overlaps(iconRect) }) continue
        if (placed.any { it.overlaps(iconRect.inflate(1.5f)) }) continue
        placed.add(iconRect)
        var pillRect: Rect? = null
        var pillLayout: TextLayoutResult? = null
        var pillTextTopLeft: Offset? = null
        val showNames = selected || highlighted || full < 760f
        if (showNames && p.name.isNotBlank()) {
            val ink = if (selected) palette.roomSelectInk else palette.label
            val layout = painter.layout(p.name, ink, if (selected) 10.5f else 9.5f, bold = selected || highlighted)
            val padH = 4.dp.toPx()
            val padV = 2.dp.toPx()
            val pillW = layout.size.width + padH * 2
            val pillH = layout.size.height + padV * 2
            val px = (pos.x - pillW / 2f).coerceIn(margin, (w - pillW - margin).coerceAtLeast(margin))
            val py = top + iconPx + 3.dp.toPx()
            val pill = Rect(px, py, px + pillW, py + pillH)
            if (pill.right <= w - margin && pill.bottom <= h - avoidBottom - margin &&
                obstacles.none { it.overlaps(pill) } && placed.none { it.overlaps(pill.inflate(1.5f)) }) {
                placed.add(pill)
                pillRect = pill
                pillLayout = layout
                pillTextTopLeft = Offset(px + padH, py + padV)
            }
        }
        out.add(PlacedPointMarker(p, bmp, pos.x, pos.y, iconRect, pillRect, pillLayout, pillTextTopLeft, selected, highlighted))
    }
    return out
}

/** 矢量楼名的屏幕占位按障碍物、各点图标及其可见文字的顺序排列，沿用本帧的矩形。 */
fun vectorLabelReservations(
    obstacles: List<Rect>,
    pointPlan: List<PlacedPointMarker>,
): List<Rect> {
    val reserved = ArrayList<Rect>(obstacles.size + pointPlan.size * 2)
    reserved.addAll(obstacles)
    for (point in pointPlan) {
        reserved.add(point.iconRect)
        point.pillRect?.let(reserved::add)
    }
    return reserved
}

fun DrawScope.drawPointMarkers(plan: List<PlacedPointMarker>, palette: MapPalette) {
    val padH = 4.dp.toPx()
    val padV = 2.dp.toPx()
    val corner = CornerRadius(5.dp.toPx(), 5.dp.toPx())
    // 低优先级先画、选中点最后画，保证选中目标始终最高辨识度
    val ordered = plan.sortedWith(compareBy({ if (it.selected) 2 else if (it.highlighted) 1 else 0 }))
    for (m in ordered) {
        if (m.selected) {
            drawCircle(color = Color.White, radius = m.iconRect.width * 0.78f, center = Offset(m.centerX, m.centerY))
            drawCircle(color = palette.selectEdge, radius = m.iconRect.width * 0.68f, center = Offset(m.centerX, m.centerY))
        }
        drawImage(
            m.bitmap,
            dstOffset = IntOffset(m.iconRect.left.toInt(), m.iconRect.top.toInt()),
            dstSize = IntSize(m.iconRect.width.toInt(), m.iconRect.height.toInt()),
        )
        val layout = m.pillLayout
        val pill = m.pillRect
        val textTopLeft = m.pillTextTopLeft
        if (layout != null && pill != null && textTopLeft != null) {
            drawRoundRect(
                color = when {
                    m.selected -> palette.selectEdge.copy(alpha = SELECTED_PILL_ALPHA)
                    else -> palette.land.copy(alpha = .9f)
                },
                topLeft = pill.topLeft, size = Size(pill.width, pill.height), cornerRadius = corner,
            )
            if (!m.selected) {
                drawRoundRect(
                    color = if (m.highlighted) palette.selectEdge else palette.buildingEdge,
                    topLeft = pill.topLeft, size = Size(pill.width, pill.height), cornerRadius = corner,
                    style = Stroke((if (m.highlighted) 1.4f else 1f).dp.toPx()),
                )
            }
            drawText(layout, topLeft = Offset(pill.left + padH, pill.top + padV))
        }
    }
}

/** 公共点标记命中：图标中心 30dp 半径内或已绘出的名称胶囊内；未画出的标记不在 plan 里。 */
fun hitPointMarker(plan: List<PlacedPointMarker>, tap: Offset, radiusPx: Float): PublicPoint? {
    val r2 = radiusPx * radiusPx
    // 选中的点在视觉上位于最上层，命中时也优先
    val ordered = plan.sortedWith(compareBy({ if (it.selected) 0 else if (it.highlighted) 1 else 2 }))
    for (m in ordered) {
        if (m.pillRect?.contains(tap) == true) return m.point
        val dx = m.centerX - tap.x
        val dy = m.centerY - tap.y
        if (dx * dx + dy * dy <= r2) return m.point
    }
    return null
}

data class PlacedRoofMarker(
    val anchor: RoofAnchor,
    val tipX: Float,
    val tipY: Float,
    val pillRect: Rect,
    val textTopLeft: Offset,
    val layout: TextLayoutResult,
    val selected: Boolean,
    /** 胶囊不在指针正上方时需要引线连到指针尖端。 */
    val leader: Boolean,
    val below: Boolean = false,
)

fun Density.planRoofMarkers(
    roofs: List<RoofAnchor>,
    selectedBuildingId: Int,
    cam: MapCamera,
    w: Float,
    h: Float,
    painter: MapLabelPainter,
    palette: MapPalette,
    avoidTop: Float = 0f,
    avoidBottom: Float = 0f,
    obstacles: List<Rect> = emptyList(),
): List<PlacedRoofMarker> {
    if (roofs.isEmpty()) return emptyList()
    val dp = 1.dp.toPx()
    val padH = 7f * dp
    val padV = 4f * dp
    val margin = 4f * dp
    val stem = 20f * dp
    val placed = ArrayList<Rect>(roofs.size)
    val out = ArrayList<PlacedRoofMarker>(roofs.size)
    // 选中楼栋的标记优先占位；其余按 id 稳定排序
    val ordered = roofs.sortedWith(compareBy({ it.buildingId != selectedBuildingId }, { it.buildingId }))
    // 先保留其他屋顶的尖端，避免先排的楼名盖住相邻楼的锚点。
    val tips = ordered.map { a ->
        val x = MapCameraMath.screenX(a.anchorX, cam, w)
        val y = MapCameraMath.screenY(a.anchorY, cam, h)
        Rect(Offset(x, y), 8f * dp)
    }
    for (a in ordered) {
        val sx = MapCameraMath.screenX(a.anchorX, cam, w)
        val sy = MapCameraMath.screenY(a.anchorY, cam, h)
        if (sx < margin || sx > w - margin) continue
        val tip = Rect(Offset(sx, sy), 8f * dp)
        if (obstacles.any { it.overlaps(tip) } || placed.any { it.overlaps(tip) }) continue
        if (out.any { (Offset(it.tipX, it.tipY) - tip.center).getDistance() < 14.5f * dp }) continue
        if (sy < avoidTop + 8f * dp || sy > h - avoidBottom - 8f * dp) continue
        val selected = a.buildingId == selectedBuildingId
        val ink = if (selected) palette.roomSelectInk else palette.label
        val layout = painter.layout(a.name, ink, if (selected) 13f else 12.5f, bold = true)
        val pillW = layout.size.width + padH * 2
        val pillH = layout.size.height + padV * 2
        val shifts = floatArrayOf(0f, 1f, -1f, 2f, -2f)
        var chosen: Rect? = null
        var chosenBelow = false
        if (pillW > w - margin * 2) continue
        placement@ for (below in listOf(false, true)) {
            val top = if (below) sy + stem else sy - stem - pillH
            if (top < avoidTop + margin || top + pillH > h - avoidBottom - margin) continue
            for (s in shifts) {
                val left = (sx - pillW / 2f + s * (pillW * 0.55f + 6f * dp))
                    .coerceIn(margin, w - margin - pillW)
                val rect = Rect(left, top, left + pillW, top + pillH)
                if (tips.any { it.overlaps(rect) } || obstacles.any { it.overlaps(rect) } || placed.any { it.overlaps(rect.inflate(4f * dp)) }) continue
                chosen = rect
                chosenBelow = below
                break@placement
            }
        }
        if (chosen == null) continue
        placed.add(chosen)
        val leader = chosenBelow || kotlin.math.abs(chosen.center.x - sx) > 3f * dp
        out.add(
            PlacedRoofMarker(
                anchor = a, tipX = sx, tipY = sy, pillRect = chosen,
                textTopLeft = Offset(chosen.left + padH, chosen.top + padV),
                layout = layout, selected = selected, leader = leader, below = chosenBelow,
            ),
        )
    }
    return out
}

fun DrawScope.drawRoofMarkers(plan: List<PlacedRoofMarker>, palette: MapPalette) {
    val dp = 1.dp.toPx()
    val corner = CornerRadius(8f * dp, 8f * dp)
    for (m in plan.sortedBy { if (it.selected) 1 else 0 }) {
        val tip = Offset(m.tipX, m.tipY)
        val pill = m.pillRect
        val lineColor = if (m.selected) palette.selectEdge else palette.label
        if (m.leader) {
            val anchorX = m.tipX.coerceIn(pill.left + 10f * dp, pill.right - 10f * dp)
            val anchorY = if (m.below) pill.top else pill.bottom
            val end = Offset(anchorX, anchorY)
            drawLine(Color.White.copy(alpha = .9f), tip, end, strokeWidth = 4f * dp, cap = StrokeCap.Round)
            drawLine(lineColor, tip, end, strokeWidth = 1.6f * dp, cap = StrokeCap.Round)
        } else {
            val end = Offset(m.tipX, pill.bottom)
            drawLine(Color.White.copy(alpha = .9f), tip, end, strokeWidth = 4f * dp, cap = StrokeCap.Round)
            drawLine(lineColor, tip, end, strokeWidth = 1.6f * dp, cap = StrokeCap.Round)
        }
        // 指针尖端：白边圆点压住引线末端，尖端中心即锚点
        val r = (if (m.selected) 6.5f else 5f) * dp
        drawCircle(Color.White, radius = r + 2.2f * dp, center = tip)
        drawCircle(if (m.selected) palette.selectEdge else lineColor, radius = r, center = tip)
        // 胶囊：选中项半透明，避免整块实色压住底图
        drawRoundRect(
            color = if (m.selected) palette.selectEdge.copy(alpha = SELECTED_PILL_ALPHA) else palette.land.copy(alpha = .94f),
            topLeft = pill.topLeft, size = Size(pill.width, pill.height), cornerRadius = corner,
        )
        if (!m.selected) {
            drawRoundRect(
                color = palette.buildingEdge, topLeft = pill.topLeft, size = Size(pill.width, pill.height),
                cornerRadius = corner, style = Stroke(1f * dp),
            )
        }
        drawText(m.layout, topLeft = m.textTopLeft)
    }
}

/** 屋顶锚点标记命中：已绘出的楼名胶囊内或指针尖端 22dp 内；只认本帧实际画出的标记。 */
fun hitRoofMarker(plan: List<PlacedRoofMarker>, tap: Offset, tipRadiusPx: Float, padPx: Float = 0f): RoofAnchor? {
    // 先认实际楼名，再取离触点最近的尖端，避免相邻楼的扩展触控范围抢走点击。
    plan.firstOrNull { it.pillRect.inflate(padPx).contains(tap) }?.let { return it.anchor }
    var best = tipRadiusPx * tipRadiusPx
    var hit: RoofAnchor? = null
    for (m in plan) {
        val dx = m.tipX - tap.x
        val dy = m.tipY - tap.y
        val distance = dx * dx + dy * dy
        if (distance <= best && (hit == null || distance < best)) {
            best = distance
            hit = m.anchor
        }
    }
    return hit
}
