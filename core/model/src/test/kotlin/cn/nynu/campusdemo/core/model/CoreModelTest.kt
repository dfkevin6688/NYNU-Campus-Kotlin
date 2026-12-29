package cn.nynu.campusdemo.core.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CoreModelTest {
    @Test fun weekAndPublishedTermBoundaries() {
        val start = LocalDate.of(2026, 9, 7)
        assertEquals(1, CampusClock.week(start, start))
        assertEquals(20, CampusClock.week(start, start.plusDays(139)))
        assertNull(CampusClock.week(start, start.minusDays(1)))
        assertNull(CampusClock.week(start, start.plusDays(140)))
        assertEquals(LocalDate.of(2026, 9, 7), CampusClock.publishedTermStart(LocalDate.of(2026, 10, 1)))
        assertNull(CampusClock.publishedTermStart(LocalDate.of(2026, 1, 1)))
    }

    @Test fun termKeyUsesAcademicHalfYear() {
        assertEquals("2026-1", termKey(LocalDate.of(2026, 8, 1)))
        assertEquals("2026-1", termKey(LocalDate.of(2026, 12, 31)))
        assertEquals("2025-2", termKey(LocalDate.of(2026, 2, 22)))
        assertEquals("2025-2", termKey(LocalDate.of(2026, 7, 31)))
    }

    @Test fun ownerValidationRejectsShortOrUnsafeValues() {
        assertTrue(validOwner("student-01"))
        assertTrue(validOwner("abcd"))
        assertFalse(validOwner("abc"))
        assertFalse(validOwner("bad owner"))
        assertFalse(validOwner("owner/with/slash"))
        assertFalse(validOwner("a".repeat(41)))
    }

    @Test fun assessmentMetaTrimsLimitsAndIgnoresNonFiniteNumbers() {
        val meta = AssessmentMeta.from(JSONObject()
            .put("category", " 考试  ")
            .put("credits", 2.5)
            .put("hours", JSONObject.NULL)
            .put("note", "x".repeat(400)))
        assertEquals("考试", meta.category)
        assertEquals("2.5", meta.credits)
        assertEquals("", meta.hours)
        assertEquals(300, meta.note.length)
        assertEquals(3, meta.lines().size)
        assertEquals(AssessmentMeta(), AssessmentMeta.from(null))
    }
}
