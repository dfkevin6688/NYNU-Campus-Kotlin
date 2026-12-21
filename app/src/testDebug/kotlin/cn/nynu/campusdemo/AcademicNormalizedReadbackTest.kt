package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AcademicNormalizedReadbackTest {
    private fun grade(name: String, term: String = "2026-2", grade: String = "", credits: String = "") =
        JSONObject().put("term", term).put("name", name).put("grade", grade).put("credits", credits)
    private fun grades(vararg rows: JSONObject) = JSONObject().put("grades", JSONArray(rows.toList()))

    @Test fun actualGradeRowPreservesInputOrderAndStringNullSemantics() {
        val reply = grades(grade("  Sample B  ").put("notes", JSONObject.NULL).put("earned", " 3 "),
            grade("Sample A").put("category", "fixture").put("creditPoints", " 6 "))
        val rows = parseGrades(reply)
        assertEquals(listOf("Sample B", "Sample A"), rows.map { it.name })
        assertEquals(listOf("", ""), rows.map { it.notes })
        assertEquals("3", rows[0].earned)
        assertEquals("6", rows[1].creditPoints)
        assertEquals("", rows[0].points)
        assertThrows(ClassCastException::class.java) { parseGrades(grades(grade("A").put("points", 3))) }
    }

    @Test fun absentEmptyOrMalformedGradeResultsFailSeparately() {
        assertThrows(IllegalStateException::class.java) { parseGrades(JSONObject()) }
        assertThrows(IllegalStateException::class.java) { parseGrades(grades()) }
        assertThrows(IllegalStateException::class.java) { parseGrades(grades(grade(" ", "2026-1"))) }
        assertThrows(IllegalStateException::class.java) { parseGrades(grades(grade("Sample", "2026-3"))) }
    }

    @Test fun gradeAndPointMeansIgnoreNonfiniteValuesAndUseFallbackWeights() {
        val rows = parseGrades(grades(
            grade("Fixture 1", grade = "90", credits = "2").put("points", "3"),
            grade("Fixture 2", grade = "60", credits = "0").put("points", "0"),
            grade("Fixture 3", grade = "NaN", credits = "5").put("points", "Infinity")
        ))
        assertEquals(80.0, gradeMean(rows, false)!!, 0.00001)
        assertEquals(2.0, gradeMean(rows, true)!!, 0.00001)
        assertNull(gradeMean(rows.takeLast(1), false))
    }

    @Test fun existingTimeResultAcceptsEmptyAndPreservesOrderAndStringCapacityRules() {
        val empty = parseAnswer(JSONObject().put("available", JSONArray()), "time")
        assertEquals(emptyList<Pair<String, String>>(), empty.free)
        assertFalse(empty.more)
        val reply = JSONObject().put("more", "true").put("available", JSONArray(listOf(
            JSONObject().put("name", "  Room B ").put("capacity", 10),
            JSONObject().put("name", "Room A").put("capacity", "8"),
            JSONObject().put("name", "Room C").put("capacity", JSONObject.NULL)
        )))
        val output = parseAnswer(reply, "time")
        assertEquals(listOf("Room B" to "", "Room A" to "8", "Room C" to ""), output.free)
        assertTrue(output.more)
    }

    @Test fun roomSchedulePreservesSevenBooleanDaysAndRejectsMalformedData() {
        val days = listOf(false, true, false, true, false, true, false)
        val row = JSONObject().put("period", "Fixture period 2").put("unavailable", JSONArray(days))
        fun withRow(it: JSONObject) = JSONObject().put("schedule", JSONArray(listOf(it)))
        assertEquals(listOf("Fixture period 2" to days), parseAnswer(withRow(row), "room").schedule)
        assertThrows(IllegalArgumentException::class.java) {
            parseAnswer(withRow(JSONObject(row.toString()).put("unavailable", JSONArray(days.take(6)))), "room")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseAnswer(withRow(JSONObject(row.toString()).put("unavailable",
                JSONArray(listOf(true, false, true, false, true, false, "true")))), "room")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseAnswer(JSONObject().put("schedule", JSONArray()), "room")
        }
    }

    @Test fun gradesStatisticsContinueToUseOfficialCreditsAndPerCoursePoints() {
        val packet = org.json.JSONObject("""{"grades":[
          {"term":"2026-1","code":"b1001","name":"高数","grade":"92","points":"4.2","credits":"4"},
          {"term":"2026-1","code":"b1002","name":"英语","grade":"优秀","points":"4.5","credits":"3"},
          {"term":"2026-1","code":"b1003","name":"体育","grade":"55","points":"0","credits":"1"}
        ]}""")
        val rows = parseGrades(packet)
        assertEquals(84.6, gradeMean(rows,false)!!, 0.00001)
        assertEquals(3.7875, gradeMean(rows,true)!!, 0.00001)
    }

}
