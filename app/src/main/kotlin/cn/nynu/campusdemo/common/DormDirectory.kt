package cn.nynu.campusdemo.common

import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import org.json.JSONObject
import cn.nynu.campusdemo.parseBundledDirectory

internal data class DormArea(val id: String, val name: String)
internal data class DormBuilding(val area: DormArea, val id: String, val name: String, val company: String = "")
internal data class DormRoom(val id: String, val name: String)
internal data class DormFloor(val wing: String, val number: Int?) {
    val title: String get() = if (number == null) "其他房间"
        else if (wing.isEmpty()) "$number 楼" else "$wing 座 $number 楼"
}
internal data class DormGroup(val floor: DormFloor, val rooms: List<DormRoom>)
internal data class DormChoice(val area: String, val building: String, val room: String)

private val dormIdentifier = Regex("[0-9]{1,20}")
private val dormRoomNumber = Regex("""([0-9]{1,3})(?:\s*[室房])?$""")
private val dormWing = Regex("""([A-Z])\s*[-‐‑‒–—−]?\s*$""")
private val dormWord = Regex("[0-9]+|[^0-9]+")

private fun dormName(raw: String) = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim()

internal fun dormFloor(title: String): DormFloor {
    val text = dormName(title).uppercase(Locale.ROOT)
    val suffix = dormRoomNumber.find(text) ?: return DormFloor("", null)
    val digits = suffix.groupValues[1]
    val wing = dormWing.find(text.substring(0, suffix.range.first))?.groupValues?.get(1).orEmpty()
    val number = (if (digits.length == 3) digits.take(1) else digits).toInt().takeIf { it > 0 }
    return DormFloor(wing, number)
}

private fun compareDormWord(a: String, b: String, collator: Collator): Int {
    if (a.first() in '0'..'9' && b.first() in '0'..'9') {
        val x = a.trimStart('0')
        val y = b.trimStart('0')
        return compareValues(x.length, y.length).takeIf { it != 0 } ?: x.compareTo(y)
    }
    return collator.compare(a, b)
}

internal fun groupDormRooms(rooms: List<DormRoom>): List<DormGroup> {
    val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
    val sorted = rooms.map { it to dormWord.findAll(dormName(it.name)).map { word -> word.value }.toList() }
        .sortedWith { left, right ->
            val a = left.second
            val b = right.second
            val difference = (0 until minOf(a.size, b.size)).asSequence()
                .map { compareDormWord(a[it], b[it], collator) }.firstOrNull { it != 0 }
            difference ?: compareValues(a.size, b.size)
        }
    return sorted.map { it.first }.groupBy { dormFloor(it.name) }.entries
        .sortedWith(compareBy({ it.key.wing }, { it.key.number ?: Int.MAX_VALUE }))
        .map { DormGroup(it.key, it.value) }
}

internal data class DormSearch(val total: Int, val visible: List<DormRoom>)

internal fun findDormRooms(group: DormGroup, query: String): DormSearch {
    val q = dormName(query.take(32)).lowercase(Locale.ROOT)
    val hits = group.rooms.filter { dormName(it.name).lowercase(Locale.ROOT).contains(q) }
    return DormSearch(hits.size, hits.take(24))
}

internal sealed interface DormStep {
    data object Areas : DormStep
    data class Buildings(val area: DormArea) : DormStep
    data class Floors(val building: DormBuilding, val groups: List<DormGroup>) : DormStep
    data class Missing(val building: DormBuilding) : DormStep
    data class StaticFloors(val building: DormBuilding, val floors: List<DormFloor>) : DormStep
    data class LoadingFloor(val origin: StaticFloors, val floor: DormFloor) : DormStep
    data class FloorUnavailable(val origin: StaticFloors, val floor: DormFloor) : DormStep
    data class Rooms(val building: DormBuilding, val group: DormGroup, val staticOrigin: StaticFloors? = null) : DormStep
}

internal fun DormDirectory.pickArea(step: DormStep, id: String): DormStep =
    if (step != DormStep.Areas) step else areas.firstOrNull { it.id == id }?.let { DormStep.Buildings(it) } ?: step

internal fun DormDirectory.pickBuilding(step: DormStep, id: String): DormStep {
    if (step !is DormStep.Buildings) return step
    val building = buildings(step.area).firstOrNull { it.id == id } ?: return step
    return groups(building)?.let { DormStep.Floors(building, it) } ?: DormStep.Missing(building)
}

internal fun DormStep.pickDormFloor(floor: DormFloor): DormStep =
    if (this !is DormStep.Floors) this else groups.firstOrNull { it.floor == floor }
        ?.let { DormStep.Rooms(building, it) } ?: this

internal fun DormDirectory.pickRoom(step: DormStep, id: String): DormChoice? {
    if (step !is DormStep.Rooms) return null
    val origin = step.staticOrigin ?: return choice(step.building, step.group.floor, id)
    if (origin.building != step.building || step.group.floor !in origin.floors || step.group.rooms.none { it.id == id })
        return null
    return DormChoice(step.building.area.id, step.building.id, id)
}

internal fun DormDirectory.previousDormStep(step: DormStep): DormStep = when (step) {
    DormStep.Areas -> DormStep.Areas
    is DormStep.Buildings -> DormStep.Areas
    is DormStep.Missing -> DormStep.Buildings(step.building.area)
    is DormStep.Floors -> DormStep.Buildings(step.building.area)
    is DormStep.StaticFloors -> DormStep.Buildings(step.building.area)
    is DormStep.LoadingFloor -> step.origin
    is DormStep.FloorUnavailable -> step.origin
    is DormStep.Rooms -> step.staticOrigin ?: groups(step.building)?.let { DormStep.Floors(step.building, it) }
        ?: DormStep.Buildings(step.building.area)
}

/** The compatibility page and native picker both use the original static asset. */
internal class DormDirectory private constructor(
    val areas: List<DormArea>,
    private val buildings: List<DormBuilding>,
    private val rooms: Map<Pair<String, String>, List<DormGroup>>,
) {
    fun buildings(area: DormArea) = buildings.filter { it.area == area }

    fun groups(building: DormBuilding): List<DormGroup>? =
        rooms[building.area.id to building.id]?.takeIf { building in buildings }

    fun choice(building: DormBuilding, floor: DormFloor, roomId: String): DormChoice? =
        groups(building)?.firstOrNull { it.floor == floor }?.rooms?.firstOrNull { it.id == roomId }
            ?.let { DormChoice(building.area.id, building.id, it.id) }

    companion object {
        fun parse(asset: String): DormDirectory? = runCatching { parse(parseBundledDirectory(asset)) }.getOrNull()

        fun parse(data: JSONObject): DormDirectory? = runCatching {
            fun field(row: JSONObject, key: String) = row.getString(key).trim().also {
                require(it.length in 1..160)
            }
            fun id(row: JSONObject, key: String) = field(row, key).also { require(dormIdentifier.matches(it)) }
            val areaRows = data.getJSONArray("areas")
            val areas = List(areaRows.length()) { i ->
                val row = areaRows.getJSONObject(i)
                DormArea(id(row, "id"), field(row, "name"))
            }
            require(areas.isNotEmpty() && areas.distinctBy { it.id }.size == areas.size)
            val buildingRows = data.getJSONArray("buildings")
            val buildings = List(buildingRows.length()) { i ->
                val row = buildingRows.getJSONObject(i)
                val areaId = id(row, "areaId")
                DormBuilding(areas.single { it.id == areaId }, id(row, "buildId"), field(row, "title"),
                    row.optString("compCode", "").trim().takeIf(dormIdentifier::matches).orEmpty())
            }
            require(buildings.distinctBy { it.area.id to it.id }.size == buildings.size)
            val roomRows = data.getJSONObject("rooms")
            val rooms = buildMap {
                for (building in buildings) {
                    val table = roomRows.optJSONArray("${building.area.id}:${building.id}") ?: continue
                    val rows = List(table.length()) { i ->
                        val row = table.getJSONObject(i)
                        DormRoom(id(row, "roomId"), field(row, "title"))
                    }
                    require(rows.distinctBy { it.id }.size == rows.size)
                    if (rows.isNotEmpty()) put(building.area.id to building.id, groupDormRooms(rows))
                }
            }
            DormDirectory(areas, buildings, rooms)
        }.getOrNull()
    }
}
