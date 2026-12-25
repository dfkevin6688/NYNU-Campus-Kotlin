package cn.nynu.campusdemo.feature.map

import kotlinx.coroutines.flow.update
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.Glyph
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class MapBrowseCategory(
    val id: String,
    val title: String,
    val icon: String,
    val buildings: List<OutdoorBuilding>,
    val points: List<PublicPoint> = emptyList(),
) {
    val count: Int get() = buildings.size + points.size
}

internal fun mapBrowseCategories(outdoor: OutdoorMap, points: List<PublicPoint>): List<MapBrowseCategory> {
    val named = outdoor.buildings.filter { it.name.isNotBlank() }
    val shortcuts = categoryOrder.take(3).map { (id, meta) ->
        MapBrowseCategory(id, meta.first, meta.second, outdoor.category(id).filter { it.name.isNotBlank() })
    }
    val shortcutIds = shortcuts.flatMap { it.buildings }.map { it.id }.toSet()
    val remaining = named.filter { it.id !in shortcutIds }
    val groupedPoints = points.filter(PointGroups::indexable).groupBy { PointGroups.groupOf(it.typeId)?.id }
    val combined = PointGroups.groups.map { group ->
        val types = when (group.id) {
            "teaching_office" -> setOf("experiment_building", "administration")
            "life_service" -> setOf("service_building", "hospital")
            "sports" -> setOf("gymnasium")
            "transport" -> setOf("part_entrance")
            else -> emptySet()
        }
        MapBrowseCategory(group.id, group.title, group.iconPath, remaining.filter { it.category in types },
            groupedPoints[group.id].orEmpty().sortedWith(compareBy({ it.order }, { it.name }, { it.id })))
    }
    val residence = MapBrowseCategory(
        "residence", "生活区", Glyph.home,
        remaining.filter { it.category == "student_bedroom" || it.category == "families_house" },
    )
    return (shortcuts + residence + combined).filter { it.count > 0 }
}

internal fun CampusMapViewModel.openBrowseCategory(category: MapBrowseCategory) {
    closeSearch()
    if (state.value.navPanelOpen && !state.value.navNavigating) {
        clearNavRoute()
        setNavPanel(false)
    }
    if (PointGroups.groupById(category.id) != null) selectPointGroup(category.id) else selectCategory(category.id)
}

@Composable
internal fun PointGroupPickerDialog(
    categories: List<MapBrowseCategory>, active: String?, onSelect: (MapBrowseCategory) -> Unit, onDismiss: () -> Unit,
) {
    MapListDialog("更多分类", closeLabel = "关闭分类", onClose = onDismiss) {
        LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(categories, key = { it.id }) { category ->
                MapPlaceRow(category.title, "${category.count} 处", category.icon,
                    onClick = { onSelect(category) }, selected = category.id == active)
            }
        }
    }
}

@Composable
internal fun PointGroupPanel(
    category: MapBrowseCategory, manifest: CampusMapManifest, location: MapLocationSnapshot,
    vm: CampusMapViewModel, onClose: () -> Unit, onMore: () -> Unit,
) {
    MapBottomPanel {
        MapPanelHeading("${category.title} · ${category.count} 处", onClose, closeLabel = "关闭分类") {
            TextButton(onClick = onMore, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("切换分类") }
        }
        LazyColumn(
            Modifier.heightIn(max = 204.dp), contentPadding = PaddingValues(vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(category.buildings, key = { "b-${it.id}" }) { building ->
                val b = building.shape.bounds
                val subtitle = listOf(manifest.zoneName(building.zone), if (building.hasIndoor) "可查看楼层" else "",
                    categoryDistance(location, b.centerX, b.centerY)).filter { it.isNotBlank() }.joinToString(" · ")
                MapPlaceRow(building.name, subtitle, mapBuildingIcon(building.category), onClick = { vm.selectBuilding(building.id) })
            }
            items(category.points, key = { "p-${it.id}" }) { point ->
                val subtitle = listOf(PointGroups.subtitle(point, manifest), categoryDistance(location, point.x, point.y))
                    .filter { it.isNotBlank() }.joinToString(" · ")
                MapPlaceRow(point.name, subtitle, category.icon, onClick = { vm.selectPoint(point.id) })
            }
        }
    }
}

private fun categoryDistance(location: MapLocationSnapshot, x: Float, y: Float): String {
    if (location.status != MapLocationStatus.ACTIVE || !x.isFinite() || !y.isFinite()) return ""
    val localX = location.localX ?: return ""
    val localY = location.localY ?: return ""
    val meters = hypot(x - localX, y - localY)
    return if (meters.isFinite()) "直线约 ${(meters / 10f).roundToInt() * 10} 米" else ""
}

internal fun CampusMapViewModel.setPublicPointVisibility(visible: Boolean) {
    updatePointLayer(showPublicPoints = visible)
}

internal fun CampusMapViewModel.setPublicPointFilters(groupIds: Set<String>) {
    updatePointLayer(publicPointFilters = groupIds)
}

/** 点位分类多选：已选中的点一下取消，未选中的点一下加入；结果为空表示“全部”。 */
internal fun togglePointFilter(current: Set<String>, groupId: String): Set<String> =
    if (groupId in current) current - groupId else current + groupId

/** 图层主行右侧的分类摘要：全部 / 单个分类名 / 已选 N 类。 */
internal fun publicPointFilterSummary(filters: Set<String>): String = when (filters.size) {
    0 -> "全部"
    1 -> PointGroups.groupById(filters.first())?.title ?: "全部"
    else -> "已选 ${filters.size} 类"
}

