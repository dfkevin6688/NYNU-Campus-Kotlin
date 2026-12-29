package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.academic.Academic
import cn.nynu.campusdemo.feature.academic.AcademicPage
import cn.nynu.campusdemo.feature.academic.parseGrades
import cn.nynu.campusdemo.feature.academic.decodeAcademic
import cn.nynu.campusdemo.feature.academic.encodeGrades
import cn.nynu.campusdemo.feature.academic.gradeMean
import cn.nynu.campusdemo.feature.academic.parseAnswer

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

    @Test fun officialLabelsAndOldCacheDecodeToTheSameRowsAndOnlySplitFieldsAreStored() {
        val report = grades(
            JSONObject("""{"term":"2026-1","course":" ［Ba1001］　高等数学 ","points":"4.2","notes":" 重修 "}"""),
            JSONObject("""{"term":"2026-2","course":"[bA1002] 大学英语(一)","earned":"3"}"""),
        )
        val cached = grades(
            JSONObject("""{"term":"2026-1","code":"ba1001","name":"高等数学","points":"4.2","notes":"重修"}"""),
            JSONObject("""{"term":"2026-2","code":"ba1002","name":"大学英语(一)","earned":"3"}"""),
        )
        val rows = decodeAcademic(AcademicPage(Academic.Grades), report).grades
        assertEquals(parseGrades(cached), rows)
        val storage = encodeGrades(rows)
        assertFalse(storage.getJSONObject(0).has("course"))
        assertEquals("ba1001", storage.getJSONObject(0).getString("code"))
        assertEquals("高等数学", storage.getJSONObject(0).getString("name"))
        assertEquals(rows, parseGrades(JSONObject().put("grades", storage)))
        assertEquals("", parseGrades(grades(grade("旧缓存课程"))).single().code)
    }

    @Test fun rawOfficialLabelRequiresBothCourseCodeAndName() {
        for (badLabel in listOf("高等数学", "[] 高等数学", "［B1001］　", "[B-1] 高等数学", "")) {
            val packet = grades(JSONObject().put("term", "2026-1").put("course", badLabel))
            assertThrows(IllegalStateException::class.java) { parseGrades(packet) }
        }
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
