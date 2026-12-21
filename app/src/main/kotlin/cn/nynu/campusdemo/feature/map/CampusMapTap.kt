package cn.nynu.campusdemo.feature.map

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 实景 / 室内点选优先级（纯逻辑，便于回放与单测）。
 *
 * 室外实景：
 *  1. 已绘出的可点标记（楼名锚点、公共点图标）优先，由界面层先判定，仅使用本帧实际画出的标记；
 *  2. 其次“唯一清晰屋面”：把点击点按楼高反向去抬升（45° 斜图屋顶相对地面轮廓上移约 0.9×楼高）
 *     后落在某栋唯一轮廓内（含 4m 轮廓容差）；
 *  3. 再考虑附近多个合理对象：28m 仅作候选召回参考，从不单凭距离直接选中；
 *  4. 两个及以上对象难以区分时弹候选（≤3 项、含目标、不自动选中），明显空地/无把握时取消选中。
 */
internal const val ROOF_LIFT_FACTOR = 0.9f
internal const val ROOF_HIT_TOLERANCE_M = 4f
internal const val CANDIDATE_RECALL_M = 28f
internal const val AMBIGUITY_MARGIN_M = 16f
internal const val MAX_TAP_CANDIDATES = 3

/** 方案 D 修正屋面默认关闭（2026-12-20 评审：恢复 A 为默认，D 仅保留代码/数据/报告作实验方案）。 */
internal const val USE_D_ROOF_CORRECTIONS_DEFAULT = false
internal const val INDOOR_TOUCH_RADIUS_DP = 8f

internal sealed interface OutdoorTapResolution {
    /** 唯一清晰屋面或唯一命中：直接选中该楼栋。 */
    data class Selected(val building: OutdoorBuilding) : OutdoorTapResolution
    /** 多个合理对象：弹候选让用户选（不自动选中）。 */
    data class Candidates(val buildings: List<OutdoorBuilding>) : OutdoorTapResolution
    /** 明显空地或无足够把握：清除选中，不弹任何候选。 */
    object None : OutdoorTapResolution
}

internal sealed interface IndoorTapResolution {
    data class Selected(val room: IndoorRoom) : IndoorTapResolution
    data class Candidates(val rooms: List<IndoorRoom>) : IndoorTapResolution
    object None : IndoorTapResolution
}

/** 带符号距离（米）：轮廓内为负（到边界距离），轮廓外为正。支持孔洞。 */
internal fun MapShape.signedDistance(x: Float, y: Float): Float {
    var bestSq = Float.MAX_VALUE
    for (poly in polygons) for (ring in poly.rings) {
        val n = ring.size / 2
        if (n < 3) continue
        var j = n - 1
        for (i in 0 until n) {
            val x1 = ring[i * 2]; val y1 = ring[i * 2 + 1]
            val x2 = ring[j * 2]; val y2 = ring[j * 2 + 1]
            val dx = x2 - x1; val dy = y2 - y1
            val len2 = dx * dx + dy * dy
            var t = if (len2 > 0f) ((x - x1) * dx + (y - y1) * dy) / len2 else 0f
            if (t < 0f) t = 0f else if (t > 1f) t = 1f
            val px = x1 + t * dx; val py = y1 + t * dy
            val ddx = x - px; val ddy = y - py
            val d2 = ddx * ddx + ddy * ddy
            if (d2 < bestSq) bestSq = d2
            j = i
        }
    }
    val dist = if (bestSq == Float.MAX_VALUE) Float.MAX_VALUE else sqrt(bestSq)
    return if (contains(x, y)) -dist else dist
}

/**
 * 室外实景（45° 斜图）点选：投影坐标 = 栅格局部米制（x 向东、y 向北，内容中心为原点）。
 * 纯几何规则，不读取任何显示标记；隔离回放（隐藏标签与 POI）直接走此函数。
 */
internal fun resolveOutdoorRasterTap(
    tapX: Float,
    tapY: Float,
    buildings: List<OutdoorBuilding>,
    georef: ObliqueGeoref,
    liftFactor: Float = ROOF_LIFT_FACTOR,
    toleranceM: Float = ROOF_HIT_TOLERANCE_M,
    recallM: Float = CANDIDATE_RECALL_M,
    ambiguityM: Float = AMBIGUITY_MARGIN_M,
    /** 方案 D 白名单修正屋面：楼栋 ID → 栅格局部米制屋面轮廓（直接参与几何命中，不做去抬升）。 */
    correctedRoofs: Map<Int, MapShape> = emptyMap(),
    /** 栅格局部米制 → 地面米（≈cos 纬度）；仅用于修正轮廓的距离换算。 */
    rasterToGround: Float = 1f,
): OutdoorTapResolution {
    class Entry(val building: OutdoorBuilding, val distance: Float)
    val entries = ArrayList<Entry>(buildings.size)
    for (b in buildings) {
        val roof = correctedRoofs[b.id]
        val d = if (roof != null) {
            roof.signedDistance(tapX, tapY) * rasterToGround
        } else {
            val lift = b.height.coerceIn(3f, 120f) * liftFactor
            // 视线上屋顶在屏幕上方，点到的屋顶像素对应地面轮廓时需把点向南（栅格 y 减小）退回去抬升量
            val v = georef.rasterMetersToVector(tapX, tapY - lift)
            b.shape.signedDistance(v[0], v[1])
        }
        entries.add(Entry(b, d))
    }
    entries.sortWith(compareBy({ it.distance }, { it.building.id }))
    val strong = entries.filter { it.distance <= toleranceM }
    val recall = entries.filter { it.distance <= recallM }
    if (strong.size == 1) {
        val hit = strong[0]
        val nearestOther = recall.firstOrNull { it.building.id != hit.building.id }
        if (nearestOther == null || nearestOther.distance > ambiguityM) {
            return OutdoorTapResolution.Selected(hit.building)
        }
        // 屋面边缘 + 另一栋也在可召回范围内：两栋难以区分，列候选（命中楼在前，其余按距离，最多 3 项）
        val list = ArrayList<Entry>(MAX_TAP_CANDIDATES)
        list.add(hit)
        for (e in recall) {
            if (e.building.id != hit.building.id && list.size < MAX_TAP_CANDIDATES) list.add(e)
        }
        return OutdoorTapResolution.Candidates(list.map { it.building })
    }
    if (strong.size >= 2) {
        return OutdoorTapResolution.Candidates(strong.take(MAX_TAP_CANDIDATES).map { it.building })
    }
    // 无清晰屋面：28m 召回范围内至少两栋才列候选；只有一栋时也不按距离强选
    if (recall.size >= 2) {
        return OutdoorTapResolution.Candidates(recall.take(MAX_TAP_CANDIDATES).map { it.building })
    }
    return OutdoorTapResolution.None
}

/** 矢量 2.5D 示意层点选：按挤出后轮廓命中；多个命中给候选；无命中清除。 */
internal fun resolveOutdoorVectorTap(
    tapX: Float,
    tapY: Float,
    buildings: List<OutdoorBuilding>,
): OutdoorTapResolution {
    val hits = buildings.filter { it.containsExtruded(tapX, tapY) }
    if (hits.isEmpty()) return OutdoorTapResolution.None
    if (hits.size == 1) return OutdoorTapResolution.Selected(hits[0])
    val sorted = hits.sortedWith(
        compareBy<OutdoorBuilding>(
            { val b = it.shape.bounds; val dx = tapX - b.centerX; val dy = tapY - b.centerY; dx * dx + dy * dy },
            { it.id },
        ),
    )
    return OutdoorTapResolution.Candidates(sorted.take(MAX_TAP_CANDIDATES))
}

private val STRUCTURAL_ROOM_CATEGORIES = setOf(
    "corridor", "stairs", "elevator", "bathroom", "balcony", "wallst", "fjothers",
)

internal fun IndoorRoom.isStructuralRoom(): Boolean = category in STRUCTURAL_ROOM_CATEGORIES

/**
 * 室内房间点选：不用绘制顺序决定房间。
 * - 点落在多间房内 → 候选（≤3，不自动选中）；
 * - 点落在唯一普通房间 → 直接选中；
 * - 小房间（短边不足 2×触点半径）或点在走廊靠近多间小房间 → 半径内其它房间一起列为候选；
 * - 仅落在走廊等辅助区域 → 选中该辅助区域（当层没有重叠房间时保持原有可用性）；
 * - 无命中 → None（清除选中）。
 */
internal fun resolveIndoorRoomTap(
    tapX: Float,
    tapY: Float,
    floor: IndoorFloor,
    touchRadiusMeters: Float = 0f,
): IndoorTapResolution {
    val pickable = floor.rooms.filter { it.id != 0 && it.name.isNotBlank() }
    val containing = pickable.filter { it.shape.contains(tapX, tapY) }
    val meaningful = containing.filter { !it.isStructuralRoom() }
    val chosen = if (meaningful.isNotEmpty()) meaningful else containing
    if (chosen.size >= 2) {
        val ordered = chosen.sortedWith(
            compareBy<IndoorRoom>({ it.shape.bounds.width * it.shape.bounds.height }, { it.id }),
        )
        return IndoorTapResolution.Candidates(ordered.take(MAX_TAP_CANDIDATES))
    }
    if (chosen.size == 1) {
        val room = chosen[0]
        if (touchRadiusMeters > 0f) {
            val b = room.shape.bounds
            val tiny = min(b.width, b.height) < 2f * touchRadiusMeters
            if (tiny) {
                val near = pickable.filter { other ->
                    other.id != room.id &&
                        (!other.isStructuralRoom() || room.isStructuralRoom()) &&
                        other.shape.signedDistance(tapX, tapY) <= touchRadiusMeters
                }.sortedWith(compareBy({ it.shape.signedDistance(tapX, tapY) }, { it.id }))
                if (near.isNotEmpty()) {
                    val list = ArrayList<IndoorRoom>(MAX_TAP_CANDIDATES)
                    list.add(room)
                    for (o in near) if (list.size < MAX_TAP_CANDIDATES) list.add(o)
                    return IndoorTapResolution.Candidates(list)
                }
            }
        }
        return IndoorTapResolution.Selected(room)
    }
    if (touchRadiusMeters > 0f) {
        val meaningfulNear = pickable.filter {
            !it.isStructuralRoom() && it.shape.signedDistance(tapX, tapY) <= touchRadiusMeters
        }.sortedWith(compareBy({ it.shape.signedDistance(tapX, tapY) }, { it.id }))
        val near = meaningfulNear.ifEmpty {
            pickable.filter { it.shape.signedDistance(tapX, tapY) <= touchRadiusMeters }
                .sortedWith(compareBy({ it.shape.signedDistance(tapX, tapY) }, { it.id }))
        }
        if (near.size >= 2) return IndoorTapResolution.Candidates(near.take(MAX_TAP_CANDIDATES))
    }
    return IndoorTapResolution.None
}

/** 候选条目：室外楼栋候选与室内房间候选共用；逐项读区域、楼名（室内再读楼层、房号）。 */
internal enum class TapCandidateKind { BUILDING, ROOM }

internal data class MapTapCandidate(
    val kind: TapCandidateKind,
    val key: String,
    val buildingId: Int,
    val buildingPkg: Int,
    val zoneName: String,
    val buildingName: String,
    val floorLabel: String? = null,
    val roomId: Int = 0,
    val roomName: String? = null,
    val roomType: String? = null,
) {
    val spokenText: String
        get() = when (kind) {
            TapCandidateKind.BUILDING -> listOf(zoneName, buildingName).filter { it.isNotBlank() }.joinToString(" · ")
            TapCandidateKind.ROOM -> listOf(zoneName, buildingName, floorLabel.orEmpty(), roomName.orEmpty())
                .filter { it.isNotBlank() }.joinToString(" · ")
        }
}

internal fun candidateTitle(count: Int): String = "找到 $count 个可能的位置，请选择"
