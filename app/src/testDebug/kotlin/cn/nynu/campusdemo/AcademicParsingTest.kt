package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.assertThrows
import cn.nynu.campusdemo.feature.academic.GradeRow
import cn.nynu.campusdemo.feature.academic.PlanRow
import cn.nynu.campusdemo.feature.academic.StudyPlan
import cn.nynu.campusdemo.feature.academic.parseGrades
import cn.nynu.campusdemo.feature.academic.gradeMean
import cn.nynu.campusdemo.feature.academic.parsePlan
import cn.nynu.campusdemo.feature.academic.normalizePlanDirection
import cn.nynu.campusdemo.feature.academic.referenceTerms

class AcademicParsingTest {

    private fun gradeJson(
        term: String = "2026-1",
        code: String = "C1",
        name: String = "Math",
        grade: String = "90",
        credits: String = "3",
        earned: String = "3",
        points: String = "4.0",
        creditPoints: String = "12",
        method: String = "Exam",
        enrollment: String = "2026",
        category: String = "Major",
        notes: String = ""
    ): JSONObject = JSONObject().apply {
        put("term", term); put("code", code); put("name", name); put("grade", grade)
        put("credits", credits); put("earned", earned); put("points", points)
        put("creditPoints", creditPoints); put("method", method)
        put("enrollment", enrollment); put("category", category); put("notes", notes)
    }

    private fun planRow(
        term: String = "2026-1",
        code: String = "C1",
        name: String = "Math",
        credits: String = "3",
        method: String = "Exam",
        category: String = "Major",
        hours: String = "48"
    ): JSONObject = JSONObject().apply {
        put("term", term); put("code", code); put("name", name)
        put("credits", credits); put("method", method)
        put("category", category); put("hours", hours)
    }

    private fun planJson(
        year: Int = 2024,
        major: String = "CS",
        courses: JSONArray = JSONArray().put(planRow()),
        seniorYear: Int = 2020,
        reference: JSONArray = JSONArray(),
        practiceIssue: String = "",
        seniorIssue: String = ""
    ): JSONObject = JSONObject().apply {
        put("year", year); put("major", major); put("courses", courses)
        put("seniorYear", seniorYear); put("reference", reference)
        put("practiceIssue", practiceIssue); put("seniorIssue", seniorIssue)
    }

    // ---------- parseGrades ----------

    @Test
    fun parseGrades_validRows_success() {
        val arr = JSONArray().put(gradeJson()).put(gradeJson(code = "C2", name = "Physics"))
        val obj = JSONObject().put("grades", arr)
        val rows = parseGrades(obj)
        assertEquals(2, rows.size)
        assertEquals("Math", rows[0].name)
        assertEquals("Physics", rows[1].name)
    }

    @Test
    fun parseGrades_emptyGrades_throws() {
        assertThrows(Exception::class.java) { parseGrades(JSONObject().put("grades", JSONArray())) }
        assertThrows(Exception::class.java) { parseGrades(JSONObject()) }
    }

    @Test
    fun parseGrades_badTermOrName_throws() {
        assertThrows(Exception::class.java) {
            parseGrades(JSONObject().put("grades", JSONArray().put(gradeJson(term = "2026"))))
        }
        assertThrows(Exception::class.java) {
            parseGrades(JSONObject().put("grades", JSONArray().put(gradeJson(name = ""))))
        }
        // 边界：其余字段可空串
        val rows = parseGrades(JSONObject().put("grades", JSONArray().put(
            gradeJson(code = "", credits = "", grade = "", points = "")
        )))
        assertEquals("", rows[0].code)
        assertEquals("", rows[0].credits)
    }

    // ---------- gradeMean ----------

    @Test
    fun gradeMean_weightedByCredits() {
        val rows = listOf(
            GradeRow("2026-1", "C1", "A", "90", "4", "4", "4.0", "16", "Exam", "2026", "Major", ""),
            GradeRow("2026-1", "C2", "B", "80", "1", "1", "3.0", "3", "Exam", "2026", "Major", "")
        )
        // 数字成绩均值：(90*4 + 80*1)/5 = 88
        assertEquals(88.0, gradeMean(rows, points = false)!!, 0.001)
        // 绩点均值：(4.0*4 + 3.0*1)/5 = 3.8
        assertEquals(3.8, gradeMean(rows, points = true)!!, 0.001)
    }

    @Test
    fun gradeMean_zeroCreditsWeightOne_andMissingReturnsNull() {
        val rows = listOf(
            GradeRow("2026-1", "C1", "A", "90", "0", "0", "4.0", "0", "Exam", "2026", "Major", ""),
            GradeRow("2026-1", "C2", "B", "80", "", "", "", "", "Exam", "2026", "Major", "")
        )
        // 权重都视为1：(90+80)/2 = 85
        assertEquals(85.0, gradeMean(rows, points = false)!!, 0.001)
        // 无数字绩点（等级制）返回null
        val gradeOnly = listOf(
            GradeRow("2026-1", "C1", "A", "优秀", "3", "3", "", "", "Exam", "2026", "Major", "")
        )
        assertNull(gradeMean(gradeOnly, points = false))
        assertNull(gradeMean(gradeOnly, points = true))
        assertNull(gradeMean(emptyList(), points = false))
    }

    // ---------- parsePlan ----------

    @Test
    fun parsePlan_validPlan_success() {
        val obj = planJson()
        val plan = parsePlan(JSONObject().put("curriculum", obj))
        assertEquals(2024, plan.year)
        assertEquals("CS", plan.major)
        assertEquals(1, plan.courses.size)
        assertTrue(plan.reference.isEmpty())
    }

    @Test
    fun parsePlan_normalizesDirectionAtTheKotlinBoundary_andKeepsLegacyCacheCompatible() {
        val base = planJson()
        assertNull(normalizePlanDirection(null, "计算机科学"))
        assertNull(normalizePlanDirection("", "计算机科学"))
        assertEquals("人工智能", normalizePlanDirection("[01] 人工智能", "计算机科学"))
        assertNull(normalizePlanDirection("--请选择方向--", "计算机科学"))
        assertNull(normalizePlanDirection("全部方向", "计算机科学"))
        assertNull(normalizePlanDirection("计算机科学", "计算机科学"))
        assertNull(normalizePlanDirection("人工智能", "计算机科学（人工智能）"))
        assertNull(normalizePlanDirection("x".repeat(121), "计算机科学"))
        assertEquals("人工智能", parsePlan(JSONObject().put("curriculum",
            base.put("direction", "[01] 人工智能"))).direction)
        assertEquals("人工智能", parsePlan(JSONObject().put("curriculum",
            base.put("direction", "人工智能"))).direction)
    }

    @Test
    fun parsePlan_referenceFallbackToSenior() {
        val senior = JSONArray().put(planRow(term = "2020-1", name = "Senior1"))
        val obj = planJson(reference = JSONArray(), seniorYear = 2020).apply {
            put("senior", senior)
        }
        val plan = parsePlan(JSONObject().put("curriculum", obj))
        assertEquals(1, plan.reference.size)
        assertEquals("Senior1", plan.reference[0].name)
    }

    @Test
    fun parsePlan_missingFlags_andBadInput() {
        val obj = planJson(practiceIssue = "no practice", seniorIssue = "no senior")
        val plan = parsePlan(JSONObject().put("curriculum", obj))
        assertTrue(plan.practiceMissing)
        assertTrue(plan.seniorMissing)

        // 空 courses 或非法 term 抛异常
        assertThrows(Exception::class.java) { parsePlan(JSONObject().put("curriculum", planJson(courses = JSONArray()))) }
        assertThrows(Exception::class.java) {
            parsePlan(JSONObject().put("curriculum", planJson(courses = JSONArray().put(planRow(term = "bad")))))
        }
        assertThrows(Exception::class.java) {
            parsePlan(JSONObject().put("curriculum", planJson(courses = JSONArray().put(planRow(name = "")))))
        }
    }

    // ---------- referenceTerms ----------

    @Test
    fun referenceTerms_mapsByGradeDiff_andSkipsExisting() {
        val plan = StudyPlan(
            year = 2024,
            major = "CS",
            courses = listOf(
                PlanRow("2026-1", "C1", "Math", "3", "Exam", "Major", "48"),
                PlanRow("2025-2", "C2", "Phys", "3", "Exam", "Major", "48")
            ),
            seniorYear = 2020,
            reference = listOf(
                PlanRow("2020-1", "S1", "SeniorFall", "3", "Exam", "Major", "48"),
                PlanRow("2020-2", "S2", "SeniorSpring", "3", "Exam", "Major", "48")
            ),
            practiceMissing = false,
            seniorMissing = false
        )
        val map = referenceTerms(plan)
        // 年级差 4，2020-1 -> 2024-1, 2020-2 -> 2024-2；均不与已有学期冲突
        assertNotNull(map["2024-1"])
        assertNotNull(map["2024-2"])
        assertEquals("SeniorFall", map["2024-1"]!![0].name)
        // 跳过已有学期：courses 含 2026-1、2025-2，若参考映射到这些应被跳过
        val plan2 = plan.copy(
            reference = listOf(
                PlanRow("2022-1", "S1", "X", "3", "Exam", "Major", "48"),
                PlanRow("2020-2", "S2", "Y", "3", "Exam", "Major", "48")
            )
        )
        val map2 = referenceTerms(plan2)
        assertEquals(setOf("2024-2"), map2.keys)
    }
}
