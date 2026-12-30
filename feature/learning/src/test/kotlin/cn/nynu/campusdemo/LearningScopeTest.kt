package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.learningScope
import cn.nynu.campusdemo.feature.learning.learningChoices

class LearningScopeTest {

    @Test
    fun learningScopeNormalFlow() {
        val input = JSONObject()
            .put("start", "2024-2025-1")
            .put("trusted", true)
            .put("names", JSONArray(listOf("Math", "Physics", "Math", "")))
            .put("full", true)
            .put("catalog", false)
        val out = JSONObject(learningScope(input))
        assertEquals("2024-2025-1", out.getString("start"))
        val names = out.getJSONArray("names")
        assertEquals(2, names.length())
        assertEquals("Math", names.getString(0))
        assertEquals("Physics", names.getString(1))
        assertTrue(out.getBoolean("full"))
        assertFalse(out.getBoolean("catalog"))
        assertFalse(out.has("selected"))
    }

    @Test
    fun learningScopeEmptyWhenNothingMeaningful() {
        val input = JSONObject()
            .put("start", "")
            .put("trusted", true)
            .put("names", JSONArray(listOf("Math")))
            .put("full", false)
            .put("catalog", false)
        assertEquals("", learningScope(input))
    }

    @Test
    fun learningScopeValidPickIncludesEmptySelected() {
        val pick = JSONObject()
            .put("start", "S1")
            .put("selected", JSONArray())
            .put("known", JSONArray())
        val input = JSONObject()
            .put("start", "S1")
            .put("trusted", false)
            .put("names", JSONArray())
            .put("full", false)
            .put("catalog", false)
            .put("pick", pick)
        val out = JSONObject(learningScope(input))
        assertEquals("S1", out.getString("start"))
        assertTrue(out.has("selected"))
        assertEquals(0, out.getJSONArray("selected").length())
    }


    @Test
    fun learningChoicesNormalWithPick() {
        val rows = JSONArray()
            .put(JSONObject().put("id", "1:1").put("name", "Class A").put("suggested", true).put("starts", "第1周"))
            .put(JSONObject().put("id", "1:2").put("name", "Class B").put("suggested", false).put("starts", "第2周"))
            .put(JSONObject().put("id", "").put("name", "Unknown").put("suggested", true).put("starts", "第3周"))
            .put(JSONObject().put("id", "1:3").put("name", "Class C").put("suggested", false))
        val pick = JSONObject()
            .put("selected", JSONArray(listOf("1:1")))
            .put("known", JSONArray(listOf("1:2")))
        val result = learningChoices(rows, pick)
        assertEquals(4, result.length())

        val out0 = result.getJSONObject(0)
        assertEquals("1:1", out0.getString("id"))
        assertEquals("Class A", out0.getString("name"))
        assertTrue(out0.getBoolean("checked"))
        assertEquals("第1周 · 新出现", out0.getString("info"))

        val out1 = result.getJSONObject(1)
        assertEquals("1:2", out1.getString("id"))
        assertEquals("Class B", out1.getString("name"))
        assertFalse(out1.getBoolean("checked"))
        assertEquals("第2周", out1.getString("info"))

        val out2 = result.getJSONObject(2)
        assertEquals("", out2.getString("id"))
        assertEquals("Unknown", out2.getString("name"))
        assertFalse(out2.getBoolean("checked"))
        assertEquals("学习通未提供可识别的班级编号", out2.getString("info"))

        val out3 = result.getJSONObject(3)
        assertEquals("1:3", out3.getString("id"))
        assertEquals("Class C", out3.getString("name"))
        assertFalse(out3.getBoolean("checked"))
        assertEquals("新出现", out3.getString("info"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun learningChoicesInvalidIdThrows() {
        val rows = JSONArray().put(JSONObject().put("id", "abc").put("name", "X"))
        learningChoices(rows, null)
    }

    @Test(expected = IllegalArgumentException::class)
    fun learningChoicesInvalidNameThrows() {
        val rows = JSONArray().put(JSONObject().put("id", "1:1").put("name", ""))
        learningChoices(rows, null)
    }

    @Test fun staleSelectionAndUntrustedTimetableAreIgnored() {
        val pick = JSONObject().put("start","previous").put("known", JSONArray()).put("selected",JSONArray())
        val scope = JSONObject().put("start","T").put("trusted",false)
            .put("names",JSONArray().put("旧课")).put("pick", pick)
        assertEquals("", learningScope(scope))
        scope.put("start","")
        pick.put("start","")
        assertEquals("", learningScope(scope))
    }
}
