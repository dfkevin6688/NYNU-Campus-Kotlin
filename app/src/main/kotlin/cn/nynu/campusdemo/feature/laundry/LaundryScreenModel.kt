package cn.nynu.campusdemo.feature.laundry

import androidx.compose.ui.unit.Dp
import cn.nynu.campusdemo.washerAddress

/** One visual unit/floor section of the nearby washer list. */
internal data class LaundrySection(
    val unit: String, val floor: String, val title: String, val rows: List<LaundryNearbyRow>,
)

/** Group by the returned unit before the floor, including buildings queried with two indices. */
internal fun laundrySections(rows: List<LaundryNearbyRow>, other: Boolean): List<LaundrySection> {
    if (rows.isEmpty()) return emptyList()
    if (other) return listOf(LaundrySection("", "", "其他洗衣点", rows))
    return rows.groupBy { washerAddress(it.name).building to it.floor }
        .entries.sortedWith(compareBy({ it.key.first }, { it.key.second.toIntOrNull() ?: Int.MAX_VALUE }))
        .map { (key, entries) ->
            val (unit, floor) = key
            val address = washerAddress(entries.first().name)
            val label = listOf(address.area, unit, laundryFloorName(floor)).filter { it.isNotBlank() }.joinToString(" · ")
            LaundrySection(unit, floor, label, entries.sortedWith { a, b -> naturalCompare(a.point, b.point) })
        }
}

internal fun laundryFloorName(floor: String): String = when (floor) {
    "" -> "全部楼层"
    "unknown" -> "楼层待确认"
    else -> "${floor}楼"
}

internal fun emptyNearbyText(nearby: LaundryNearbyState): String = when {
    nearby.other -> "暂未查到其他洗衣点。"
    nearby.floor.isNotEmpty() && nearby.floor != "unknown" -> "${nearby.floor} 楼暂未查到洗衣点，可切换楼层或扫码查看。"
    nearby.floor == "unknown" -> "楼层待确认的洗衣点暂未查到，可切换楼层或扫码查看。"
    else -> "当前条件下暂未查到洗衣点，可换一栋楼或扫码查看。"
}

/** Two card columns when the available width fits two 250dp-equivalent cards at the current font scale. */
internal fun laundryColumns(width: Dp, fontScale: Float): Int =
    if (width.value - 32f < 250f * fontScale.coerceAtLeast(1f)) 1 else 2
