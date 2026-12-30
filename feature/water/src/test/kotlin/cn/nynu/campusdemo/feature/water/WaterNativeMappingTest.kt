package cn.nynu.campusdemo.feature.water

import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic JVM tests for the extracted water bill mapping helpers. */
class WaterNativeMappingTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun replyWith(vararg bills: JSONObject) = JSONObject().put("bills", JSONArray(bills.toList()))

    @Test fun yuanTextUsesTwoDecimalsOrMissingText() {
        assertEquals("¥12.50", waterYuanText(12.5, "未提供"))
        assertEquals("未提供", waterYuanText(null, "未提供"))
        assertEquals("¥0.00", waterYuanText(0.0, ""))
    }

    @Test fun billTimeUsesShortFormOnlyForSameLocalDay() {
        val now = 1_700_000_000_000L
        assertEquals("", waterBillTime(0L, now, zone))
        assertEquals(waterBillTime(now - 60_000L, now, zone).length, 5)
        assertTrue(waterBillTime(now - 2L * 24 * 60 * 60 * 1000, now, zone).contains("-"))
        assertEquals("", waterBillTime(-5L, now, zone))
    }

    @Test fun billRowsMapFieldsAndTrimDeviceId() {
        val data = replyWith(
            JSONObject().put("id", "b1").put("payment", "9.9").put("time", 123L)
                .put("msg", "note").put("did", " 1234567890 "),
            JSONObject().put("id", "b2").put("time", 0L),
            JSONObject().put("id", "b3").put("payment", "not-a-number").put("time", 5L),
        )
        data.getJSONArray("bills").put("not-an-object")
        val rows = waterBillRows(data) { "t$it" }
        assertEquals(3, rows.size)
        assertEquals("b1", rows[0].id)
        assertEquals("¥9.90", rows[0].amount)
        assertEquals("t123", rows[0].time)
        assertEquals("note", rows[0].msg)
        assertEquals(123L, rows[0].millis)
        assertEquals("1234567890", rows[0].did)
        assertEquals("金额未提供", rows[1].amount)
        assertEquals("t0", rows[1].time)
        assertEquals("金额未提供", rows[2].amount)
        assertTrue(waterBillRows(JSONObject()) { it.toString() }.isEmpty())
    }

    @Test fun billDetailFormatsDiscountOnlyWhenPositiveAndFallsBackToRequestedId() {
        val data = JSONObject().put("payment", 3.456).put("discount", "0.5").put("ctime", 99L)
            .put("msg", "m").put("deviceName", "饮水机")
        val detail = waterBillDetail("fallback-id", data) { "time$it" }
        assertEquals("fallback-id", detail.id)
        assertEquals("¥3.46", detail.amount)
        assertEquals("¥0.50", detail.discount)
        assertEquals("m", detail.msg)
        assertEquals("饮水机", detail.deviceName)
        assertEquals("time99", detail.time)

        val zeroDiscount = waterBillDetail("id", JSONObject().put("id", "own").put("discount", 0), ) { "" }
        assertEquals("own", zeroDiscount.id)
        assertEquals("未提供", zeroDiscount.amount)
        assertEquals("", zeroDiscount.discount)
    }
}
