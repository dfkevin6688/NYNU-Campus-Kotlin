package cn.nynu.campusdemo.feature.timetable

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import cn.nynu.campusdemo.core.model.AssessmentMeta
import cn.nynu.campusdemo.core.model.CampusClock
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.core.model.termKey
import cn.nynu.campusdemo.core.model.validOwner

internal data class Occurrence(
    val week: Int, val day: Int, val start: Int, val length: Int,
    val name: String, val room: String, val time: String,
    val method: String = "", val badge: String = "", val teacher: String = "", val code: String = "",
    @androidx.room.Embedded(prefix = "meta_") val meta: AssessmentMeta = AssessmentMeta()
)

internal fun agenda(rows: List<Occurrence>, week: Int, day: Int? = null) =
    rows.filter { it.week == week && (day == null || it.day == day) }
        .sortedWith(compareBy(Occurrence::day, Occurrence::start))

internal fun conflicts(rows: List<Occurrence>, row: Occurrence) = rows.any {
    it !== row && row.day == it.day && row.week == it.week &&
        it.start < row.start + row.length && row.start < it.start + it.length
}

internal data class Schedule(
    val owner: String, val termStart: LocalDate, val synced: Instant,
    val covered: Set<Int>, val rows: List<Occurrence>, val slots: List<String> = emptyList()
) {
    fun weekAt(day: LocalDate) = CampusClock.week(termStart, day)
    fun outdated(at: Instant) = at < synced || at >= synced.plus(7, ChronoUnit.DAYS) ||
        weekAt(at.atZone(campusZone).toLocalDate()) !in covered
}

// The reader supplies expanded weeks. Never infer occurrences from rule text or merge by slot.
internal object ScheduleDecoder {
    private val slotFormat = Regex("""(?:[01]\d|2[0-3]):[0-5]\d–(?:[01]\d|2[0-3]):[0-5]\d""")
    private fun JSONArray.weeks(): Set<Int> {
        require(length() in 1..24)
        return (0 until length()).map { get(it) as Int }.toSet().also { set ->
            require(set.size == length() && set.all { it in 1..24 })
        }
    }

    fun decode(data: JSONObject, owner: String, now: Instant,
               nativeAssessment: Map<Int, TimetableAssessment>? = null): Schedule {
        require(validOwner(owner) && data.getString("schoolAccount").equals(owner, true))
        require(data.get("version") == 2 && data.getString("source") == "nynu-kingosoft")
        val start = LocalDate.parse(data.getString("startOfTerm"))
        val term = termKey(start)
        require(start.dayOfWeek.value == 1 && data.getString("term") == term)
        val week = data.get("week") as Int
        val imported = Instant.parse(data.getString("importDate"))
        require(CampusClock.week(start, imported.atZone(campusZone).toLocalDate()) == week)
        require(CampusClock.week(start, now.atZone(campusZone).toLocalDate()) != null)
        val covered = data.getJSONArray("covered").weeks()
        require(week in covered)
        val rawSlots = data.getJSONArray("slots")
        require(rawSlots.length() in 1..24)
        val slots = List(rawSlots.length()) { rawSlots.get(it) as String }
        require(slots.all { it.matches(slotFormat) && it.substringBefore('–') < it.substringAfter('–') })
        val courses = data.getJSONArray("courses")
        require(courses.length() in 1..256)
        val methods = if (nativeAssessment == null) data.optJSONObject("assessment")?.takeIf { it.optString("term") == term }
            ?.optJSONArray("matches") else null
        val matches = List(methods?.length() ?: 0) { methods?.optJSONObject(it) }.filterNotNull()
        val rows = buildList {
            repeat(courses.length()) { index ->
                val c = courses.getJSONObject(index)
                val day = c.get("day") as Int
                val first = c.get("start") as Int
                val length = c.get("length") as Int
                val name = (c.get("name") as String).trim()
                val room = (c.get("room") as String).trim()
                require(day in 1..7 && first in 1..slots.size && length in 1..(slots.size - first + 1))
                require(name.length in 1..170 && room.length <= 256)
                val weeks = c.getJSONArray("weeks").weeks()
                val badge = weekBadge(c.optJSONArray("ruleWeeks")?.takeIf { it.length() > 0 }?.weeks() ?: weeks)
                val code = c.optString("code").trim()
                val teacher = c.optString("teacher").trim()
                val match = if (nativeAssessment != null) nativeAssessment[index] else matches.singleOrNull {
                    if (code.isNotEmpty()) it.optString("code").equals(code, true)
                    else it.optString("timetableName", it.optString("name")) == name
                }?.let(TimetableAssessment::from)
                val resolvedCode = code.ifEmpty { match?.code.orEmpty() }
                val meta = if (match == null && name == "传统发酵食品制作")
                    AssessmentMeta(category = "劳动课", note = "考核方式已手动确认")
                else match?.meta ?: AssessmentMeta()
                val method = when (match?.method) {
                    "考试" -> "考试"
                    "考查", "考察" -> "考查"
                    else -> if (name == "传统发酵食品制作") "考查" else ""
                }
                for (w in weeks) {
                    require(w in covered)
                    val date = start.plusWeeks(w - 1L).plusDays(day - 1L)
                    add(Occurrence(w, day, first, length, name, room, CampusClock.range(date, first, length, slots),
                        method, badge, teacher, resolvedCode, meta))
                }
            }
        }
        return Schedule(owner.lowercase(), start, now, covered, rows, slots)
    }
}
