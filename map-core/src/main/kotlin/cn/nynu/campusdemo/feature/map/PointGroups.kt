package cn.nynu.campusdemo.feature.map

import cn.nynu.campusdemo.Glyph
import org.json.JSONObject

/**
 * P1 公共点位用途分组：20 个官方原始类型 → 六个用途分组。
 * 原始类型、ID 与来源保持不变；无法确定归属的原始类型不强行归类（129 其他、210 大楼标注点），
 * 单独登记在未归类集合里；302 AED 归入生活服务但沿用原始 search=false 限制（不进入搜索/分类索引）。
 */
data class PointGroup(
    val id: String,
    val title: String,
    val typeIds: Set<String>,
    val iconPath: String = Glyph.pin,
)

object PointGroups {
    val groups: List<PointGroup> = listOf(
        PointGroup("teaching_office", "教学办公", setOf("173", "210"), Glyph.grid),
        PointGroup("food_shopping", "餐饮购物", setOf("121", "125"), Glyph.tasks),
        PointGroup("life_service", "生活服务", setOf("172", "176", "178", "179", "185", "199", "302"), Glyph.pin),
        PointGroup("transport", "交通出行", setOf("137", "142"), Glyph.pin),
        PointGroup("sports", "体育运动", setOf("221", "223", "230"), Glyph.pin),
        PointGroup("landscape", "校园景观", setOf("205", "206", "231"), Glyph.pin),
    )

    /** 无法确定归属、单独登记、不参与新的分组/搜索索引的原始类型。 */
    val unclassifiedTypeIds: Set<String> = setOf("129", "210")

    /** 原始类型 → 分组（未归类返回 null）。 */
    private val byType: Map<String, PointGroup> = buildMap {
        for (g in groups) for (t in g.typeIds) if (t !in unclassifiedTypeIds) put(t, g)
    }

    fun groupOf(typeId: String): PointGroup? = byType[typeId]
    fun groupById(id: String?): PointGroup? = groups.firstOrNull { it.id == id }

    /** 规整持久化/外部传入的分组 id：丢弃未知项并按声明顺序输出；空集表示“全部”。 */
    fun validFilterIds(raw: Collection<String>?): Set<String> {
        if (raw.isNullOrEmpty()) return emptySet()
        return groups.filter { it.id in raw }.mapTo(LinkedHashSet()) { it.id }
    }

    /** 该点是否进入搜索/分类列表：遵循原始 search 标记，并排除未归类类型。 */
    fun indexable(point: PublicPoint): Boolean = point.searchable && groupOf(point.typeId) != null

    /** 公共点位所属区域：按 manifest 区域外包框包含判断；落在三区之外则取最近区域中心。 */
    fun zoneOf(point: PublicPoint, manifest: CampusMapManifest?): String {
        val zones = manifest?.zones.orEmpty()
        if (zones.isEmpty()) return ""
        zones.firstOrNull { z -> !z.bounds.isEmpty && point.x >= z.bounds.minX && point.x <= z.bounds.maxX && point.y >= z.bounds.minY && point.y <= z.bounds.maxY }
            ?.let { return manifest!!.zoneName(it.id) }
        return zones.minByOrNull { z ->
            val dx = point.x - z.bounds.centerX
            val dy = point.y - z.bounds.centerY
            dx * dx + dy * dy
        }?.let { manifest!!.zoneName(it.id) }.orEmpty()
    }

    /** 点位副标题（类型 · 分组 · 区域 · 位置），自动去重且隐藏与名称相同的重复内容。 */
    fun subtitle(point: PublicPoint, manifest: CampusMapManifest?): String {
        val group = groupOf(point.typeId)?.title.orEmpty()
        val zone = zoneOf(point, manifest)
        val parts = LinkedHashSet<String>()
        if (point.typeName.isNotBlank() && point.typeName != point.name) parts.add(point.typeName)
        if (group.isNotBlank() && group != point.typeName) parts.add(group)
        val loc = point.location.trim()
        val locHasZone = zone.isNotBlank() && loc.contains(zone)
        if (zone.isNotBlank() && !locHasZone) parts.add(zone)
        if (loc.isNotBlank() && loc != point.name && loc != point.typeName) parts.add(loc)
        return parts.joinToString(" · ")
    }
}
