package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.academic.RoomWeekBand
import cn.nynu.campusdemo.feature.academic.roomWeekBands

class RoomWeekBandsTest {
    @Test fun mergesInEachDaySeparately() {
        val schedule = listOf("1" to listOf(false, true), "第2节" to listOf(false, false), "3" to listOf(true, false))
        assertEquals(listOf(RoomWeekBand(0, 1, false), RoomWeekBand(2, 2, true)), roomWeekBands(schedule, 0))
        assertEquals(listOf(RoomWeekBand(0, 0, true), RoomWeekBand(1, 2, false)), roomWeekBands(schedule, 1))
    }

    @Test fun missingOrNonconsecutivePeriodsDoNotImplyContinuousFreeTime() {
        val schedule = listOf("1" to listOf(false), "3" to listOf(false), "午休" to emptyList(), "4" to listOf(false))
        assertEquals(listOf(RoomWeekBand(0, 0, false), RoomWeekBand(1, 1, false), RoomWeekBand(2, 2, null),
            RoomWeekBand(3, 3, false)), roomWeekBands(schedule, 0))
    }
}
