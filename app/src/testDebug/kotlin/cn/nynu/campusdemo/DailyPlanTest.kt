package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.feature.home.plan

class DailyPlanTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val termStart = LocalDate.of(2026, 9, 7)

    private fun schedule(
        rows: List<Occurrence>,
        covered: Set<Int> = (1..20).toSet(),
        synced: Instant = Instant.parse("2026-09-07T00:00:00Z")
    ) = Schedule(UUID.randomUUID().toString(), termStart, synced, covered, rows)

    private fun occ(week: Int, day: Int, start: Int, length: Int, name: String = "课程") =
        Occurrence(week, day, start, length, name, "A101", "08:00–09:40")

    private fun instant(date: String, time: String): Instant =
        LocalDate.parse(date).atTime(java.time.LocalTime.parse(time)).atZone(zone).toInstant()

    @Test
    fun nullScheduleUnavailable() {
        val p = plan(null, instant("2026-09-07", "08:00"))
        assertFalse(p.available)
        assertTrue(p.today.isEmpty())
        assertNull(p.featured)
    }

    @Test
    fun uncoveredWeekUnavailable() {
        val s = schedule(listOf(occ(3, 1, 1, 2)), covered = setOf(1, 2))
        val now = termStart.plusWeeks(2).atTime(java.time.LocalTime.parse("08:00")).atZone(zone).toInstant()
        val p = plan(s, now)
        assertFalse(p.available)
    }

    @Test
    fun beforeStartStatusIncludesFeatured() {
        val s = schedule(listOf(occ(1, 1, 1, 2)))
        val now = instant("2026-09-07", "07:40")
        val p = plan(s, now)
        assertTrue(p.available)
        assertEquals(1, p.week)
        assertEquals(1, p.today.size)
        assertEquals("20 分钟后上课", p.status)
        assertEquals(p.today.first(), p.featured)
    }

    @Test
    fun duringClassNotFeaturedCountdown() {
        val s = schedule(listOf(occ(1, 1, 1, 2)))
        val now = instant("2026-09-07", "08:30")
        val p = plan(s, now)
        assertTrue(p.available)
        assertEquals(1, p.today.size)
        assertEquals(s.rows.first(), p.featured)
    }

    @Test
    fun startInclusiveEndExclusive() {
        val s = schedule(listOf(occ(1, 1, 1, 2)))
        val atStart = plan(s, instant("2026-09-07", "08:00"))
        assertEquals(1, atStart.today.size)
        assertEquals("正在上课", atStart.status)
        assertEquals(s.rows.first(), atStart.featured)
        val atEnd = plan(s, instant("2026-09-07", "09:40"))
        assertEquals(1, atEnd.today.size)
        assertNull(atEnd.featured)
    }

    @Test
    fun afterTodayPicksFutureCrossWeek() {
        val future = occ(2, 3, 1, 2, name = "未来")
        val s = schedule(listOf(occ(1, 1, 1, 2), future))
        val now = instant("2026-09-07", "18:00")
        val p = plan(s, now)
        assertTrue(p.available)
        assertEquals(1, p.today.size)
        assertEquals(future, p.featured)
    }

    @Test
    fun noFutureFeaturedNullTodayKept() {
        val past = occ(1, 1, 1, 2)
        val s = schedule(listOf(past), covered = setOf(1))
        val now = instant("2026-09-07", "12:00")
        val p = plan(s, now)
        assertTrue(p.available)
        assertEquals(1, p.today.size)
        assertNull(p.featured)
    }

    @Test
    fun sundayMapsToDaySeven() {
        val sun = occ(1, 7, 1, 2)
        val s = schedule(listOf(sun))
        val now = instant("2026-09-13", "08:00")
        val p = plan(s, now)
        assertTrue(p.available)
        assertEquals(1, p.week)
        assertEquals(1, p.today.size)
    }

    @Test fun noCountdownForUnknownBell() {
        val row = occ(1, 1, 5, 1).copy(time = "14:20–15:50（所属时段）")
        assertNull(plan(schedule(listOf(row)), instant("2026-09-07", "13:45")).featured)
    }
}
