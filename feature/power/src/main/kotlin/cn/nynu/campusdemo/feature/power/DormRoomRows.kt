package cn.nynu.campusdemo.feature.power

import org.json.JSONObject

class DormFloorRooms(val building: DormBuilding, val group: DormGroup) {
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
