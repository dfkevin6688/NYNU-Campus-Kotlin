package cn.nynu.campusdemo.feature.laundry

/** One visual unit/floor section of the nearby washer list. */
data class LaundrySection(
    val unit: String, val floor: String, val title: String, val rows: List<LaundryNearbyRow>,
)

/** Group by the returned unit before the floor, including buildings queried with two indices. */
fun laundrySections(rows: List<LaundryNearbyRow>, other: Boolean): List<LaundrySection> {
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

fun laundryFloorName(floor: String): String = when (floor) {
    "" -> "全部楼层"
    "unknown" -> "楼层待确认"
    else -> "${floor}楼"
}
