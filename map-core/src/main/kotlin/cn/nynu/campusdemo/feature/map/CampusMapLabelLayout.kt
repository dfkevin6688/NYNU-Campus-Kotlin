package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ln

/** 建筑标签规划视口相对实际视口四周扩展的比例（每边各扩展视口尺寸的 30%）。 */
const val LABEL_PLAN_MARGIN = 0.30f
/** 布局缓存覆盖范围相对规划视口再外扩的比例，用于同比例尺平移时复用布局。 */
const val LABEL_CACHE_PAD = 0.35f
/** 视口接近缓存区域边界前提前增量补充新标签的触发带比例。 */
const val LABEL_EXTEND_TRIGGER = 0.12f
/** 缩放比例变化超过该对数容差才重建布局（同一比例尺平移完全复用布局）。 */
const val LABEL_SCALE_TOLERANCE = 0.025f

private const val RANK_ENTER_RATIO = 0.93f
private const val RANK_EXIT_RATIO = 1.07f
private const val MODE_VECTOR = 0
private const val MODE_RASTER = 1

/**
 * 建筑标签规划区域（相机米制坐标，与 MapBounds 一致）：实际视口四周各扩展 [margin] 倍视口尺寸，
 * 用来提前计算即将进入屏幕的建筑名称，避免建筑尚在屏幕内而标签因未进入规划范围提前消失。
 */
fun labelPlanningBounds(cam: MapCamera, w: Float, h: Float, margin: Float = LABEL_PLAN_MARGIN): MapBounds {
    val s = cam.scale.coerceAtLeast(1e-4f)
    val halfW = w * (0.5f + margin.coerceAtLeast(0f)) / s
    val halfH = h * (0.5f + margin.coerceAtLeast(0f)) / s
    return MapBounds(cam.cx - halfW, cam.cy - halfH, cam.cx + halfW, cam.cy + halfH)
}

/** 布局缓存覆盖范围：在规划区域外再预留一段平移缓冲，避免每帧重新规划。 */
fun labelCoverageBounds(
    planning: MapBounds,
    cam: MapCamera,
    w: Float,
    h: Float,
    pad: Float = LABEL_CACHE_PAD,
): MapBounds {
    val s = cam.scale.coerceAtLeast(1e-4f)
    return planning.expand(pad.coerceAtLeast(0f) * w / s, pad.coerceAtLeast(0f) * h / s)
}

/** 提前触发增量补充的“安全内框”：规划区域逼近缓存边界（进入 trigger 带）即补充新标签。 */
fun labelTriggerBounds(
    coverage: MapBounds,
    cam: MapCamera,
    w: Float,
    h: Float,
    trigger: Float = LABEL_EXTEND_TRIGGER,
): MapBounds {
    val s = cam.scale.coerceAtLeast(1e-4f)
    return coverage.expand(-trigger.coerceAtLeast(0f) * w / s, -trigger.coerceAtLeast(0f) * h / s)
}

fun labelBoundsContained(inner: MapBounds, outer: MapBounds): Boolean =
    inner.minX >= outer.minX && inner.maxX <= outer.maxX &&
        inner.minY >= outer.minY && inner.maxY <= outer.maxY

/**
 * 建筑标签显示等级（1=仅重点、2=补充次重点、3=全部）。在临界视野宽度附近加入滞回：
 * 放大到更细一级需要越过 enter 阈值，缩回粗一级需要越过 exit 阈值，避免临界比例尺附近成批闪烁。
 */
fun labelRankLevel(currentLevel: Int, visibleWidth: Float): Int {
    if (currentLevel !in 1..3) {
        return when {
            visibleWidth > 1400f -> 1
            visibleWidth > 760f -> 2
            else -> 3
        }
    }
    if (!visibleWidth.isFinite()) return currentLevel
    var level = currentLevel
    var guard = 0
    while (guard++ < 4) {
        val next = when (level) {
            1 -> if (visibleWidth < 1400f * RANK_ENTER_RATIO) 2 else 1
            2 -> when {
                visibleWidth > 1400f * RANK_EXIT_RATIO -> 1
                visibleWidth < 760f * RANK_ENTER_RATIO -> 3
                else -> 2
            }
            else -> if (visibleWidth > 760f * RANK_EXIT_RATIO) 2 else 3
        }
        if (next == level) return level
        level = next
    }
    return level
}

/** 文字矩形只要与裁剪区域有交集就允许绘制（允许部分文字被屏幕/浮层边界自然裁剪）。 */
fun labelRectVisible(rect: Rect, clip: Rect): Boolean =
    rect.width > 0f && rect.height > 0f && clip.width > 0f && clip.height > 0f &&
        rect.right > clip.left && rect.left < clip.right &&
        rect.bottom > clip.top && rect.top < clip.bottom

/** 单条已布局标签：缓存测量结果、世界锚点与相对锚点的半宽高，绘制时只做相机变换与裁剪。 */
internal class LabelPlanEntry(
    val labelIndex: Int,
    val buildingId: Int,
    val worldX: Float,
    val worldY: Float,
    val layout: TextLayoutResult,
    val halfW: Float,
    val halfH: Float,
    val textOffX: Float,
    val textOffY: Float,
)

internal data class LabelEnv(
    val w: Float,
    val h: Float,
    val fontScale: Float,
    val density: Float,
    val maxRank: Int,
    val lodActive: Boolean,
    val palette: MapPalette,
)

/** 一次标签布局缓存：布局坐标固定于 [refCam] 的屏幕坐标，同比例尺平移时所有标签随相机平移。 */
internal class LabelPlanState(
    val mode: Int,
    val env: LabelEnv,
    val labelsRef: List<MapLabel>,
    val outdoorRef: OutdoorMap?,
    val georefRef: ObliqueGeoref?,
    val extrasRef: Any?,
    val refCam: MapCamera,
    var coverage: MapBounds,
    val entries: MutableList<LabelPlanEntry>,
    /** 布局坐标（refCam 屏幕坐标）下已占用矩形：初始为障碍/公共点/锚点，随后为已放置标签。 */
    val placed: MutableList<Rect>,
    val considered: BooleanArray,
    val spacing: Float,
)

/**
 * 建筑标签布局缓存与增量规划器（2.5D 与 45° 各持一份状态）：
 *  - 同一比例尺下平移：直接复用已有布局与文字测量结果，按相机变换更新锚点屏幕位置，逐帧不做测量/避让；
 *  - 视口接近缓存覆盖范围边界：提前把新进入区域内的建筑名称增量加入布局，只与已占用区域做避让，
 *    既有标签保持不动，新标签不会挤掉已经在显示的名称；
 *  - 显示等级变化（带滞回）、缩放超出容差、主题/尺寸/字体/数据/锚点变化时才整体重建，且同等级下
 *    上一帧仍在显示的标签优先保留。
 */
internal class MapLabelLayoutPlanner {
    private var vectorState: LabelPlanState? = null
    private var rasterState: LabelPlanState? = null
    private var vectorRankLevel = 0
    private var displayed = BooleanArray(0)
    private val frameShown = ArrayList<Int>(64)
    private var lastShown = ArrayList<Int>(32)

    fun rankLevel(visibleWidth: Float): Int {
        vectorRankLevel = labelRankLevel(vectorRankLevel, visibleWidth)
        return vectorRankLevel
    }

    fun beginFrame() {
        frameShown.clear()
    }

    fun markShown(labelIndex: Int) {
        frameShown.add(labelIndex)
    }

    fun finishFrame() {
        for (i in lastShown) {
            if (i in displayed.indices) displayed[i] = false
        }
        lastShown.clear()
        for (i in frameShown) {
            if (i in displayed.indices) {
                displayed[i] = true
                lastShown.add(i)
            }
        }
        frameShown.clear()
    }

    internal fun ensurePlan(
        mode: Int,
        env: LabelEnv,
        cam: MapCamera,
        labelsRef: List<MapLabel>,
        outdoorRef: OutdoorMap?,
        georefRef: ObliqueGeoref?,
        extrasRef: Any?,
        spacing: Float,
        reserved: List<Rect>,
        anchorAt: (Int) -> FloatArray?,
        buildEntry: (Int, Float, Float) -> LabelPlanEntry?,
    ): LabelPlanState {
        if (displayed.size < labelsRef.size) displayed = displayed.copyOf(labelsRef.size)
        val planning = labelPlanningBounds(cam, env.w, env.h)
        val existing = if (mode == MODE_VECTOR) vectorState else rasterState
        if (existing != null && existing.mode == mode && existing.env == env &&
            existing.labelsRef === labelsRef && existing.outdoorRef === outdoorRef &&
            existing.georefRef === georefRef && existing.extrasRef == extrasRef &&
            existing.spacing == spacing && existing.refCam.scale > 0f && cam.scale > 0f &&
            abs(ln(cam.scale / existing.refCam.scale)) <= LABEL_SCALE_TOLERANCE
        ) {
            val inside = labelBoundsContained(planning, existing.coverage)
            val nearEdge = !labelBoundsContained(planning, labelTriggerBounds(existing.coverage, cam, env.w, env.h))
            if (!nearEdge) return existing
            // 同比例尺平移：增量补充新进入覆盖范围的建筑名称，不清空已有布局。
            if (cam.scale == existing.refCam.scale) {
                extendPlan(existing, planning, cam, env.w, env.h, labelsRef, spacing, reserved, anchorAt, buildEntry)
                return existing
            }
            if (inside) return existing
        }
        val rebuilt = rebuildPlan(
            mode, env, cam, labelsRef, outdoorRef, georefRef, extrasRef, spacing, reserved, anchorAt, buildEntry,
        )
        if (mode == MODE_VECTOR) vectorState = rebuilt else rasterState = rebuilt
        return rebuilt
    }

    private class Candidate(val index: Int, val x: Float, val y: Float)

    private fun rebuildPlan(
        mode: Int,
        env: LabelEnv,
        cam: MapCamera,
        labelsRef: List<MapLabel>,
        outdoorRef: OutdoorMap?,
        georefRef: ObliqueGeoref?,
        extrasRef: Any?,
        spacing: Float,
        reserved: List<Rect>,
        anchorAt: (Int) -> FloatArray?,
        buildEntry: (Int, Float, Float) -> LabelPlanEntry?,
    ): LabelPlanState {
        val planning = labelPlanningBounds(cam, env.w, env.h)
        val coverage = labelCoverageBounds(planning, cam, env.w, env.h)
        val placed = ArrayList<Rect>(reserved.size + 32)
        placed.addAll(reserved)
        val entries = ArrayList<LabelPlanEntry>(32)
        val considered = BooleanArray(labelsRef.size)
        val candidates = ArrayList<Candidate>(32)
        for (i in labelsRef.indices) {
            val anchor = anchorAt(i)
            if (anchor == null) {
                considered[i] = true
                continue
            }
            if (anchor[0] < coverage.minX || anchor[0] > coverage.maxX ||
                anchor[1] < coverage.minY || anchor[1] > coverage.maxY
            ) continue
            considered[i] = true
            candidates.add(Candidate(i, anchor[0], anchor[1]))
        }
        // 等级优先；同等级内上一帧已经显示的名称优先保留，其余保持原有列表顺序（rank、面积降序）。
        candidates.sortWith(compareBy(
            { labelsRef[it.index].rank },
            { if (it.index in displayed.indices && displayed[it.index]) 0 else 1 },
            { it.index },
        ))
        for (c in candidates) {
            val entry = buildEntry(c.index, c.x, c.y) ?: continue
            val cx = env.w / 2f + (c.x - cam.cx) * cam.scale
            val cy = env.h / 2f - (c.y - cam.cy) * cam.scale
            val rect = Rect(cx - entry.halfW, cy - entry.halfH, cx + entry.halfW, cy + entry.halfH)
            val padded = rect.inflate(spacing)
            if (placed.any { it.overlaps(padded) }) continue
            placed.add(rect)
            entries.add(entry)
        }
        return LabelPlanState(
            mode, env, labelsRef, outdoorRef, georefRef, extrasRef, cam, coverage,
            entries, placed, considered, spacing,
        )
    }

    private fun extendPlan(
        state: LabelPlanState,
        planning: MapBounds,
        cam: MapCamera,
        w: Float,
        h: Float,
        labelsRef: List<MapLabel>,
        spacing: Float,
        reserved: List<Rect>,
        anchorAt: (Int) -> FloatArray?,
        buildEntry: (Int, Float, Float) -> LabelPlanEntry?,
    ) {
        val desired = labelCoverageBounds(planning, cam, w, h)
        val newCoverage = state.coverage.union(desired)
        if (newCoverage.minX == state.coverage.minX && newCoverage.maxX == state.coverage.maxX &&
            newCoverage.minY == state.coverage.minY && newCoverage.maxY == state.coverage.maxY
        ) return
        val refCam = state.refCam
        val scale = refCam.scale
        // 当前屏幕坐标 → 布局坐标（refCam 屏幕坐标）的平移量（同比例尺）。
        val dx = (cam.cx - refCam.cx) * scale
        val dy = (refCam.cy - cam.cy) * scale
        val reservedLayout = ArrayList<Rect>(reserved.size)
        if (dx != 0f || dy != 0f) {
            for (r in reserved) reservedLayout.add(Rect(r.left + dx, r.top + dy, r.right + dx, r.bottom + dy))
        } else {
            reservedLayout.addAll(reserved)
        }
        val candidates = ArrayList<Candidate>(16)
        for (i in labelsRef.indices) {
            if (state.considered[i]) continue
            val anchor = anchorAt(i)
            if (anchor == null) {
                state.considered[i] = true
                continue
            }
            if (anchor[0] < newCoverage.minX || anchor[0] > newCoverage.maxX ||
                anchor[1] < newCoverage.minY || anchor[1] > newCoverage.maxY
            ) continue
            state.considered[i] = true
            candidates.add(Candidate(i, anchor[0], anchor[1]))
        }
        state.coverage = newCoverage
        if (candidates.isEmpty()) return
        candidates.sortWith(compareBy({ labelsRef[it.index].rank }, { it.index }))
        for (c in candidates) {
            val entry = buildEntry(c.index, c.x, c.y) ?: continue
            val cx = w / 2f + (c.x - refCam.cx) * scale
            val cy = h / 2f - (c.y - refCam.cy) * scale
            val rect = Rect(cx - entry.halfW, cy - entry.halfH, cx + entry.halfW, cy + entry.halfH)
            val padded = rect.inflate(spacing)
            if (state.placed.any { it.overlaps(padded) }) continue
            if (reservedLayout.any { it.overlaps(padded) }) continue
            state.placed.add(rect)
            state.entries.add(entry)
        }
    }
}

private fun overlapsReserved(rect: Rect, reserved: List<Rect>, spacing: Float): Boolean {
    if (reserved.isEmpty()) return false
    val padded = rect.inflate(spacing)
    for (r in reserved) if (r.overlaps(padded)) return true
    return false
}

/**
 * 2.5D 矢量地图的建筑/地名标签绘制（动态实时，不烘焙进静态底图）。
 * 普通标签使用布局缓存与自然裁剪；返回选中楼名（若有），由调用方在公共点之上最后绘制置顶。
 */
fun DrawScope.drawVectorLabels(
    labels: List<MapLabel>,
    outdoor: OutdoorMap,
    selectedBuildingId: Int,
    cam: MapCamera,
    palette: MapPalette,
    painter: MapLabelPainter,
    w: Float,
    h: Float,
    avoidTop: Float,
    avoidBottom: Float,
    reserved: List<Rect>,
    lodActive: Boolean,
    residentialBuildingIds: Set<Int>,
): Pair<TextLayoutResult, Offset>? {
    val planner = painter.labelPlanner
    val maxRank = planner.rankLevel(MapCameraMath.visibleBounds(cam, w, h).width)
    val anchorAt: (Int) -> FloatArray? = { i ->
        val label = labels[i]
        if (label.rank > maxRank) null
        else if (lodActive && label.buildingId != 0 && label.buildingId in residentialBuildingIds &&
            label.rank > 1 && label.buildingId % 3 != 0
        ) null
        else {
            val lift = if (label.buildingId != 0) {
                outdoor.buildingById[label.buildingId]?.let { OutdoorExtrusion.lift(it.height) } ?: 0f
            } else 0f
            floatArrayOf(label.x, label.y + lift)
        }
    }
    val buildEntry: (Int, Float, Float) -> LabelPlanEntry? = { i, wx, wy ->
        val label = labels[i]
        val color = when {
            label.kind == "road" || label.kind == "water" || label.kind == "area" -> palette.labelMuted
            else -> palette.label
        }
        val sizeSp = when {
            label.rank == 1 -> 12.5f
            label.kind == "road" -> 10f
            else -> 11f
        }
        val layout = painter.layout(label.name, color, sizeSp, bold = label.rank == 1)
        LabelPlanEntry(
            i, label.buildingId, wx, wy, layout,
            layout.size.width / 2f, layout.size.height / 2f, 0f, 0f,
        )
    }
    planner.beginFrame()
    val plan = planner.ensurePlan(
        MODE_VECTOR, LabelEnv(w, h, fontScale, density, maxRank, lodActive, palette),
        cam, labels, outdoor, null, residentialBuildingIds, 3f, reserved, anchorAt, buildEntry,
    )
    val clip = Rect(0f, avoidTop, w, h - avoidBottom)
    if (clip.right > clip.left && clip.bottom > clip.top) {
        clipRect(clip.left, clip.top, clip.right, clip.bottom) {
            for (entry in plan.entries) {
                if (entry.buildingId != 0 && entry.buildingId == selectedBuildingId) continue
                val cx = MapCameraMath.screenX(entry.worldX, cam, w)
                val cy = MapCameraMath.screenY(entry.worldY, cam, h)
                if (cx + entry.halfW <= clip.left || cx - entry.halfW >= clip.right ||
                    cy + entry.halfH <= clip.top || cy - entry.halfH >= clip.bottom
                ) continue
                val rect = Rect(cx - entry.halfW, cy - entry.halfH, cx + entry.halfW, cy + entry.halfH)
                if (!labelRectVisible(rect, clip)) continue
                if (overlapsReserved(rect, reserved, 3f)) continue
                drawText(entry.layout, topLeft = Offset(rect.left + entry.textOffX, rect.top + entry.textOffY))
                planner.markShown(entry.labelIndex)
            }
        }
    }
    planner.finishFrame()
    // 选中楼名：不参与避让、最后绘制；不再因文字矩形未完全在屏幕内而提前隐藏，越界部分自然裁剪。
    if (selectedBuildingId != 0) {
        val label = labels.firstOrNull { it.buildingId != 0 && it.buildingId == selectedBuildingId }
        if (label != null) {
            val lift = outdoor.buildingById[label.buildingId]?.let { OutdoorExtrusion.lift(it.height) } ?: 0f
            val sx = MapCameraMath.screenX(label.x, cam, w)
            val sy = MapCameraMath.screenY(label.y + lift, cam, h)
            if (sx > -w * 0.5f && sx < w * 1.5f && sy > -h * 0.5f && sy < h * 1.5f) {
                val sizeSp = when {
                    label.rank == 1 -> 12.5f
                    label.kind == "road" -> 10f
                    else -> 11f
                }
                val layout = painter.layout(label.name, palette.selectEdge, sizeSp, bold = true)
                val rect = Rect(
                    sx - layout.size.width / 2f, sy - layout.size.height / 2f,
                    sx + layout.size.width / 2f, sy + layout.size.height / 2f,
                )
                if (labelRectVisible(rect, Rect(0f, 0f, w, h))) {
                    return layout to Offset(rect.left, rect.top)
                }
            }
        }
    }
    return null
}

/**
 * 45° 实景底图的建筑/地名标签绘制（动态实时）。普通标签带圆角浅底胶囊并使用布局缓存与自然裁剪；
 * 返回选中楼名的文字布局与书写起点，由调用方绘制选中胶囊置顶。
 */
fun DrawScope.drawRasterLabels(
    labels: List<MapLabel>,
    georef: ObliqueGeoref,
    anchorIds: Set<Int>,
    selectedBuildingId: Int,
    cam: MapCamera,
    palette: MapPalette,
    painter: MapLabelPainter,
    w: Float,
    h: Float,
    avoidTop: Float,
    avoidBottom: Float,
    reserved: List<Rect>,
): Pair<TextLayoutResult, Offset>? {
    val planner = painter.labelPlanner
    val padH = 6.dp.toPx()
    val padV = 3.dp.toPx()
    val corner = CornerRadius(7.dp.toPx(), 7.dp.toPx())
    val maxRank = 1
    val anchorAt: (Int) -> FloatArray? = { i ->
        val label = labels[i]
        if (label.buildingId != 0 && label.buildingId in anchorIds) null
        else if (label.rank > maxRank) null
        else georef.toRasterMeters(label.x, label.y)
    }
    val buildEntry: (Int, Float, Float) -> LabelPlanEntry? = { i, wx, wy ->
        val label = labels[i]
        val ink = when {
            label.kind == "road" || label.kind == "water" || label.kind == "area" -> palette.labelMuted
            else -> palette.label
        }
        val sizeSp = when {
            label.rank == 1 -> 12.5f
            label.kind == "road" -> 10f
            else -> 11f
        }
        val layout = painter.layout(label.name, ink, sizeSp, bold = label.rank == 1)
        LabelPlanEntry(
            i, label.buildingId, wx, wy, layout,
            layout.size.width / 2f + padH, layout.size.height / 2f + padV, padH, padV,
        )
    }
    planner.beginFrame()
    val plan = planner.ensurePlan(
        MODE_RASTER, LabelEnv(w, h, fontScale, density, maxRank, false, palette),
        cam, labels, null, georef, anchorIds, 2f, reserved, anchorAt, buildEntry,
    )
    val clip = Rect(0f, avoidTop, w, h - avoidBottom)
    if (clip.right > clip.left && clip.bottom > clip.top) {
        clipRect(clip.left, clip.top, clip.right, clip.bottom) {
            for (entry in plan.entries) {
                if (entry.buildingId != 0 && entry.buildingId == selectedBuildingId) continue
                val cx = MapCameraMath.screenX(entry.worldX, cam, w)
                val cy = MapCameraMath.screenY(entry.worldY, cam, h)
                if (cx + entry.halfW <= clip.left || cx - entry.halfW >= clip.right ||
                    cy + entry.halfH <= clip.top || cy - entry.halfH >= clip.bottom
                ) continue
                val rect = Rect(cx - entry.halfW, cy - entry.halfH, cx + entry.halfW, cy + entry.halfH)
                if (!labelRectVisible(rect, clip)) continue
                if (overlapsReserved(rect, reserved, 2f)) continue
                drawRoundRect(
                    color = palette.land.copy(alpha = .82f),
                    topLeft = rect.topLeft,
                    size = Size(rect.width, rect.height),
                    cornerRadius = corner,
                )
                drawText(entry.layout, topLeft = Offset(rect.left + entry.textOffX, rect.top + entry.textOffY))
                planner.markShown(entry.labelIndex)
            }
        }
    }
    planner.finishFrame()
    // 选中楼名（非屋顶锚点楼栋）：白字深底胶囊，由调用方在公共点/锚点之上绘制。
    if (selectedBuildingId != 0 && selectedBuildingId !in anchorIds) {
        val label = labels.firstOrNull { it.buildingId != 0 && it.buildingId == selectedBuildingId }
        if (label != null) {
            val p = georef.toRasterMeters(label.x, label.y)
            val sx = MapCameraMath.screenX(p[0], cam, w)
            val sy = MapCameraMath.screenY(p[1], cam, h)
            if (sx > -w * 0.5f && sx < w * 1.5f && sy > -h * 0.5f && sy < h * 1.5f) {
                val layout = painter.layout(label.name, Color.White, 13f, bold = true)
                val rect = Rect(
                    sx - layout.size.width / 2f, sy - layout.size.height / 2f,
                    sx + layout.size.width / 2f, sy + layout.size.height / 2f,
                )
                val pill = Rect(rect.left - padH, rect.top - padV, rect.right + padH, rect.bottom + padV)
                if (labelRectVisible(pill, Rect(0f, avoidTop, w, h - avoidBottom))) {
                    return layout to Offset(pill.left + padH, pill.top + padV)
                }
            }
        }
    }
    return null
}
