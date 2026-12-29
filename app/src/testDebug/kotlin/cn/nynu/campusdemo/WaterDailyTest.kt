package cn.nynu.campusdemo

import org.json.*
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.water.waterDaily

class WaterDailyTest {
    private val day = LocalDate.of(2024, 1, 15); private val start = day.atStartOfDay(campusZone).toInstant().toEpochMilli(); private val next = day.plusDays(1).atStartOfDay(campusZone).toInstant().toEpochMilli()
    @Test fun aggregatesDedupesAndStopsAtYesterday() {
        val pages = mapOf(
            1 to page(row("a", start + 10 * 3600_000, 1.23), row("b", start + 9 * 3600_000 + 30 * 60_000, 2.00), row("a", start + 9 * 3600_000, 9.99)),
            2 to page(row("c", (start + 8 * 3600_000) / 1000, 0.10), row("d", start + 7 * 3600_000, 0.20), row("e", start - 1, 5.00))
        )
        val res = waterDaily(day) { pages[it] ?: page() }
        assertEquals(0, res.getInt("code")); assertEquals("2024-01-15", res.getString("date")); assertEquals(353L, res.getLong("cents"))
    }
    @Test fun returnsNonZeroReplyUnchanged() {
        var calls = 0; val reply = JSONObject().put("code", 7).put("msg", "bad")
        val res = waterDaily(day) { calls++; reply }
        assertEquals(1, calls); assertEquals(7, res.getInt("code")); assertEquals("bad", res.getString("msg"))
    }
    @Test fun rejectsFutureTime() {
        val res = waterDaily(day) { if (it == 1) page(row("a", next, 1.0), row("b", start + 10 * 3600_000, 1.0), row("c", start + 9 * 3600_000, 1.0)) else page() }
        assertEquals(-999, res.getInt("code")); assertEquals("账单时间异常", res.getString("msg"))
    }
    @Test fun rejectsMissingPayment() {
        val res = waterDaily(day) { if (it == 1) page(row("a", start + 10 * 3600_000, 1.0), row("b", start + 9 * 3600_000, null), row("c", start + 8 * 3600_000, 1.0)) else page() }
        assertEquals(-999, res.getInt("code")); assertEquals("账单金额不完整", res.getString("msg"))
    }
    @Test fun incompleteAfterTwentyFullPages() {
        val res = waterDaily(day) { p -> val base = start + 23 * 3600_000; if (p <= 20) page(*Array(3) { j -> row("p$p-$j", base - ((p - 1) * 3 + j) * 60_000L, 1.0) }) else page() }
        assertEquals(-999, res.getInt("code")); assertEquals("今日账单尚未读取完整", res.getString("msg"))
    }
    private fun row(id: String?, ctime: Long, payment: Any? = null) = JSONObject().put("id", id).put("ctime", ctime).apply { if (payment != null) put("payment", payment) }
    private fun page(vararg rows: JSONObject) = JSONObject().put("code", 0).put("data", JSONArray().apply { rows.forEach { put(it) } })
}
