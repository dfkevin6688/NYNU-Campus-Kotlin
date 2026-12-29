package cn.nynu.campusdemo.feature.trajectory

import org.json.JSONArray
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

internal data class TraceRow(
    val time: String,
    val place: String,
    val direction: String,
    val gate: String
)

private val traceTimeFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)

internal fun parseTrace(rows: JSONArray): List<TraceRow> {
    val result = ArrayList<TraceRow>(rows.length())
    for (i in 0 until rows.length()) {
        val obj = rows.optJSONObject(i) ?: continue
        val time = (obj.opt("time") as? String).orEmpty().trim()
        val place = (obj.opt("place") as? String).orEmpty().trim()
        if ((obj.has("direction") && obj.opt("direction") !is String) ||
            (obj.has("gate") && obj.opt("gate") !is String)) continue
        val direction = (obj.opt("direction") as? String).orEmpty().trim()
        val gate = (obj.opt("gate") as? String).orEmpty().trim()
        if (time.isEmpty() || place.isEmpty()) continue
        if (place.length !in 1..120) continue
        if (direction.isNotEmpty() && direction != "in" && direction != "out") continue
        if (gate.length > 40) continue
        if (!isValidTraceTime(time)) continue
        result.add(TraceRow(time, place, direction, gate))
    }
    if (rows.length() > 0 && result.isEmpty()) {
        throw IllegalArgumentException("无有效轨迹数据")
    }
    return result
}

private fun isValidTraceTime(value: String): Boolean {
    if (value.length != 19) return false
    return try {
        LocalDateTime.parse(value, traceTimeFormat)
        true
    } catch (e: Exception) {
        false
    }
}

internal fun mergeTrace(fresh: List<TraceRow>, old: List<TraceRow>): List<TraceRow> {
    val all = (fresh + old).distinct()
    val detailed = all.filter { it.direction.isNotEmpty() || it.gate.isNotEmpty() }
        .mapTo(hashSetOf()) { it.time to it.place }
    return all.filter { it.direction.isNotEmpty() || it.gate.isNotEmpty() || (it.time to it.place) !in detailed }
        .sortedByDescending { it.time }.take(500)
}
