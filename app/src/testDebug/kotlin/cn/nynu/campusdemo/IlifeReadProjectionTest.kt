package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IlifeReadProjectionTest {
    private fun ok(value: Any? = null) = JSONObject().put("code", 0).put("data", value)

    @Test fun missingOrDeniedCodeCannotBeMistakenForReadableData() {
        for (root in listOf(
            JSONObject().put("msg", "synthetic").put("data", JSONObject()),
            JSONObject().put("code", -21).put("data", JSONArray()),
        )) {
            val expected = CampusServiceMessages.water(root.optInt("code", -999), root.optString("msg"))
            val replies = listOf(IlifeReadResponses.device(root), IlifeReadResponses.status(root),
                IlifeReadResponses.bills(root), IlifeReadResponses.score(root), IlifeReadResponses.billDetail(root))
            assertTrue(replies.all { it.issue == expected && it.data.length() == 0 })
        }
    }

    @Test fun explicitEmptyBillListIsSuccessButMissingListAndDetailAreDifferent() {
        val empty = IlifeReadResponses.bills(ok(JSONArray()))
        assertEquals("", empty.issue)
        assertEquals(0, empty.data.getJSONArray("bills").length())
        assertEquals("账单格式异常", IlifeReadResponses.bills(ok(JSONObject())).issue)
        assertEquals("账单格式异常", IlifeReadResponses.bills(ok(JSONArray().put(73))).issue)
        assertEquals("账单明细为空", IlifeReadResponses.billDetail(ok(JSONObject())).issue)
        val detail = IlifeReadResponses.billDetail(ok(JSONObject().put("bill", JSONObject().put("id", "fixture"))))
        assertEquals("", detail.issue)
        assertEquals("fixture", detail.data.getString("id"))
    }

    @Test fun absentDeviceAndUnknownOnlineStatusAreNotAddedDefaults() {
        assertEquals("{}", IlifeReadResponses.device(ok()).data.toString())
        val flags = IlifeReadResponses.status(ok())
        assertEquals("", flags.issue)
        assertTrue(flags.data.isNull("online"))
        assertTrue(flags.data.isNull("running"))
        assertFalse(flags.data.getBoolean("prepay"))
    }

    @Test fun syntheticallyMissingScoreIsNotConfusedWithARealZero() {
        assertEquals("暂时无法读取积分余额", IlifeReadResponses.score(ok()).issue)
        val zero = IlifeReadResponses.score(ok(JSONObject().put("accScoreRsp", JSONObject().put("score", 0))))
        assertEquals("", zero.issue)
        assertEquals(0, zero.data.getInt("score"))
    }

    @Test fun expenditurePreservesCallerStateExceptExplicitExpiredSessionAndCopiesSuccessfulValuesInOrder() {
        for (code in listOf(-21, -99, -7)) {
            val summary = JSONObject().put("loggedIn", true)
            val reply = JSONObject().put("code", code).put("msg", "synthetic")
            assertEquals(CampusServiceMessages.water(code, "synthetic"), IlifeReadResponses.todaySpend(summary, reply))
            assertEquals(code == -7, summary.getBoolean("loggedIn"))
        }
        val summary = JSONObject().put("loggedIn", true)
        val valid = ok().put("date", "2036-04-28").put("cents", 30L)
        assertEquals("", IlifeReadResponses.todaySpend(summary, valid))
        assertEquals(30L, summary.getLong("cents"))
        val incomplete = JSONObject().put("loggedIn", true)
        assertThrows(JSONException::class.java) {
            IlifeReadResponses.todaySpend(incomplete, ok().put("date", "2036-04-28"))
        }
        assertEquals("2036-04-28", incomplete.getString("date"))
        assertFalse(incomplete.has("cents"))
    }

    private fun row(ref: String, name: String?, score: Any = 9, limit: Int = 5, url: String = "") =
        JSONObject().put("refId", ref).put("name", name).put("score", score).put("limit", limit).put("url", url)

    @Test fun taskRowsKeepExistingCoercionWhitespaceOrderAndProtectiveFilters() {
        val payload = JSONArray().put("invalid")
            .put(row(" a ", null, "7", 4))
            .put(row("  ", "  ", 11, 5))
            .put(row("x", "权益阅读"))
            .put(row("y", "借贷提示"))
            .put(row("z", "贷款活动"))
            .put(row("skip", "带链接", url = " "))
            .put(row("skip", "无分", score = 0))
            .put(row("skip", "过多", score = 101))
            .put(row("", "无标识"))
        val visited = mutableListOf<String>()
        val visible = IlifeTaskPresentation.rows(payload) { ref -> visited += ref; 7 }
        assertEquals(listOf(" a ", "  "), visited)
        assertEquals(2, visible.tasks.length())
        val first = visible.tasks.getJSONObject(0)
        assertEquals("任务", first.getString("name"))
        assertEquals(" a ", first.getString("refId"))
        assertEquals(7, first.getInt("score"))
        assertEquals(4, first.getInt("done"))
        assertEquals("  ", visible.tasks.getJSONObject(1).getString("name"))
        assertEquals(5, visible.counts.getInt("  "))
    }

    @Test fun duplicateInputsStayOrderedWithLastVisibleCountAndNullIsAValidEmptyProjection() {
        val empty = IlifeTaskPresentation.rows(null) { error("not invoked") }
        assertEquals(0, empty.tasks.length())
        assertEquals(0, empty.counts.length())
        val duplicate = JSONArray().put(row("repeat", "one", limit = 7)).put(row("repeat", "two", limit = 2))
        val projected = IlifeTaskPresentation.rows(duplicate) { 5 }
        assertEquals(2, projected.tasks.length())
        assertEquals(5, projected.tasks.getJSONObject(0).getInt("done"))
        assertEquals(2, projected.tasks.getJSONObject(1).getInt("done"))
        assertEquals(2, projected.counts.getInt("repeat"))
    }

    @Test fun cooldownStatusUsesOnlyTheSelectedReadPathAndKeepsReadBeforeClock() {
        val locked = IlifeTaskPresentation.status({ true }, { 87L }, { error("locked") }, { error("locked") })
        assertTrue(locked.getBoolean("dayLocked"))
        assertEquals(87L, locked.getLong("wait"))
        val trace = mutableListOf<String>()
        val unlocked = IlifeTaskPresentation.status({ false }, { error("unlocked") },
            { trace += "last"; 1000L }, { trace += "clock"; 2000L })
        assertFalse(unlocked.getBoolean("dayLocked"))
        assertEquals(599000L, unlocked.getLong("wait"))
        assertEquals(listOf("last", "clock"), trace)
        assertEquals(0L, IlifeTaskPresentation.status({ false }, { error("unlocked") }, { 0L }, { 600001L }).getLong("wait"))
    }
}
