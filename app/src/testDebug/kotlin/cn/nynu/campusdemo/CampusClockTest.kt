package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import cn.nynu.campusdemo.core.model.CampusClock

class CampusClockTest {
    private val start = LocalDate.of(2024, 9, 2)
    private val winter = LocalDate.of(2024, 10, 1)
    private val summer = LocalDate.of(2024, 5, 1)
    private val slots = listOf("08:00–08:45", "08:55–09:40", "10:00–10:45", "10:55–11:40",
        "15:00–15:50", "15:50–16:30", "16:50–17:35", "17:45–18:20",
        "19:30–20:15", "20:15–21:00", "21:05–21:50", "21:55–22:40")

    @Test fun weekWithinSemester() {
        assertEquals(1, CampusClock.week(start, start))
        assertEquals(1, CampusClock.week(start, LocalDate.of(2024, 9, 8)))
        assertEquals(2, CampusClock.week(start, LocalDate.of(2024, 9, 9)))
        assertEquals(18, CampusClock.week(start, LocalDate.of(2024, 12, 30)))
        assertEquals(20, CampusClock.week(start, LocalDate.of(2025, 1, 19)))
    }

    @Test fun weekOutsideSemester() {
        assertNull(CampusClock.week(start, start.minusDays(1)))
        assertNull(CampusClock.week(start, LocalDate.of(2025, 1, 20)))
    }

    @Test fun seasonalBoundaries() {
        assertEquals("08:00–09:40", CampusClock.range(winter, 1, 2, slots))
        assertEquals("14:20–15:50", CampusClock.range(summer.minusDays(1), 5, 2, slots))
        assertEquals("15:00–16:30", CampusClock.range(summer, 5, 2, slots))
        assertEquals("16:10–17:40", CampusClock.range(winter, 7, 2, slots))
        assertEquals("19:30–21:00", CampusClock.range(winter.minusDays(1), 9, 2, slots))
    }

    @Test fun timetableTermDialogUsesTheSameWinterAndSummerBellGroups() {
        val expectedGroups = listOf(1..1, 2..2, 3..3, 4..4, 5..6, 7..8, 9..10)
        val bells = CampusClock.seasonalBells()
        assertEquals(listOf("1", "2", "3", "4", "5–6", "7–8", "9–10"), bells.map { it.periods })
        for ((group, bell) in expectedGroups.zip(bells)) {
            assertEquals(CampusClock.range(winter, group.first, group.count(), slots), bell.winter)
            assertEquals(CampusClock.range(summer, group.first, group.count(), slots), bell.summer)
        }
        assertEquals("14:20–15:50", bells[4].winter)
        assertEquals("15:00–16:30", bells[4].summer)
    }

    @Test fun rangeSeamlessButUnequalSplit() {
        assertEquals("14:20–15:10", CampusClock.range(winter, 5, 1, slots))
        assertEquals("15:10–15:50", CampusClock.range(winter, 6, 1, slots))
    }

    @Test fun nonSeamlessDoesNotInventSinglePeriod() {
        assertEquals("16:10–17:40（所属时段）", CampusClock.range(winter, 7, 1, slots))
        assertEquals("21:05–22:40（门户）", CampusClock.range(winter, 11, 2, slots))
    }
}
