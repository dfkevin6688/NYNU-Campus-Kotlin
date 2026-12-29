package cn.nynu.campusdemo.feature.power

import org.json.JSONObject
import cn.nynu.campusdemo.common.DormBuilding
import cn.nynu.campusdemo.common.DormChoice
import cn.nynu.campusdemo.common.DormDirectory
import cn.nynu.campusdemo.common.DormFloor
import cn.nynu.campusdemo.common.DormGroup
import cn.nynu.campusdemo.common.DormRoom
import cn.nynu.campusdemo.common.dormFloor
import cn.nynu.campusdemo.common.groupDormRooms

/** Bundled room-free directory. Nothing is cached from a live request. */
internal class StaticDormLevels private constructor(private val floors: Map<DormBuilding, List<DormFloor>>) {
    fun forBuilding(building: DormBuilding): List<DormFloor>? = floors[building]

    companion object {
        private val wing = Regex("[A-Z]?")
        fun parse(raw: String, directory: DormDirectory): StaticDormLevels? = runCatching {
            require(raw.length in 2..40_000)
            val data = JSONObject(raw)
            require(data.optInt("version", -1) == 1)
            val rows = data.getJSONArray("buildings")
            require(rows.length() in 1..100)
            val indexed = LinkedHashMap<DormBuilding, List<DormFloor>>()
            for (index in 0 until rows.length()) {
                val row = rows.getJSONObject(index)
                val area = directory.areas.single { it.name == row.getString("area") }
                val building = directory.buildings(area).single { it.name == row.getString("building") }
                // The existing bundled room catalogue remains authoritative where available.
                require(directory.groups(building) == null)
                val parts = row.getJSONArray("levels")
                require(parts.length() in 1..100)
                val levels = ArrayList<DormFloor>(parts.length())
                for (i in 0 until parts.length()) {
                    val level = parts.getJSONObject(i)
                    val unit = level.getString("wing").also { require(wing.matches(it)) }
                    val floor = if (level.has("number") && level.isNull("number")) null else {
                        val number = level.opt("number") as? Number ?: error("Invalid floor")
                        val integer = number.toInt()
                        require(integer in 1..99 && integer.toDouble() == number.toDouble())
                        integer
                    }
                    require(floor != null || unit.isEmpty())
                    levels += DormFloor(unit, floor)
                }
                require(levels.distinct().size == levels.size && !indexed.containsKey(building))
                indexed[building] = levels.sortedWith(compareBy({ it.wing }, { it.number ?: Int.MAX_VALUE }))
            }
            StaticDormLevels(indexed)
        }.getOrNull()
    }
}

internal class DormFloorRooms(val building: DormBuilding, val group: DormGroup) {
    fun binding(choice: DormChoice, at: Long): NativeDormBinding? {
        if (choice.area != building.area.id || choice.building != building.id) return null
        return group.rooms.firstOrNull { it.id == choice.room }?.let { dormBinding(building, it, at) }
    }

    companion object {
        /** Called after a user explicitly requested this floor. Unrelated rooms are never retained. */
        fun from(building: DormBuilding, floor: DormFloor, reply: JSONObject?): DormFloorRooms? {
            val rooms = dormRoomRows(reply)?.filter { dormFloor(it.name) == floor } ?: return null
            val group = groupDormRooms(rooms).singleOrNull() ?: return null
            return DormFloorRooms(building, group)
        }
    }
}

/**
 * Approved room rows only: bounded count, numeric room ids, printable titles, first row per id.
 * Shared by the floor lookup and the whole-building native directory read; nothing is synthesized.
 */
internal fun dormRoomRows(reply: JSONObject?): List<DormRoom>? {
    val rows = reply?.optJSONArray("rooms") ?: return null
    if (rows.length() !in 1..1500) return null
    val matching = LinkedHashMap<String, DormRoom>()
    for (index in 0 until rows.length()) {
        val row = rows.optJSONObject(index) ?: continue
        val id = row.opt("roomId")?.toString()?.trim()?.takeIf(idFormat::matches) ?: continue
        val title = (row.opt("title") as? String)?.trim()?.takeIf {
            it.length in 1..160 && it.none(Char::isISOControl)
        } ?: continue
        matching.putIfAbsent(id, DormRoom(id, title))
    }
    return matching.values.toList().takeIf { it.isNotEmpty() }
}

private val idFormat = Regex("[0-9]{1,20}")
