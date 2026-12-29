package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.timetable.agenda
import cn.nynu.campusdemo.feature.timetable.conflicts


class AgendaTest {
    private fun o(week: Int, day: Int, start: Int, length: Int = 2, name: String = "c") =
        Occurrence(week, day, start, length, name, "r", "08:00")

    private val rows = listOf(
        o(1, 1, 3, name = "mon3"),
        o(1, 1, 1, name = "mon1"),
        o(1, 6, 2, name = "sat2"),
        o(2, 1, 1, name = "w2mon1"),
        o(1, 2, 5, name = "tue5"),
        o(1, 1, 3, name = "mon3dup")
    )

    @Test fun filterByWeekOnly() {
        val r = agenda(rows, 1)
        assertEquals(listOf("mon1", "mon3", "mon3dup", "tue5", "sat2"), r.map { it.name })
    }

    @Test fun filterByWeekAndDay() {
        val r = agenda(rows, 1, 1)
        assertEquals(listOf("mon1", "mon3", "mon3dup"), r.map { it.name })
    }

    @Test fun differentWeekSameSlotExcluded() {
        assertEquals(emptyList<Occurrence>(), agenda(rows, 2, 1).filter { it.name != "w2mon1" })
        assertEquals(1, agenda(rows, 2, 1).size)
    }

    @Test fun noClass() {
        assertTrue(agenda(rows, 9).isEmpty())
        assertTrue(agenda(rows, 1, 3).isEmpty())
    }

    @Test fun weekend() {
        assertEquals(listOf("sat2"), agenda(rows, 1, 6).map { it.name })
        assertTrue(agenda(rows, 1, 7).isEmpty())
    }

    @Test fun stableOrderSameStart() {
        val r = agenda(rows, 1, 1)
        assertEquals(listOf("mon3", "mon3dup"), r.filter { it.start == 3 }.map { it.name })
    }

    @Test fun conflictOverlap() {
        val a = o(1, 1, 1, 2)
        val b = o(1, 1, 2, 2)
        val c = o(1, 1, 3, 2)
        assertTrue(conflicts(listOf(a, b), b))
        assertFalse(conflicts(listOf(a, c), c))
    }

    @Test fun conflictExcludesSelf() {
        val a = o(1, 1, 1, 4)
        assertFalse(conflicts(listOf(a), a))
    }

    @Test fun conflictBoundaryTouching() {
        val a = o(1, 1, 1, 2)
        val b = o(1, 1, 3, 2)
        assertFalse(conflicts(listOf(a, b), a))
        assertFalse(conflicts(listOf(a, b), b))
    }

    @Test fun conflictDifferentDayOrWeek() {
        val a = o(1, 1, 1, 4)
        assertFalse(conflicts(listOf(a, o(1, 2, 1, 4)), a))
        assertFalse(conflicts(listOf(a, o(2, 1, 1, 4)), a))
    }
}
