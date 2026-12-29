package cn.nynu.campusdemo.feature.timetable

import cn.nynu.campusdemo.core.model.CampusClock
import cn.nynu.campusdemo.core.model.campusZone

import java.time.Instant
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.core.model.termKey

/** Calendar metadata for a single timetable read, using the same instant for its date and week. */
internal class SchoolScheduleCalendar private constructor(
    private val start: LocalDate,
    private val week: Int,
    private val imported: Instant
) {
    private val term = termKey(start)
    val slotCount: Int get() = portalSlots.size

    fun readerConfig(): JSONObject {
        val semester = term.substringAfter('-').toInt() - 1
        return JSONObject().put("portalTerm", "${term.substringBefore('-')}-$semester")
            .put("term", term)
    }

    fun parseTimetable(raw: JSONObject): JSONObject {
        require(raw.getString("term") == term)
        return JSONObject().put("term", term).put("courses", SchoolScheduleParser.courses(raw, slotCount))
            .also(::complete)
    }

    fun complete(data: JSONObject) {
        require(data.getString("term") == term)
        val courses = data.getJSONArray("courses")
        var lastWeek = week
        for (i in 0 until courses.length()) {
            val weeks = courses.getJSONObject(i).getJSONArray("weeks")
            for (j in 0 until weeks.length()) {
                val courseWeek = weeks.get(j) as Int
                require(courseWeek in 1..24)
                lastWeek = maxOf(lastWeek, courseWeek)
            }
        }
        data.put("source", "nynu-kingosoft").put("version", 2)
            .put("startOfTerm", start.toString()).put("week", week)
            .put("slots", JSONArray(portalSlots)).put("covered", JSONArray((1..lastWeek).toList()))
            .put("importDate", imported.toString())
    }

    companion object {
        // These are the portal's individual bells, used by CampusClock to resolve split periods.
        private val portalSlots = listOf(
            "08:00–08:45", "08:55–09:50", "10:00–10:45", "10:55–11:40",
            "15:00–15:45", "15:45–16:30", "16:50–17:35", "17:35–18:20",
            "19:30–20:15", "20:15–21:00", "19:40–21:10"
        )

        fun at(imported: Instant): SchoolScheduleCalendar? {
            val day = imported.atZone(campusZone).toLocalDate()
            val start = CampusClock.publishedTermStart(day) ?: return null
            val week = checkNotNull(CampusClock.week(start, day))
            return SchoolScheduleCalendar(start, week, imported)
        }
    }
}
