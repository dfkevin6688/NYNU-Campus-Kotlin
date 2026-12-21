package cn.nynu.campusdemo

import java.time.Instant
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AcademicCompatibilityBoundariesTest {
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
