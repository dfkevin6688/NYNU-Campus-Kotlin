package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.timetable.TimetableRevealStage
import cn.nynu.campusdemo.feature.timetable.timetableRevealCount

class TimetableRevealTest {
    @Test
    fun shellShowsNoLessonCards() {
        assertEquals(0, timetableRevealCount(0, TimetableRevealStage.Shell))
        assertEquals(0, timetableRevealCount(7, TimetableRevealStage.Shell))
    }

    @Test
    fun firstBatchSplitsCardsIntoTwoRoundedHalves() {
        assertEquals(0, timetableRevealCount(0, TimetableRevealStage.FirstBatch))
        assertEquals(1, timetableRevealCount(1, TimetableRevealStage.FirstBatch))
        assertEquals(2, timetableRevealCount(3, TimetableRevealStage.FirstBatch))
        assertEquals(2, timetableRevealCount(4, TimetableRevealStage.FirstBatch))
        assertEquals(3, timetableRevealCount(5, TimetableRevealStage.FirstBatch))
    }

    @Test
    fun allShowsEveryLessonCard() {
        assertEquals(0, timetableRevealCount(0, TimetableRevealStage.All))
        assertEquals(7, timetableRevealCount(7, TimetableRevealStage.All))
    }
}
