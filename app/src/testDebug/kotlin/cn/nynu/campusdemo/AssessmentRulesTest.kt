package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.assessmentRules
import cn.nynu.campusdemo.feature.learning.assessmentProposal

class AssessmentRulesTest {

    @Test
    fun assessmentRulesRuleCountBoundaries() {
        val term = "2024-1"
        val emptyResult = assessmentRules(term, reply(term, JSONArray()))
        assertNotNull(emptyResult)
        assertTrue(emptyResult!!.isEmpty())

        val maxRules = 1 shl 12
        val maxArray = JSONArray()
        var i = 0
        while (i < maxRules) {
            maxArray.put(rule("c$i", if (i % 2 == 0) "考试" else "考查"))
            i++
        }
        val maxResult = assessmentRules(term, reply(term, maxArray))
        assertNotNull(maxResult)
        val accepted = maxResult!!
        assertEquals(maxRules, accepted.size)
        assertEquals("考试", accepted["c0"])
        assertEquals("考查", accepted["c1"])

        val overflowArray = JSONArray()
        i = 0
        while (i <= maxRules) {
            overflowArray.put(rule("o$i", "考试"))
            i++
        }
        assertNull(assessmentRules(term, reply(term, overflowArray)))
    }

    @Test
    fun assessmentRulesCourseBoundaries() {
        val term = "2024-2"
        val maxCourseLength = 1 shl 6
        val maxCourse = "a".repeat(maxCourseLength)
        val maxResult = assessmentRules(term, replyOf(term, rule(maxCourse, "考试")))
        assertNotNull(maxResult)
        assertEquals("考试", maxResult!![maxCourse.lowercase()])

        val minResult = assessmentRules(term, replyOf(term, rule("A", "考查")))
        assertNotNull(minResult)
        assertEquals("考查", minResult!!["a"])

        assertNull(assessmentRules(term, replyOf(term, rule("a".repeat(maxCourseLength + 1), "考试"))))
        assertNull(assessmentRules(term, replyOf(term, rule("", "考试"))))
        assertNull(assessmentRules(term, replyOf(term, rule("abc$", "考试"))))
        assertNull(assessmentRules(term, replyOf(term, rule("abc", "测试"))))
    }

    @Test
    fun assessmentRulesTermBoundaries() {
        val valid = assessmentRules("2024-1", replyOf("2024-1", rule("A", "考试")))
        assertNotNull(valid)
        assertEquals("考试", valid!!["a"])

        assertNull(assessmentRules("2024-3", replyOf("2024-3", rule("A", "考试"))))
        assertNull(assessmentRules("2024-0", replyOf("2024-0", rule("A", "考试"))))
        assertNull(assessmentRules("2024-11", replyOf("2024-11", rule("A", "考试"))))
        assertNull(assessmentRules("024-1", replyOf("024-1", rule("A", "考试"))))
        assertNull(assessmentRules("2024-1", replyOf("2024-2", rule("A", "考试"))))
        assertNull(assessmentRules("2024-2", replyOf("2024-1", rule("A", "考试"))))
    }

    @Test
    fun assessmentRulesDuplicateAndMalformedBoundaries() {
        val term = "2024-1"
        val duplicateSame = replyOf(
            term,
            rule("Ab", "考试"),
            rule("aB", "考试")
        )
        val map = assessmentRules(term, duplicateSame)
        assertNotNull(map)
        val accepted = map!!
        assertEquals(1, accepted.size)
        assertEquals("考试", accepted["ab"])

        assertNull(assessmentRules(term, replyOf(term, rule("Ab", "考试"), rule("aB", "考查"))))
        assertNull(assessmentRules(term, replyOf(term, rule("Ab", "考试"), rule("Ab", "考查"))))
        assertNull(assessmentRules(term, replyOf(term, rule("Ab", "考试"), JSONObject().put("course", "Ab"))))
        assertNull(assessmentRules(term, replyOf(term, rule("Ab", "考试"), JSONObject().put("method", "考试"))))
        assertNull(assessmentRules(term, replyOf(term, rule("Ab", "考试"), JSONObject().put("course", 1).put("method", "考试"))))
    }

    @Test
    fun assessmentProposalBoundaries() {
        val term = "2024-2"
        val code = "Ab_9-Z"
        val proposal = assessmentProposal(term, code, "考试")
        assertNotNull(proposal)
        val result = proposal!!
        assertEquals(3, result.length())
        assertEquals(term, result.getString("term"))
        assertEquals(code, result.getString("course"))
        assertEquals("考试", result.getString("method"))

        val proposal1 = assessmentProposal("2024-1", "A", "考查")
        assertNotNull(proposal1)
        assertEquals("A", proposal1!!.getString("course"))

        val maxCourseLength = 1 shl 6
        val maxCode = "A".repeat(maxCourseLength)
        val maxProposal = assessmentProposal(term, maxCode, "考查")
        assertNotNull(maxProposal)
        val maxResult = maxProposal!!
        assertEquals(3, maxResult.length())
        assertEquals(maxCode, maxResult.getString("course"))

        assertNull(assessmentProposal(term, "A".repeat(maxCourseLength + 1), "考试"))
        assertNull(assessmentProposal(term, "", "考试"))
        assertNull(assessmentProposal(term, "abc$", "考试"))
        assertNull(assessmentProposal(term, "abc", "测试"))
        assertNull(assessmentProposal("2024-3", "abc", "考试"))
    }
}

private fun rule(course: String, method: String): JSONObject =
    JSONObject().put("course", course).put("method", method)

private fun reply(term: String, rules: JSONArray): JSONObject =
    JSONObject().put("term", term).put("rules", rules)

private fun replyOf(term: String, vararg rules: JSONObject): JSONObject {
    val array = JSONArray()
    for (rule in rules) {
        array.put(rule)
    }
    return reply(term, array)
}
