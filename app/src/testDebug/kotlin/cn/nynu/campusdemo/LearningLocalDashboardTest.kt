package cn.nynu.campusdemo

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.LearningTerm
import cn.nynu.campusdemo.feature.learning.localLearningDashboard

class LearningLocalDashboardTest {
    private val start = LocalDate.parse("2026-09-07")
    private val day = LocalDate.parse("2026-12-15")
    private val term = LearningTerm(start, listOf("Fixture course"))

    private fun snapshot(scope: String = "open", sourceStart: String = start.toString(), include: Boolean = true): JSONObject {
        val rows = JSONArray()
        if (include) rows.put(JSONObject().put("course","Fixture course").put("title","Same-session synthetic task")
            .put("courseId","fixture-a").put("due","2026-12-15 22:30").put("status","未提交")
            .put("selectionTerm",start.toString()))
        return JSONObject().put("scope",scope).put("connected",true)
            .put("homework",JSONObject().put("start",sourceStart).put("items",rows).put("synced",1))
    }

    @Test fun sameSessionRetainsItsLocalTaskAndRecomputesCampusDueTag() {
        val display = localLearningDashboard(snapshot().toString(),"open","fixture-owner",true,term,day)
        assertTrue(display.getBoolean("ready"))
        val row = display.getJSONArray("items").getJSONObject(0)
        assertEquals("Same-session synthetic task",row.getString("title"))
        assertEquals("今天截止",row.getString("tag"))
        val tomorrow = localLearningDashboard(snapshot().toString(),"open","fixture-owner",true,term,day.plusDays(1))
        assertFalse(tomorrow.getJSONArray("items").getJSONObject(0).getBoolean("hot"))
    }

    @Test fun notConfirmedOrOldGenerationCannotExhibitTasks() {
        val raw = snapshot().toString()
        for (display in listOf(
            localLearningDashboard(raw,"other","fixture-owner",true,term,day),
            localLearningDashboard(raw,"open","",true,term,day),
            localLearningDashboard(raw,"open","fixture-owner",false,term,day),
            localLearningDashboard(raw,"","fixture-owner",true,term,day),
            localLearningDashboard("{invalid","open","fixture-owner",true,term,day),
            localLearningDashboard("{\"connected\":true,\"items\":[{\"title\":\"forbidden\"}]}",
                "open","fixture-owner",true,term,day)
        )) {
            assertFalse(display.getBoolean("ready"))
            assertEquals(0,display.getJSONArray("items").length())
        }
    }

    @Test fun differentTermOrDamagedSnapshotIsNotEquivalentToConfirmedEmpty() {
        val empty = localLearningDashboard(snapshot(include=false).toString(),"open","fixture-owner",true,term,day)
        val old = localLearningDashboard(snapshot(sourceStart="2026-02-01").toString(),"open","fixture-owner",true,term,day)
        val broken = snapshot().apply { getJSONObject("homework").put("items","malformed") }
        assertTrue(empty.getBoolean("ready"))
        assertEquals(0,empty.getJSONArray("items").length())
        assertTrue(old.getBoolean("connected"))
        assertFalse(old.getBoolean("ready"))
        assertFalse(localLearningDashboard(broken.toString(),"open","fixture-owner",true,term,day).getBoolean("ready"))
    }
}
