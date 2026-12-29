package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.timetable.gridGroups
import cn.nynu.campusdemo.feature.timetable.weekBadge

class GridTest {
    private fun occ(week: Int, day: Int, start: Int, length: Int, name: String = "k") =
        Occurrence(week, day, start, length, name, "r", "t")

    @Test fun emptyGrid() = assertEquals(emptyList<List<Occurrence>>(), gridGroups(emptyList()))

    @Test fun singleGroup() {
        val g = gridGroups(listOf(occ(1,1,1,2), occ(1,1,2,1)))
        assertEquals(1, g.size)
        assertEquals(2, g[0].size)
    }

    @Test fun touchingNotOverlap() {
        val g = gridGroups(listOf(occ(1,1,1,2), occ(1,1,3,2)))
        assertEquals(2, g.size)
    }

    @Test fun transitiveOverlap() {
        val g = gridGroups(listOf(occ(1,1,1,2), occ(1,1,2,2), occ(1,1,3,2)))
        assertEquals(1, g.size)
        assertEquals(3, g[0].size)
    }

    @Test fun stableSortByStart() {
        val a = occ(1,1,2,1,"a")
        val b = occ(1,1,2,1,"b")
        val c = occ(1,1,1,2,"c")
        val g = gridGroups(listOf(a, b, c))
        assertEquals(listOf("c","a","b"), g[0].map { it.name })
    }

    @Test fun separateGroupsSorted() {
        val g = gridGroups(listOf(occ(1,1,5,1), occ(1,1,1,1), occ(1,1,3,1)))
        assertEquals(listOf(1,3,5), g.map { it[0].start })
    }

    @Test fun emptyWeeks() = assertEquals("", weekBadge(emptySet()))

    @Test fun singleWeek() = assertEquals("第5周", weekBadge(setOf(5)))

    @Test fun oddWeeks() = assertEquals("单周", weekBadge(setOf(1, 3, 5)))

    @Test fun evenWeeks() = assertEquals("双周", weekBadge(setOf(2, 4, 8)))

    @Test fun mixWeeks() = assertEquals("", weekBadge(setOf(1, 2)))
}
