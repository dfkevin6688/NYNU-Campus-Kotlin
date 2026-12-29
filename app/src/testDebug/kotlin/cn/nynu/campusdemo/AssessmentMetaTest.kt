package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.core.model.AssessmentMeta

class AssessmentMetaTest {
    @Test
    fun missingNullObjectBooleanAndJsonNullBecomeEmpty() {
        val nullValue = AssessmentMeta.from(null)
        assertEquals("", nullValue.category)
        assertEquals("", nullValue.credits)
        assertEquals("", nullValue.hours)
        assertEquals("", nullValue.note)
        assertEquals(emptyList<String>(), nullValue.lines())

        val missing = AssessmentMeta.from(JSONObject())
        assertEquals("", missing.category)
        assertEquals("", missing.credits)
        assertEquals("", missing.hours)
        assertEquals("", missing.note)

        val invalid = JSONObject()
            .put("category", JSONObject.NULL)
            .put("credits", JSONObject().put("x", "y"))
            .put("hours", true)
            .put("note", JSONObject.NULL)
        val meta = AssessmentMeta.from(invalid)
        assertEquals("", meta.category)
        assertEquals("", meta.credits)
        assertEquals("", meta.hours)
        assertEquals("", meta.note)
    }

    @Test
    fun exactLimitsAndTrimArePreserved() {
        val json = JSONObject()
            .put("category", "  " + "c".repeat(64) + "  ")
            .put("credits", "  " + "x".repeat(24) + "  ")
            .put("hours", "  " + "y".repeat(24) + "  ")
            .put("note", "  " + "n".repeat(300) + "  ")

        val meta = AssessmentMeta.from(json)
        assertEquals("c".repeat(64), meta.category)
        assertEquals("x".repeat(24), meta.credits)
        assertEquals("y".repeat(24), meta.hours)
        assertEquals("n".repeat(300), meta.note)
    }

    @Test
    fun valuesOverLimitsAreTruncated() {
        val json = JSONObject()
            .put("category", "c".repeat(65))
            .put("credits", "x".repeat(25))
            .put("hours", "y".repeat(25))
            .put("note", "n".repeat(301))

        val meta = AssessmentMeta.from(json)
        assertEquals("c".repeat(64), meta.category)
        assertEquals("x".repeat(24), meta.credits)
        assertEquals("y".repeat(24), meta.hours)
        assertEquals("n".repeat(300), meta.note)
    }

    @Test
    fun finiteNumbersAndZeroArePreserved() {
        val json = JSONObject()
            .put("category", 0)
            .put("credits", 12.5)
            .put("hours", 7)
            .put("note", 0)

        val meta = AssessmentMeta.from(json)
        assertEquals("0", meta.category)
        assertEquals("12.5", meta.credits)
        assertEquals("7", meta.hours)
        assertEquals("0", meta.note)
    }

    @Test
    fun linesSkipEmptyAndKeepOrderAndFormat() {
        val meta = AssessmentMeta(category = "课程", credits = "", hours = "32", note = "备注")
        assertEquals(
            listOf("课程类别    课程", "总学时    32", "备注"),
            meta.lines()
        )
    }
}
