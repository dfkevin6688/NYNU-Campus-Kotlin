package cn.nynu.campusdemo.feature.laundry

import java.text.Collator
import java.util.Locale
import org.json.JSONObject

internal data class NearbyLine(
    val key: FavoriteKey, val title: String, val label: String, val status: String,
    val favorite: Boolean, val floor: String, val point: String,
)

internal data class NearbyShelf(
    val stamp: String, val building: String, val loaded: Boolean, val other: Boolean,
    val selectedFloor: String, val floors: List<String>, val rows: List<NearbyLine>,
)

private val nearbyFloor = Regex("[1-9][0-9]?")
private val nearbyToken = Regex("[0-9]+|[^0-9]+")
private fun String.floorOrder() = toIntOrNull() ?: Int.MAX_VALUE

internal fun nearbyAvailability(free: Int?, total: Int?): String = when (total) {
    1 -> when (free) { 1 -> "空闲"; 0 -> "占用"; else -> "状态待确认" }
    0 -> "暂无可查设备"
    null -> "空闲数待确认"
    else -> if (total < 0 || free == null || free !in 0..total) "空闲数待确认"
        else "空闲 $free 占用 ${total - free}"
}

private fun naturalPointOrder(): Comparator<String> {
    val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
    return Comparator { first, second ->
        val x = nearbyToken.findAll(first).map { it.value }.toList()
        val y = nearbyToken.findAll(second).map { it.value }.toList()
        val different = (0 until minOf(x.size, y.size)).asSequence().map {
            val a = x[it]
            val b = y[it]
            if (a.first() in '0'..'9' && b.first() in '0'..'9') {
                val u = a.trimStart('0')
                val v = b.trimStart('0')
                if (u.length != v.length) u.length.compareTo(v.length) else u.compareTo(v)
            } else collator.compare(a, b)
        }.firstOrNull { it != 0 }
        different ?: x.size.compareTo(y.size)
    }
}

internal fun laundryNearbyShelf(data: JSONObject?, busy: Boolean): NearbyShelf? {
    val model = data ?: return null
    val stamp = (model.opt("stamp") as? String)?.takeIf { it.length in 1..250 } ?: return null
    fun text(obj: JSONObject, key: String, max: Int = 160) = (obj.opt(key) as? String).orEmpty().take(max)
    fun count(obj: JSONObject, key: String): Int? = (obj.opt(key) as? Number)?.let { n ->
        n.toInt().takeIf { it >= 0 && it.toDouble() == n.toDouble() }
    }
    val building = text(model, "building")
    val other = model.optBoolean("other")
    val selected = text(model, "floor", 7)
    if (selected.isNotEmpty() && selected != "unknown" && !nearbyFloor.matches(selected)) return null
    val sameBuilding = building.isNotEmpty() && building == text(model, "queriedBuilding")
    val loaded = sameBuilding && model.optBoolean("loaded")
    val source = model.optJSONArray("records") ?: return null
    if (source.length() > 1500) return null
    val rows = mutableListOf<NearbyLine>()
    val floors = linkedSetOf<String>()
    val seen = hashSetOf<FavoriteKey>()
    if (sameBuilding) for (i in 0 until source.length()) {
        val row = source.optJSONObject(i) ?: continue
        val kind = FavoriteKind.entries.firstOrNull { it.wire == row.opt("kind") } ?: continue
        val id = row.opt("id") as? String ?: continue
        if (id.length !in 1..128 || id.isBlank() || id.any { it.isISOControl() }) continue
        val key = FavoriteKey(kind, id)
        if (!seen.add(key) || (other && kind != FavoriteKind.STORE)) continue
        val rawFloor = text(row, "floor", 7)
        val floor = if (nearbyFloor.matches(rawFloor)) rawFloor else "unknown"
        if (!other) floors.add(floor)
        if (!loaded || !other && selected.isNotEmpty() && floor != selected) continue
        val status = text(row, "status", 70)
        if (busy && kind == FavoriteKind.WASHER && status.isEmpty()) continue
        val name = text(row, "name")
        val point = text(row, "point")
        val detail = if (other) count(row, "distance")?.let { "约 $it 米" }.orEmpty() else
            listOf(if (floor == "unknown") "" else "${floor}楼", point, text(row, "label"))
                .filter(String::isNotBlank).joinToString(" · ").ifEmpty { "查看空闲" }
        val label = if (kind == FavoriteKind.STORE) nearbyAvailability(count(row, "free"), count(row, "total"))
            else status.ifBlank { "状态待确认" }
        rows += NearbyLine(key, name, detail, label, row.optBoolean("favorite"), floor, point)
    }
    if (!other && sameBuilding && selected.isNotEmpty()) floors.add(selected)
    val comparePoints = naturalPointOrder()
    val sorted = if (other) rows else rows.sortedWith { left, right ->
        val floor = left.floor.floorOrder().compareTo(right.floor.floorOrder())
        if (floor != 0) floor else comparePoints.compare(left.point, right.point)
    }
    return NearbyShelf(stamp, building, loaded, other, selected, floors.sortedBy { it.floorOrder() }, sorted)
}

internal fun nearbyFloorAllowed(
    live: NearbyShelf?, capturedStamp: String, chosen: String, browsing: Boolean, busy: Boolean,
): Boolean = browsing && !busy && live?.let {
    !it.other && it.stamp == capturedStamp && it.floors.isNotEmpty() &&
        (chosen.isEmpty() || chosen in it.floors)
} == true
