package cn.nynu.campusdemo.feature.power

import org.json.JSONObject
import cn.nynu.campusdemo.data.local.parseBundledDirectory

private val dormIdentifier = Regex("[0-9]{1,20}")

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
