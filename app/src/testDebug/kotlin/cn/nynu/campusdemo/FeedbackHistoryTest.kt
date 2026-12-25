package cn.nynu.campusdemo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedbackHistoryTest {
    @Test
    fun mineEndpointStaysOnConfiguredOrigin() {
        assertEquals("https://service.example/nynu/v1/suggestions/mine", feedbackMineEndpoint("https://service.example/nynu/"))
        assertNull(feedbackMineEndpoint("http://service.example"))
        assertNull(feedbackMineEndpoint(""))
    }

    @Test
    fun parsesItemsAndMapsStatuses() {
        val body = """{"items":[
            {"id":"a","received":"2026-12-25T17:45:00+08:00","category":"issue","message":"少了一张图","status":"pending","images":3},
            {"id":"b","received":"2026-12-24T09:05:00+08:00","category":"feature","message":"","status":"cancelled","images":0},
            {"id":"c","received":"2026-12-23T10:00:00+08:00","category":"improvement","message":"旧反馈","status":"handled","images":1}
        ]}"""
        val list = parseFeedbackHistory(body)!!
        assertEquals(3, list.size)
        assertEquals(FeedbackRecord("a", "issue", "少了一张图", "2026-12-25T17:45:00+08:00", "pending", 3), list[0])
        assertEquals("cancelled", list[1].status)
        assertEquals("handled", list[2].status)
        assertNull(parseFeedbackHistory("not json"))
        assertNull(parseFeedbackHistory("{}"))
        assertNull(parseFeedbackHistory("""{"items":[{"id":"a","category":"unknown"}]}"""))
        assertNull(parseFeedbackHistory("""{"items":[{"id":"","category":"issue"}]}"""))
    }

    @Test
    fun labelsAndTimeAreReadable() {
        assertEquals("新增功能", feedbackCategoryLabel("feature"))
        assertEquals("问题反馈", feedbackCategoryLabel("issue"))
        assertEquals("待处理", feedbackStatusLabel("pending"))
        assertEquals("已处理", feedbackStatusLabel("handled"))
        assertEquals("已撤销", feedbackStatusLabel("cancelled"))
        assertEquals("2026-12-25 17:45", formatFeedbackTime("2026-12-25T17:45:00+08:00"))
        assertEquals("未知", formatFeedbackTime("未知"))
    }

    @Test
    fun duplicateMatchesNormalizedStandingSubmissionsOnly() {
        val items = listOf(
            FeedbackRecord("a", "issue", "首页  偶尔\n空白", "2026-12-25T17:45:00+08:00", "pending", 0),
            FeedbackRecord("b", "feature", "夜间模式", "2026-12-24T09:00:00+08:00", "cancelled", 0),
        )
        assertEquals("a", findDuplicateFeedback(items, " 首页 偶尔 空白 ")?.id)
        assertNull(findDuplicateFeedback(items, "夜间模式"))
        assertNull(findDuplicateFeedback(items, "别的"))
        assertNull(findDuplicateFeedback(items, "   "))
        assertNull(findDuplicateFeedback(emptyList(), "首页偶尔空白"))
    }
}
