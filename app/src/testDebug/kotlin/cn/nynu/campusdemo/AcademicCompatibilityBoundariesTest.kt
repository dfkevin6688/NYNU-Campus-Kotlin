package cn.nynu.campusdemo

import cn.nynu.campusdemo.widget.widgetPayload

import cn.nynu.campusdemo.widget.widgetWindow

import java.time.Instant
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.core.model.CampusClock
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.feature.timetable.ScheduleDecoder
import cn.nynu.campusdemo.feature.timetable.SchoolScheduleCalendar
import cn.nynu.campusdemo.feature.learning.activeLearningTerm

class AcademicCompatibilityBoundariesTest {
    @Test fun schoolReadUsesShanghaiDateAndMatchesThePortalSemesterIndex() {
        fun at(raw: String) = SchoolScheduleCalendar.at(Instant.parse(raw))
        assertNull(at("2026-09-06T15:59:59Z"))
        val fallCalendar = checkNotNull(at("2026-09-06T16:00:00Z"))
        val fall = fallCalendar.readerConfig()
        assertEquals("2026-0", fall.getString("portalTerm"))
        assertEquals("2026-1", fall.getString("term"))
        assertEquals(11, fallCalendar.slotCount)
        assertNull(at("2027-01-24T16:00:00Z"))
        assertNull(at("2027-02-21T15:59:59Z"))
        val spring = checkNotNull(at("2027-02-21T16:00:00Z")).readerConfig()
        assertEquals("2026-1", spring.getString("portalTerm"))
        assertEquals("2026-2", spring.getString("term"))
        assertNull(at("2027-07-11T16:00:00Z"))
    }

    @Test fun timetableEnvelopeKeepsVersionTwoFieldsAndCoversTheCurrentAndScheduledWeeks() {
        val owner = "fixture-owner"
        fun complete(raw: String, weeks: String): JSONObject {
            val calendar = checkNotNull(SchoolScheduleCalendar.at(Instant.parse(raw)))
            val course = JSONObject().put("day", 1).put("start", 11).put("length", 1)
                .put("name", "合成课").put("room", "").put("weeks", JSONArray(weeks))
            return JSONObject().put("term", "2026-1").put("schoolAccount", owner)
                .put("courses", JSONArray().put(course))
                .also(calendar::complete)
        }
        val first = complete("2026-09-06T16:00:00Z", "[1, 22]")
        assertEquals("nynu-kingosoft", first.getString("source"))
        assertEquals(2, first.getInt("version"))
        assertEquals("2026-09-07", first.getString("startOfTerm"))
        assertEquals("2026-09-06T16:00:00Z", first.getString("importDate"))
        assertEquals(1, first.getInt("week"))
        assertEquals(22, first.getJSONArray("covered").length())
        val slots = first.getJSONArray("slots")
        assertEquals("15:45–16:30", slots.getString(5))
        assertEquals("19:40–21:10", slots.getString(10))
        val decoded = ScheduleDecoder.decode(first, owner, Instant.parse("2026-09-07T00:00:00Z"))
        assertEquals(listOf(1, 22), decoded.rows.map { it.week })
        assertEquals("19:40–21:10（门户）", decoded.rows.first().time)
        val last = complete("2027-01-24T15:59:59Z", "[1, 16]")
        assertEquals(20, last.getInt("week"))
        assertEquals(20, last.getJSONArray("covered").length())
    }

    @Test fun fallbackWeekMatchesLegacyFixedTermCalendar() {
        val days = listOf("2026-09-06","2026-09-07","2026-09-13","2026-09-14","2027-01-24","2027-01-25","2027-02-21","2027-02-22")
        assertEquals(listOf(null,1,1,2,20,null,null,1), days.map { raw ->
            val day = LocalDate.parse(raw)
            activeLearningTerm(null,day)?.start?.let { CampusClock.week(it,day) }
        })
    }

    @Test fun nativeWidgetKeepsAPreviousWeekInStorageButWeekViewShowsTheSameCurrentLesson() {
        val term = LocalDate.parse("2026-09-07")
        val time = CampusClock.range(term.plusDays(7),1,1,emptyList())
        val rows = (1..3).map { week -> Occurrence(week,1,1,1," 同一示例课 "," A101 ",time) }
        val snap = widgetPayload(Schedule(owner="fixture-private",termStart=term,synced=Instant.EPOCH,covered=setOf(1,2,3),rows=rows))
        val data = JSONObject(snap)
        assertEquals(3,data.getJSONArray("lessons").length())
        assertFalse(snap.contains("fixture-private"))
        val now = Instant.parse("2026-09-14T00:00:00Z").toEpochMilli()
        val week = widgetWindow(data,true,now)
        assertEquals(2,week.week)
        val lesson = week.lessons.single()
        assertEquals(LocalDate.parse("2026-09-14"),lesson.date)
        assertEquals("同一示例课",lesson.name)
        assertEquals("A101",lesson.room)
        assertEquals("08:00–08:45",lesson.time)
        assertEquals(Instant.parse("2026-09-14T00:00:00Z").toEpochMilli(),lesson.start)
    }
}
