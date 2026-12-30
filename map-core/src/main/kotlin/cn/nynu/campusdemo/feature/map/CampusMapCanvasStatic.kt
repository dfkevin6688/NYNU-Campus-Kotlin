package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.round

/**
 * 相机落在静态底图缓存之外时的整校区简化底图兜底（只画在缺块下方，避免露出大片单色）。
 * 静态底图已完全覆盖视口时无需调用。
 */
fun DrawScope.drawCoarseStaticBase(coarse: CoarseBaseImage, cam: MapCamera, w: Float, h: Float) {
    val dst = coarseBaseDstRect(cam, coarse.bounds, w, h)
    val dw = round(dst.width).toInt()
    val dh = round(dst.height).toInt()
    if (dw <= 0 || dh <= 0) return
    drawImage(
        image = coarse.image,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(coarse.bitmap.width, coarse.bitmap.height),
        dstOffset = IntOffset(round(dst.x).toInt(), round(dst.y).toInt()),
        dstSize = IntSize(dw, dh),
        filterQuality = FilterQuality.Low,
    )
}

/**
 * 以当前相机变换绘制已缓存的静态底图：缩放比例 = 当前 scale / 缓存 scale，平移按相机中心
 * 在屏幕上的投影差。手势中每帧只做一次位图绘制，不再逐帧重画地面/道路/楼体路径。
 */
fun DrawScope.drawStaticBaseImage(base: StaticBaseImage, cam: MapCamera, w: Float, h: Float) {
    val dst = staticBaseDstRect(cam, base.cam, base.bitmapW, base.bitmapH, w, h)
    val dw = round(dst.width).toInt()
    val dh = round(dst.height).toInt()
    if (dw <= 0 || dh <= 0) return
    val ratio = if (base.cam.scale > 0f) cam.scale / base.cam.scale else 1f
    val quality = if (abs(ratio - 1f) < 0.002f) FilterQuality.None else FilterQuality.Low
    drawImage(
        image = base.image,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(base.bitmapW, base.bitmapH),
        dstOffset = IntOffset(round(dst.x).toInt(), round(dst.y).toInt()),
        dstSize = IntSize(dw, dh),
        filterQuality = quality,
    )
}

/**
 * 2.5D 动态层：选中楼栋高亮、楼名标签、公共点位与点位文字。始终使用当前相机与当前 UI 状态
 * 在静态底图之上实时绘制，与点选命中共用同一套相机/布局计算（planPointMarkers 等）。
 */
fun DrawScope.drawOutdoorDynamic(
    cache: OutdoorRenderCache,
    outdoor: OutdoorMap,
    selectedBuildingId: Int,
    cam: MapCamera,
    palette: MapPalette,
    painter: MapLabelPainter,
    points: List<PublicPoint> = emptyList(),
    pointIcons: PointIconStore? = null,
    selectedPointId: Int = 0,
    highlightedPointIds: Set<Int> = emptySet(),
    avoidTop: Float = 0f,
    avoidBottom: Float = 0f,
    obstacles: List<Rect> = emptyList(),
    lodActive: Boolean = false,
    residentialBuildingIds: Set<Int> = emptySet(),
) {
    val w = size.width
    val h = size.height
    val dp = 1.dp.toPx()
    // 选中楼栋高亮：静态底图只保留普通配色，高亮按当前选中状态实时叠加。
    if (selectedBuildingId != 0) {
        val index = outdoor.buildings.indexOfFirst { it.id == selectedBuildingId }
        if (index >= 0 && index < cache.wallPaths.size && index < cache.roofPaths.size) {
            withTransform({
                translate(w / 2f, h / 2f)
                scale(cam.scale, -cam.scale, pivot = Offset.Zero)
                translate(-cam.cx, -cam.cy)
            }) {
                val strokeScale = 2.0.pow(round(log2(cam.scale.toDouble()) * 4.0) / 4.0).toFloat()
                val hair = dp / strokeScale
                if (!cache.wallPaths[index].isEmpty) drawPath(cache.wallPaths[index], palette.selectSide)
                drawPath(cache.roofPaths[index], palette.selectFill)
                drawPath(
                    cache.roofPaths[index], palette.selectEdge,
                    style = Stroke(2.2f * hair, join = androidx.compose.ui.graphics.StrokeJoin.Round),
                )
            }
        }
    }
    // P7-14：2.5D 动态层尾段（公共点/建筑标签/选中楼名置顶）抽到 CampusMapCanvasStatic.kt 的共享实现。
    drawDynamicMapOverlay(
        cache, outdoor, selectedBuildingId, cam, palette, painter, points, pointIcons,
        selectedPointId, highlightedPointIds, avoidTop, avoidBottom, obstacles, lodActive,
        residentialBuildingIds,
    )
}

/**
 * P7-14 共享 2.5D 动态层尾段：公共点与建筑标签、选中楼名置顶绘制。
 * 供 [drawOutdoorScene]（Outdoor 文件）与 [drawOutdoorDynamic] 共用；参数与绘制顺序与抽取前逐项一致。
 */
internal fun DrawScope.drawDynamicMapOverlay(
    cache: OutdoorRenderCache,
    outdoor: OutdoorMap,
    selectedBuildingId: Int,
    cam: MapCamera,
    palette: MapPalette,
    painter: MapLabelPainter,
    points: List<PublicPoint>,
    pointIcons: PointIconStore?,
    selectedPointId: Int,
    highlightedPointIds: Set<Int>,
    avoidTop: Float,
    avoidBottom: Float,
    obstacles: List<Rect>,
    lodActive: Boolean,
    residentialBuildingIds: Set<Int>,
) {
    val w = size.width
    val h = size.height
    val pointPlan = planPointMarkers(
        points, pointIcons, rasterMode = false, georef = null, cam = cam, w = w, h = h,
        palette = palette, painter = painter, selectedPointId = selectedPointId,
        highlightedIds = highlightedPointIds, avoidTop = avoidTop, avoidBottom = avoidBottom, obstacles = obstacles,
    )
    val reserved = vectorLabelReservations(obstacles, pointPlan)
    val selectedLayout = drawVectorLabels(
        cache.labels, outdoor, selectedBuildingId, cam, palette, painter, w, h,
        avoidTop, avoidBottom, reserved, lodActive, residentialBuildingIds,
    )
    drawPointMarkers(pointPlan, palette)
    // 选中楼名最后画，保证不被其他标签/点位盖住
    selectedLayout?.let { (layout, topLeft) -> drawText(layout, topLeft = topLeft) }
}
