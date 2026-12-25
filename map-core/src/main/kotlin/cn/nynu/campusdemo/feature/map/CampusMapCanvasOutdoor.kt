package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.graphics.drawscope.clipRect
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
import kotlin.math.pow


fun DrawScope.drawOutdoorScene(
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
    drawRect(palette.land)
    val dp = 1.dp.toPx()
    val visible = MapCameraMath.visibleBounds(cam, w, h)
    val maxRank = when {
        visible.width > 1400f -> 1
        visible.width > 760f -> 2
        else -> 3
    }
    withTransform({
        translate(w / 2f, h / 2f)
        scale(cam.scale, -cam.scale, pivot = Offset.Zero)
        translate(-cam.cx, -cam.cy)
    }) {
        // Quantize the stroke-width reference scale into quarter-octave steps: stroke widths
        // stay visually constant (±9%) while zooming, but no longer change every frame, which
        // keeps Skia stroke geometry reusable during pinch zoom.
        val strokeScale = 2.0.pow(kotlin.math.round(kotlin.math.log2(cam.scale.toDouble()) * 4.0) / 4.0).toFloat()
        val hair = dp / strokeScale
        if (!cache.pavingPath.isEmpty) drawPath(cache.pavingPath, palette.paving)
        if (!cache.parkingPath.isEmpty) drawPath(cache.parkingPath, palette.parking)
        if (!cache.greenPath.isEmpty) drawPath(cache.greenPath, palette.green)
        if (!cache.sportPath.isEmpty) drawPath(cache.sportPath, palette.sport)
        if (!cache.waterPath.isEmpty) drawPath(cache.waterPath, palette.water)
        cache.roadWide?.let {
            drawPath(it, palette.roadEdge, style = Stroke(9f * hair, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(it, palette.road, style = Stroke(7f * hair, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        cache.roadNormal?.let {
            drawPath(it, palette.roadEdge, style = Stroke(4.6f * hair, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(it, palette.road, style = Stroke(3.2f * hair, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        // 2.5D：先铺地面阴影，再由北向南画侧墙与顶面。
        // 住宅片区低细节：省略侧墙挤出绘制，但保留阴影与屋顶描边，保证轮廓完整、整体明暗不突变。
        val simplifiedIds = if (lodActive) residentialBuildingIds else emptySet()
        for (i in cache.extrudeBounds.indices) {
            if (!cache.extrudeBounds[i].intersects(visible)) continue
            drawPath(cache.shadowPaths[i], palette.buildingShadow)
        }
        for (index in cache.buildingOrder) {
            if (!cache.extrudeBounds[index].intersects(visible)) continue
            val building = outdoor.buildings[index]
            val selected = selectedBuildingId != 0 && building.id == selectedBuildingId
            val simplified = building.id in simplifiedIds && !selected
            if (!simplified && !cache.wallPaths[index].isEmpty) {
                drawPath(cache.wallPaths[index], if (selected) palette.selectSide else palette.buildingSide)
            }
            drawPath(cache.roofPaths[index], if (selected) palette.selectFill else palette.building)
            drawPath(
                cache.roofPaths[index],
                if (selected) palette.selectEdge else palette.buildingEdge,
                style = Stroke((if (selected) 2.2f else 0.9f) * hair, join = StrokeJoin.Round),
            )
        }
    }

    // 官方公共点图标 + 文字在屏幕坐标绘制，不随画布翻转；建筑标签由布局缓存动态绘制（不烘焙进静态底图），
    // 规划范围向视口四周扩展 30%，文字部分越界允许自然裁剪，选中楼名最后绘制置顶。
    val pointPlan = planPointMarkers(
        points, pointIcons, rasterMode = false, georef = null, cam = cam, w = w, h = h,
        palette = palette, painter = painter, selectedPointId = selectedPointId,
        highlightedIds = highlightedPointIds, avoidTop = avoidTop, avoidBottom = avoidBottom, obstacles = obstacles,
    )
    val reserved = ArrayList<Rect>(obstacles.size + pointPlan.size * 2)
    reserved.addAll(obstacles)
    for (point in pointPlan) {
        reserved.add(point.iconRect)
        point.pillRect?.let(reserved::add)
    }
    val selectedLayout = drawVectorLabels(
        cache.labels, outdoor, selectedBuildingId, cam, palette, painter, w, h,
        avoidTop, avoidBottom, reserved, lodActive, residentialBuildingIds,
    )
    drawPointMarkers(pointPlan, palette)
    // 选中楼名最后画，保证不被其他标签/点位盖住
    selectedLayout?.let { (layout, topLeft) -> drawText(layout, topLeft = topLeft) }
}

/**
 * 45° 斜视底图（固定视角）场景：瓦片底图 + 校准后的地名标签 + 五栋重点楼屋顶锚点标记。
 * 屋顶锚点只负责显示：指针尖端落在屋面内部，名称胶囊可横向避让并用引线连回尖端；
 * 被避让掉/移出屏幕的标记不在 plan 中，也不会参与命中。
 */
fun DrawScope.drawRasterScene(
    loader: ObliqueTileLoader,
    georef: ObliqueGeoref,
    outdoor: OutdoorMap,
    labels: List<MapLabel>,
    selectedBuildingId: Int,
    cam: MapCamera,
    palette: MapPalette,
    painter: MapLabelPainter,
    points: List<PublicPoint> = emptyList(),
    pointIcons: PointIconStore? = null,
    roofs: List<RoofAnchor> = emptyList(),
    selectedPointId: Int = 0,
    highlightedPointIds: Set<Int> = emptySet(),
    avoidTop: Float = 0f,
    avoidBottom: Float = 0f,
    obstacles: List<Rect> = emptyList(),
    lodRegionRaster: MapBounds? = null,
    lodActive: Boolean = false,
) {
    val w = size.width
    val h = size.height
    // 用底图边缘的浅暖灰衔接瓦片外区域，避免总览上下出现冷灰色断层。
    val backdrop = Color(0xFFECEBE8)
    drawRect(backdrop)
    val plan = loader.plan(cam, w, h)
    if (plan != null) {
        // 帧级稳定快照：整帧只读取这一份引用，绘制途中即便后台解码触发 LRU 淘汰也不会半屏缺块；
        // 同时把当前视口计划（及祖先链/上一视口）设为淘汰保护集合，新层级解码不会挤掉回落瓦片。
        val snapshot = loader.frameSnapshot(plan)
        val half = ObliqueGeoref.MERCATOR_HALF_WORLD
        val originX = loader.rasterOriginX
        val originY = loader.rasterOriginY
        fun screenRect(key: ObliqueTileKey): IntArray {
            val tileWorld = 2.0 * half / (1L shl key.z)
            val left = (-half + key.x * tileWorld - originX).toFloat()
            val top = (half - key.y * tileWorld - originY).toFloat()
            val x0 = kotlin.math.round(w / 2f + (left - cam.cx) * cam.scale).toInt()
            val y0 = kotlin.math.round(h / 2f - (top - cam.cy) * cam.scale).toInt()
            val x1 = kotlin.math.round(w / 2f + (left + tileWorld.toFloat() - cam.cx) * cam.scale).toInt()
            val y1 = kotlin.math.round(h / 2f - (top - tileWorld.toFloat() - cam.cy) * cam.scale).toInt()
            return intArrayOf(x0, y0, x1, y1)
        }
        fun drawTile(bmp: ImageBitmap, rect: IntArray) {
            val tw = rect[2] - rect[0]
            val th = rect[3] - rect[1]
            if (tw > 0 && th > 0) drawImage(bmp, dstOffset = IntOffset(rect[0], rect[1]), dstSize = IntSize(tw, th))
        }
        // Pass 1: fill tiles still decoding with cached tiles from other zoom levels so rapid
        // zoom in/out never flashes bare backdrop:
        //  - lower-zoom ancestors clipped to the missing target tile (zoom in),
        //  - higher-zoom descendants that fall inside the missing target tile (zoom out).
        val suppressed = if (lodActive && lodRegionRaster != null) {
            val set = HashSet<ObliqueTileKey>()
            for (key in plan.keys) {
                if (isObliqueTileWhollyResidential(loader.tileWorldBounds(key), lodRegionRaster)) set.add(key)
            }
            set
        } else emptySet<ObliqueTileKey>()
        val missing = HashSet<ObliqueTileKey>()
        // 住宅区在低细节视角强制走父级回落（即使本机曾缓存过该高精度瓦片也不绘制）；
        // 跨片区边界的瓦片不进入 suppressed，继续保障重点区域清晰度。
        for (key in plan.keys) if (key in suppressed || snapshot.get(key) == null) missing.add(key)
        if (missing.isNotEmpty()) {
            // 先统计哪些缺失目标可由高倍子瓦片补位（与下方子级回落循环同一判定）。
            val descendantCovered = HashSet<ObliqueTileKey>()
            for ((cachedKey, _) in snapshot.entries) {
                if (cachedKey.z <= plan.zoom) continue
                val shift = cachedKey.z - plan.zoom
                if (shift > 6) continue
                val targetKey = ObliqueTileKey(plan.zoom, cachedKey.x shr shift, cachedKey.y shr shift)
                if (targetKey in missing && targetKey !in suppressed) descendantCovered.add(targetKey)
            }
            var uncovered = 0
            for (key in missing) {
                val target = screenRect(key)
                val fallback = snapshot.fallback(key)
                val own = if (key in suppressed) snapshot.get(key) else null
                if (target[2] > target[0] && target[3] > target[1]) {
                    if (fallback != null) {
                        clipRect(target[0].toFloat(), target[1].toFloat(), target[2].toFloat(), target[3].toFloat()) {
                            drawTile(fallback.second, screenRect(fallback.first))
                        }
                    } else if (own != null) {
                        // 既没有父级回落（如 LOD 抑制瓦片的父级尚未解码）但本层瓦片仍在缓存时，
                        // 先画自身瓦片兜底，绝不露出空白底色；父级就绪后下一帧自动切回低细节。
                        drawTile(own, target)
                    }
                }
                if (fallback == null && own == null && key !in descendantCovered) uncovered++
            }
            loader.noteUncovered(uncovered)
            for ((cachedKey, bmp) in snapshot.entries) {
                if (cachedKey.z <= plan.zoom) continue
                val shift = cachedKey.z - plan.zoom
                if (shift > 6) continue
                val targetKey = ObliqueTileKey(plan.zoom, cachedKey.x shr shift, cachedKey.y shr shift)
                if (targetKey !in missing || targetKey in suppressed) continue
                val target = screenRect(targetKey)
                if (target[2] <= target[0] || target[3] <= target[1]) continue
                clipRect(target[0].toFloat(), target[1].toFloat(), target[2].toFloat(), target[3].toFloat()) {
                    drawTile(bmp, screenRect(cachedKey))
                }
            }
        }
        // Pass 2: decoded target tiles on top (住宅低细节区域的整块瓦片跳过，保持父级清晰度统一)。
        for (key in plan.keys) {
            if (key in suppressed) continue
            val bmp = snapshot.get(key) ?: continue
            drawTile(bmp, screenRect(key))
        }
    }
    // 淡化斜图拼接边缘，只处理上下两条窄带，不覆盖文字和路线。
    loader.contentBounds?.let { bounds ->
        val top = MapCameraMath.screenY(bounds.maxY, cam, h)
        val bottom = MapCameraMath.screenY(bounds.minY, cam, h)
        val depth = minOf(40.dp.toPx(), (bottom - top) * .075f)
        if (depth > 0f && top > 0f && top < h) {
            drawRect(Brush.verticalGradient(listOf(backdrop, Color.Transparent), top, top + depth),
                topLeft = Offset(0f, top - 1f), size = Size(w, depth + 1f))
        }
        if (depth > 0f && bottom > 0f && bottom < h) {
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, backdrop), bottom - depth, bottom),
                topLeft = Offset(0f, bottom - depth), size = Size(w, depth + 1f))
        }
    }
    // 屋顶锚点先规划（保证选中楼栋与重点五栋优先占位），底部再按层级画普通标签、公共点、锚点
    val roofPlan = planRoofMarkers(roofs, selectedBuildingId, cam, w, h, painter, palette, avoidTop, avoidBottom, obstacles)
    val anchorIds = roofs.map { it.buildingId }.toSet()
    // 斜视底图自带大量实景细节，标签只叠加主要地标（rank 1）；普通标签使用布局缓存与自然裁剪，
    // 规划范围向视口四周扩展 30%，选中楼名（非屋顶锚点楼栋）返回给下方绘制选中胶囊。
    val pointPlan = planPointMarkers(
        points, pointIcons, rasterMode = true, georef = georef, cam = cam, w = w, h = h,
        palette = palette, painter = painter, selectedPointId = selectedPointId,
        highlightedIds = highlightedPointIds, avoidTop = avoidTop, avoidBottom = avoidBottom, obstacles = obstacles, roofPlan = roofPlan,
    )
    val reserved = ArrayList<Rect>(obstacles.size + roofPlan.size * 2 + pointPlan.size * 2)
    reserved.addAll(obstacles)
    for (point in pointPlan) {
        reserved.add(point.iconRect)
        point.pillRect?.let(reserved::add)
    }
    for (m in roofPlan) {
        reserved.add(m.pillRect)
        reserved.add(Rect(Offset(m.tipX, m.tipY), 8.dp.toPx()))
    }
    val selectedLabel = drawRasterLabels(
        labels, georef, anchorIds, selectedBuildingId, cam, palette, painter, w, h,
        avoidTop, avoidBottom, reserved,
    )
    // 无屋顶锚点的普通选中楼栋：地面中心圆点 + 选中胶囊。胶囊先按圆点避让选址（上/下+引线），
    // 圆点最后画，保证任何缩放下都不会被胶囊挡住。
    if (selectedBuildingId != 0 && selectedBuildingId !in anchorIds) {
        val ob = outdoor.buildingById[selectedBuildingId]
        if (ob != null) {
            val c = georef.toRasterMeters(ob.shape.bounds.centerX, ob.shape.bounds.centerY)
            val dot = Offset(MapCameraMath.screenX(c[0], cam, w), MapCameraMath.screenY(c[1], cam, h))
            val dp = 1.dp.toPx()
            val placement = selectedLabel?.let { layout ->
                placeSelectedLabel(dot, layout.size.width.toFloat(), layout.size.height.toFloat(), w, h, dp, avoidTop, avoidBottom, reserved)
            }
            if (placement != null) {
                val pill = placement.pill
                val end = Offset(
                    dot.x.coerceIn(pill.left + 10f * dp, pill.right - 10f * dp),
                    if (placement.below) pill.top else pill.bottom,
                )
                drawLine(Color.White.copy(alpha = .9f), dot, end, strokeWidth = 4f * dp, cap = StrokeCap.Round)
                drawLine(palette.selectEdge, dot, end, strokeWidth = 1.6f * dp, cap = StrokeCap.Round)
                drawRoundRect(
                    color = palette.selectEdge.copy(alpha = SELECTED_PILL_ALPHA),
                    topLeft = pill.topLeft, size = Size(pill.width, pill.height),
                    cornerRadius = CornerRadius(7f * dp, 7f * dp),
                )
                drawText(selectedLabel, topLeft = placement.textTopLeft)
            }
            val r = 7f * dp
            drawCircle(color = Color.White, radius = r + 2f * dp, center = dot)
            drawCircle(color = palette.selectEdge, radius = r, center = dot)
            drawCircle(color = Color.White, radius = r * 0.4f, center = dot)
        }
    }
    // 公共点按 P1 层级覆盖普通标签（选中点/高亮分类优先），屋顶锚点最后画保证不被遮住
    drawPointMarkers(pointPlan, palette)
    drawRoofMarkers(roofPlan, palette)
}

/** 室内房间分类 → 低饱和底色（教室/智慧教室/实验室/办公/阅览/练习/公共/卫浴/交通分开，克制不鲜艳）。 */
