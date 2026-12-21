package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class HomeworkPortalAssignmentsTest {
    @Test fun projectionFeedsTheExistingPageCursorAndKeepsOnlyRealPendingWork() {
        val packet = JSONObject("""
          {"index":2,"more":true,"section":"实验班","assignmentFields":[
            {"title":"作业甲","rawStatus":"Ｔｏ  Ｂｅ　Ｓｕｂｍｉｔｔｅｄ","workId":"11","due":"明天截止","deadline":"2026-12-16 21:00"},
            {"title":"已交","rawStatus":"已提交"},
            {"title":"逾期","rawStatus":"未交","workId":"12","due":"已截止","deadline":""},
            {"title":"作业乙","rawStatus":"打回重做","workId":"","due":"","deadline":""}
          ]}
        """.trimIndent())
        val normalized = HomeworkPortalAssignments.normalize(packet)
        val rows = normalized.getJSONArray("pending")
        assertEquals(2,rows.length())
        val a = rows.getJSONObject(0)
        assertEquals("待提交",a.getString("status"))
        assertEquals("11",a.getString("key"))
        assertEquals("实验班",a.getString("section"))
        assertEquals("作业乙",rows.getJSONObject(1).getString("key"))
        val state = HomeworkReadState()
        val course = JSONObject().put("url","https://mooc1.chaoxing.com/example").put("name","课程例")
        assertEquals(3,HomeworkSyncReadback.acceptPage(state,course,normalized,null,false){ "1" })
        assertEquals(2,state.previousPage)
    }

    @Test fun unexpectedProviderShapeDoesNotBecomeSuccessfulEmptyWork() {
        val result = HomeworkPortalAssignments.normalize(JSONObject("""{"assignmentFields":[{"title":"a","rawStatus":"未交","workId":null}],"index":1,"more":false,"section":""}"""))
        assertTrue(result.has("error"));assertFalse(result.has("pending"))
        val knownEmpty = HomeworkPortalAssignments.normalize(JSONObject("""{"assignmentFields":[],"index":1,"more":false,"section":""}"""))
        assertEquals(0,knownEmpty.getJSONArray("pending").length())
        val login = JSONObject("""{"login":true}""")
        assertSame(login,HomeworkPortalAssignments.normalize(login))
    }
}
