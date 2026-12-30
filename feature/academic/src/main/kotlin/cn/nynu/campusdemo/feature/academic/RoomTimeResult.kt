package cn.nynu.campusdemo.feature.academic

import org.json.JSONObject
import cn.nynu.campusdemo.core.model.ecmaSchoolWhitespace

private const val roomResultCap = 1000
private const val roomCellCap = 4000
private val capacityDigits = Regex("[0-9]+")

/** Normalizes rows already extracted by the existing read-only official viewer. */
internal fun normalizeRoomTimeResult(data: JSONObject): RoomAnswer {
    val rows = data.getJSONArray("roomCells")
    val confirmedEmpty = data.opt("explicitEmpty") as? Boolean
        ?: throw IllegalArgumentException("未核实空教室结果")
    require(rows.length() <= roomCellCap)
    val byName = LinkedHashMap<String, Pair<String, String>>()
    for (index in 0 until rows.length()) {
        val pair = rows.getJSONArray(index)
        require(pair.length() == 2)
        val rawName = pair.opt(0) as? String ?: throw IllegalArgumentException("教室名称格式错误")
        val rawSeats = pair.opt(1) as? String ?: throw IllegalArgumentException("教室容量格式错误")
        require(rawName.length <= 300 && rawSeats.length <= 120)
        val name = roomVisibleName(rawName)
        if (name.isEmpty() || name.length > 100) continue
        val seats = rawSeats.trim(::ecmaSchoolWhitespace).takeIf { capacityDigits.matches(it) && it.toIntOrNull() != null }
        byName[name] = name to seats.orEmpty()
    }
    // A report carrying only placeholder/malformed rows is not proof that every room is busy.
    require(byName.isNotEmpty() || confirmedEmpty)
    val ordered = byName.values.sortedByDescending { it.second.toIntOrNull() ?: -1 }
    return RoomAnswer(free = ordered.take(roomResultCap), more = ordered.size > roomResultCap)
}

private fun roomVisibleName(raw: String): String {
    val tokens = raw.map { if (ecmaSchoolWhitespace(it)) ' ' else it }
        .joinToString("").split(' ').filter(String::isNotEmpty)
    // The report can repeat the same prefix before the full room display name.
    return (if (tokens.size > 1 && tokens[1].startsWith(tokens[0])) tokens.drop(1) else tokens).joinToString(" ")
}
