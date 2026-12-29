package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.timetable.ScheduleStyle

class ScheduleStyleTest {
    @Test
    fun normalizedClampsPercentBoundaries() {
        assertEquals(ScheduleStyle(80, 14), ScheduleStyle(79, 14).normalized())
        assertEquals(ScheduleStyle(125, 14), ScheduleStyle(126, 14).normalized())
        assertEquals(ScheduleStyle(80, 14), ScheduleStyle(80, 14).normalized())
        assertEquals(ScheduleStyle(125, 14), ScheduleStyle(125, 14).normalized())
    }

    @Test
    fun normalizedClampsRadiusBoundaries() {
        assertEquals(ScheduleStyle(100, 0), ScheduleStyle(100, -1).normalized())
        assertEquals(ScheduleStyle(100, 40), ScheduleStyle(100, 41).normalized())
        assertEquals(ScheduleStyle(100, 0), ScheduleStyle(100, 0).normalized())
        assertEquals(ScheduleStyle(100, 26), ScheduleStyle(100, 26).normalized())
    }

    @Test
    fun encodeUsesNormalizedValues() {
        assertEquals("80,0", ScheduleStyle(79, -1).encode())
        assertEquals("125,40", ScheduleStyle(126, 41).encode())
        assertEquals("100,14", ScheduleStyle().encode())
    }

    @Test
    fun decodeDefaultsOnMissingOrMalformedAndNormalizesRanges() {
        assertEquals(ScheduleStyle(100, 36), ScheduleStyle.decode("100,36"))
        assertEquals(ScheduleStyle(), ScheduleStyle.decode(null))
        assertEquals(ScheduleStyle(), ScheduleStyle.decode("bad"))
        assertEquals(ScheduleStyle(), ScheduleStyle.decode("100"))
        assertEquals(ScheduleStyle(80, 0), ScheduleStyle.decode("79,-1"))
        assertEquals(ScheduleStyle(125, 40), ScheduleStyle.decode("126,41"))
    }

    @Test
    fun scaledUsesNormalizedPercent() {
        assertEquals(160f, ScheduleStyle(50, 14).scaled(200), 0.0001f)
        assertEquals(125f, ScheduleStyle(200, 14).scaled(100), 0.0001f)
    }
}
