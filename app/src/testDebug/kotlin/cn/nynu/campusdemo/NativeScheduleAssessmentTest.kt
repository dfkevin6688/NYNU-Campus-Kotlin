package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.core.model.AssessmentMeta
import cn.nynu.campusdemo.feature.timetable.matchNativeTimetableAssessment
import cn.nynu.campusdemo.feature.timetable.assessmentNameKey

class NativeScheduleAssessmentTest {
    private fun lesson(code: String, name: String) = JSONObject().put("code",code).put("name",name)
    private fun plan(code: String, name: String, method: String, credits: String = "2") =
        lesson(code,name).put("method",method).put("credits",credits).put("category","合成类别").put("hours","32")
    private fun input(rows: List<JSONObject>, plans: List<JSONObject>, term: String = "2026-1") =
        JSONObject().put("term","2026-1").put("courses",JSONArray(rows))
            .put("assessmentSource",JSONObject().put("term",term).put("plan",JSONArray(plans)))

    @Test fun codeTakesPrecedenceAndNoCodeMatchesOnlyEstablishedAlias() {
        val rows = listOf(lesson("FIXTURE11","与方案名不同"), lesson("","大学英语（ 三 ）"),
            lesson("OTHER","大学英语3"), lesson("","大学英语（四）"), lesson("","大学英语三提高"))
        val matched = matchNativeTimetableAssessment(input(rows,listOf(
            plan("fixture11","大学英语3","考试"),plan("fixture44","大学英语四","考察"))))
        assertEquals(setOf(0,1,3),matched.keys)
        assertEquals("考试",matched.getValue(0).method)
        assertEquals("fixture11",matched.getValue(1).code)
        assertEquals("考察",matched.getValue(3).method)
        assertEquals(AssessmentMeta("合成类别","2","32"),matched.getValue(1).meta)
    }

    @Test fun ambiguousKeysAreUnknownAndCompatibleDuplicatesKeepLegacyLastMetadata() {
        val matched = matchNativeTimetableAssessment(input(listOf(
            lesson("dup","甲"),lesson("","同名"),lesson("C3","丙")),listOf(
            plan("dup","甲","考试"),plan("dup","甲","考查"),
            plan("c1","同名","考查"),plan("c2","同名","考查"),
            plan("c3","丙","考试","2"),plan("c3","丙","考试","3"))))
        assertEquals(setOf(2),matched.keys)
        assertEquals("3",matched.getValue(2).meta.credits)
    }

    @Test fun malformedOrDifferentTermDoesNotBecomeSuccessfulEmptyAssessment() {
        val rows = listOf(lesson("c1","甲"))
        assertThrows(IllegalArgumentException::class.java) {
            matchNativeTimetableAssessment(input(rows,listOf(plan("c1","甲","考试")),"2026-2"))
        }
        assertThrows(IllegalArgumentException::class.java) { matchNativeTimetableAssessment(input(rows,emptyList())) }
        assertThrows(IllegalArgumentException::class.java) {
            matchNativeTimetableAssessment(input(rows,listOf(lesson("bad code","甲").put("method",false))))
        }
        val validUnmatched = matchNativeTimetableAssessment(input(rows,listOf(plan("c2","甲","考试"))))
        assertTrue(validUnmatched.isEmpty())
    }

    @Test fun normalizationAgreesWithBundledLegacyAliasWithoutInventingFuzzyMatches() {
        assertEquals("大学英语3",assessmentNameKey("\uFEFF大学英语（ 三\u00a0）"))
        assertEquals("大学日语6",assessmentNameKey("大学日语（６）"))
        assertEquals("大学英语三提高",assessmentNameKey("大学英语三 提高"))
        assertFalse(assessmentNameKey("大学英语（三）提高") == "大学英语3")
    }
}
