package cn.nynu.campusdemo

import cn.nynu.campusdemo.widget.widgetPayload

import cn.nynu.campusdemo.widget.widgetProjection

import cn.nynu.campusdemo.widget.widgetWindow

import cn.nynu.campusdemo.widget.WidgetAvailability

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.core.model.campusZone

class WidgetSnapshotTest {
    @Test fun emptyScheduleIsSchoolOff() {
        val nullRoot = JSONObject(widgetPayload(null))
        assertFalse(nullRoot.getBoolean("school"))
        assertEquals("", nullRoot.getString("term"))
        assertEquals(0, nullRoot.getJSONArray("covered").length())
        assertEquals(0, nullRoot.getJSONArray("lessons").length())
        val empty = Schedule(owner = "x", termStart = LocalDate.of(2025, 1, 1), synced = Instant.EPOCH,
            covered = emptySet(), rows = emptyList(), slots = emptyList())
        val root = JSONObject(widgetPayload(empty))
        assertFalse(root.getBoolean("school"))
        assertEquals(0, root.getJSONArray("lessons").length())
    }

    @Test fun coveredScheduleWithoutRowsProjectsAsKnownEmpty() {
        val date = LocalDate.of(2025, 3, 3)
        val s = Schedule(owner = "owner-hidden", termStart = date, synced = Instant.EPOCH,
            covered = setOf(1, 25), rows = emptyList())
        val root = JSONObject(widgetPayload(s))
        assertTrue(root.getBoolean("school"))
        assertEquals("[1]", root.getJSONArray("covered").toString())
        assertEquals(0, root.getJSONArray("lessons").length())
        val now = date.atStartOfDay(campusZone).toInstant().toEpochMilli()
        assertEquals(WidgetAvailability.KNOWN_EMPTY, widgetWindow(root, false, now).availability)
        assertFalse(root.toString().contains("owner-hidden"))
    }

    @Test fun timezoneAndPrivacyFieldsExcluded() {
        val date = LocalDate.of(2025, 3, 3)
        val s = Schedule(owner = "owner-secret", termStart = date, synced = Instant.parse("2025-01-01T00:00:00Z"),
            covered = setOf(1), rows = listOf(Occurrence(1, 1, 1, 2, " A ", " R ", "08:00")), slots = emptyList())
        val payload = widgetPayload(s)
        val root = JSONObject(payload)
        assertFalse(root.has("owner")); assertFalse(root.has("synced")); assertFalse(payload.contains("owner-secret"))
        val lesson = root.getJSONArray("lessons").getJSONObject(0)
        val expected = date.atTime(8, 0).atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()
        assertEquals(expected, lesson.getLong("start"))
        assertEquals("A", lesson.getString("name"))
        assertEquals("R", lesson.getString("room"))
    }

    @Test fun roomProjectionMatchesSerializedWindowsAndRefreshTimes() {
        val first = LocalDate.of(2025, 3, 3)
        val schedule = Schedule("synthetic-owner", first, Instant.EPOCH, setOf(1, 2), listOf(
            Occurrence(1, 1, 1, 1, "Period 1", "Room A", "08:00–08:45"),
            Occurrence(1, 1, 2, 1, "Period 2", "Room B", "08:55–09:40"),
            Occurrence(1, 1, 3, 1, "Approximate", "Room C", "10:00–10:45（所属时段）"),
            Occurrence(1, 6, 1, 1, "Saturday", "Room A", "08:00–08:45"),
        ))
        for (input in listOf(schedule, null)) {
            val direct = widgetProjection(input)
            val serialized = JSONObject(widgetPayload(input))
            for (day in listOf(first, first.plusDays(5), first.plusWeeks(1), first.plusWeeks(2))) {
                for (minute in listOf(479L, 485L, 525L, 570L)) {
                    val now = day.atStartOfDay(campusZone).plusMinutes(minute).toInstant().toEpochMilli()
                    for (weekly in listOf(false, true)) {
                        assertEquals(widgetWindow(serialized, weekly, now), widgetWindow(direct, weekly, now))
                    }
                }
            }
        }
    }

    @Test fun crossYearSundayAndUncoveredWeek() {
        val start = LocalDate.of(2024, 12, 30)
        val s = Schedule(owner = "o", termStart = start, synced = Instant.EPOCH, covered = setOf(1, 2),
            rows = listOf(
                Occurrence(1, 7, 1, 1, "Sun", "r", "09:00"),
                Occurrence(2, 1, 2, 1, "Next", "r", "09:00"),
                Occurrence(3, 1, 3, 1, "Miss", "r", "09:00")
            ), slots = emptyList())
        val lessons = JSONObject(widgetPayload(s)).getJSONArray("lessons")
        assertEquals(2, lessons.length())
        assertEquals("2025-01-05", lessons.getJSONObject(0).getString("date"))
        assertEquals("2025-01-06", lessons.getJSONObject(1).getString("date"))
        assertEquals("Sun", lessons.getJSONObject(0).getString("name"))
    }
}
