package cn.nynu.campusdemo.feature.map

import kotlin.math.max
import kotlin.math.min

/**
 * 区域级细节分层（LOD）：
 *  - 通过真实 GIS 建筑名称/分类与多边形边界识别「专家公寓」住宅片区（春兰苑、秋菊苑、腊梅苑、
 *    教职工活动中心及片区内 1–9 号楼）；明确排除生活一区/二区（学生生活区）与学生公寓。
 *  - 不按统一 Y 坐标裁剪，也不删除/改写任何原始地图数据或真实坐标。
 *  - 仅作为绘制/瓦片加载细节等级与默认取景权重依据；搜索、定位、导航、路网与选中坐标完全不变。
 */
data class MapLodRegion(
    val bounds: MapBounds,
    val buildingIds: Set<Int>,
    val buildingCount: Int,
)

private val EXPERT_PREFIXES = listOf("春兰苑", "秋菊苑", "腊梅苑")
private val NUMBERED_FAMILY = Regex("^[1-9]号楼$")

/** 专家公寓片区内的家属住宅楼：按名称/分类识别，生活一区/二区与学生公寓绝不计入。 */
fun isExpertApartmentBuilding(building: OutdoorBuilding): Boolean {
    val name = building.name.trim()
    if (name.isEmpty()) return false
    if (name.startsWith("生活一区") || name.startsWith("生活二区")) return false
    if (EXPERT_PREFIXES.any { name.startsWith(it) }) return true
    if (name == "教职工活动中心") return true
    return building.category == "families_house" && NUMBERED_FAMILY.matches(name)
}

/** 从真实 outdoor 数据计算专家公寓片区边界（建筑多边形外包框并集）与楼栋 ID 集合。 */
fun expertApartmentRegion(outdoor: OutdoorMap): MapLodRegion {
    var bounds = MapBounds.EMPTY
    val ids = HashSet<Int>()
    for (b in outdoor.buildings) {
        if (!isExpertApartmentBuilding(b)) continue
        ids.add(b.id)
        bounds = bounds.union(b.shape.bounds)
    }
    return MapLodRegion(bounds, ids, ids.size)
}

/**
 * 默认取景：在保留教学区/生活区/图书馆/体育场等常用区域的前提下，减少最南侧住宅尾部对默认
 * 视野的占用（仅裁掉片区南端约 45% 高度；全校完整范围仍可通过缩小/拖动查看，minScale 不变）。
 */
fun defaultCampusFramingBounds(outdoor: OutdoorMap, region: MapLodRegion): MapBounds {
    if (!region.bounds.isValid || region.buildingCount == 0) return outdoor.bounds
    val cutoff = region.bounds.minY + region.bounds.height * 0.55f
    var union = MapBounds.EMPTY
    for (b in outdoor.buildings) {
        if (b.shape.bounds.maxY < cutoff) continue
        union = union.union(b.shape.bounds)
    }
    return if (union.isValid && union.width > 0f && union.height > 0f) union else outdoor.bounds
}

/** 默认取景/斜视投影所用楼栋集合：分区时保留该区全部楼栋；全校时排除最南侧住宅尾部。 */
fun defaultFramingBuildings(outdoor: OutdoorMap, region: MapLodRegion, zone: String): List<OutdoorBuilding> {
    val cutoff = region.bounds.minY + region.bounds.height * 0.55f
    val filtered = outdoor.buildings.filter {
        (zone == "all" || it.zone == zone) && (zone != "all" || it.shape.bounds.maxY >= cutoff)
    }
    return filtered.ifEmpty { outdoor.buildings.filter { zone == "all" || it.zone == zone } }
}

/** 当前相机是否仍处于"低细节"全景/常规浏览（视口过宽或覆盖片区较小）。 */
fun residentialLodActive(
    cam: MapCamera,
    viewW: Float,
    viewH: Float,
    regionBounds: MapBounds,
    forceDetail: Boolean = false,
): Boolean {
    if (forceDetail || cam.scale <= 0f || viewW <= 1f || viewH <= 1f) return false
    if (!regionBounds.isValid) return false
    val visible = MapCameraMath.visibleBounds(cam, viewW, viewH)
    if (!visible.intersects(regionBounds)) return false
    val viewWorldW = viewW / cam.scale
    if (viewWorldW <= regionBounds.width * 1.15f) return false
    val ix = (min(visible.maxX, regionBounds.maxX) - max(visible.minX, regionBounds.minX)).coerceAtLeast(0f)
    val iy = (min(visible.maxY, regionBounds.maxY) - max(visible.minY, regionBounds.minY)).coerceAtLeast(0f)
    val visibleArea = visible.width * visible.height
    val coverage = if (visibleArea > 0f) ix * iy / visibleArea else 0f
    return coverage < 0.50f
}

/** 整块瓦片完全落在住宅片区内：可降级为父级瓦片；横跨片区边界/重点区域的瓦片保持全分辨率。 */
fun isObliqueTileWhollyResidential(tileBounds: MapBounds, regionBounds: MapBounds): Boolean {
    if (!tileBounds.isValid || !regionBounds.isValid) return false
    return tileBounds.minX >= regionBounds.minX && tileBounds.maxX <= regionBounds.maxX &&
        tileBounds.minY >= regionBounds.minY && tileBounds.maxY <= regionBounds.maxY
}
