package cn.nynu.campusdemo

import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LegacyWaterDailyTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.of(2030, 2, 1)
    private val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
    private val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    private fun row(id: Any, at: Any, paid: Any): JSONObject =
        JSONObject().put("id", id).put("ctime", at).put("payment", paid)

    private fun page(vararg rows: Any): JSONObject =
        JSONObject().put("code", 0).put("data", JSONArray(rows.toList()))

    @Test fun pagesKeepLegacyWhitespaceIDsOnTheWholeDayAndSkipDuplicatePayloads() {
        val calls = mutableListOf<Int>()
        val result = LegacyWaterDaily.calculate(day, zone) { index ->
            calls += index
            when (index) {
                1 -> page(row("  ", (start + 5000) / 1000, "0.01"),
                    row(JSONObject.NULL, start + 3000, 0.025),
                    row("", start + 2000, 0.025))
                2 -> page(row("  ", "unreadable", "unreadable"),
                    row("older", start - 1, "not required"),
                    "not reached after yesterday")
                else -> error("unexpected page")
            }
        }
        assertEquals(listOf(1, 2), calls)
        assertEquals(0, result.getInt("code"))
        assertEquals("2030-02-01", result.getString("date"))
        assertEquals(7L, result.getLong("cents"))
    }

    @Test fun sameTimestampAllowedUntilExclusiveAndRowsTruncateToLongBeforeConversion() {
        val result = LegacyWaterDaily.calculate(day, zone) {
            page(row("a", start, 0.02), row("b", (start / 1000) + 0.9, 0.03))
        }
        assertEquals(5, result.getInt("cents"))
        val cutoff = LegacyWaterDaily.calculate(day, zone) { page(row("a", end, 0.03)) }
        assertEquals("账单时间异常", cutoff.getString("msg"))
    }

    @Test fun refusesOutOfOrderAndIncompleteAmountsWithoutShowingPartialTotals() {
        val time = LegacyWaterDaily.calculate(day, zone) {
            page(row(1, start + 1, 10), row(2, start + 2, 11))
        }
        val money = LegacyWaterDaily.calculate(day, zone) {
            page(row(1, start + 2, 10), row(2, start + 1, "NaN"))
        }
        assertEquals("账单时间异常", time.getString("msg"))
        assertEquals("账单金额不完整", money.getString("msg"))
        assertFalse(time.has("cents"))
        assertFalse(money.has("cents"))
    }

    @Test fun maximumOfTwentyPagesAndExplicitEmptyHasZero() {
        var called = 0
        val incomplete = LegacyWaterDaily.calculate(day, zone) {
            called++
            page(row("", start, 1), row("", start, 1), row("", start, 1))
        }
        assertEquals(20, called)
        assertEquals("今日账单尚未读取完整", incomplete.getString("msg"))
        assertFalse(incomplete.has("cents"))
        assertEquals(0, LegacyWaterDaily.calculate(day, zone) { page() }.getInt("cents"))
    }

    @Test fun doesNotRewriteUpstreamErrorOrChangeCompatibilityParseFailure() {
        val upstream = JSONObject().put("code", 77).put("msg", "synthetic upstream issue")
        assertSame(upstream, LegacyWaterDaily.calculate(day, zone) { upstream })
        val noCode = JSONObject().put("data", JSONArray())
        assertSame(noCode, LegacyWaterDaily.calculate(day, zone) { noCode })
        assertEquals("今日账单尚未读取完整", LegacyWaterDaily.calculate(day, zone) {
            JSONObject().put("code", 0)
        }.getString("msg"))
        try {
            LegacyWaterDaily.calculate(day, zone) { page("malformed row") }
            fail("compat JSON exception should not become an empty success")
        } catch (_: JSONException) { }
    }
}
