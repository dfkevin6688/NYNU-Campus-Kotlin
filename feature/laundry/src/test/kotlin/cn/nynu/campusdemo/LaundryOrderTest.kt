package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.laundryOrder

class LaundryOrderTest {
    private fun json(vararg pairs: Pair<String, Any>): JSONObject =
        JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }

    private fun assertResult(input: JSONObject, label: String, remainUntil: Long, stopCheck: Boolean) {
        val out = laundryOrder(input)
        assertEquals(label, out.getString("label"))
        assertEquals(remainUntil, out.getLong("remainUntil"))
        assertEquals(stopCheck, out.getBoolean("stopCheck"))
    }

    @Test fun knownFinishedOrder() {
        assertResult(
            json("status" to 50, "confirmed" to false, "remainTime" to 0, "now" to 1_700_000_000_000L),
            "已完成", 0L, true
        )
    }

    @Test fun confirmedPaymentStatusWaitsForUpdate() {
        assertResult(
            json("status" to "10", "confirmed" to true, "remainTime" to 30, "now" to 1_700_000_000_000L),
            "已支付，等待订单更新", 0L, false
        )
        assertResult(
            json("status" to 17, "confirmed" to true, "remainTime" to 30, "now" to 1_700_000_000_000L),
            "已支付，等待订单更新", 0L, false
        )
    }

    @Test fun unknownStatusIsPendingConfirmation() {
        assertResult(
            json("status" to 99, "confirmed" to false, "remainTime" to 0, "now" to 1_700_000_000_000L),
            "订单状态待确认", 0L, false
        )
        assertResult(
            json("status" to "abc", "confirmed" to false, "remainTime" to 0, "now" to 1_700_000_000_000L),
            "订单状态待确认", 0L, false
        )
    }

    @Test fun washingStatusComputesRemainUntil() {
        assertResult(
            json("status" to 40, "confirmed" to true, "remainTime" to 60, "now" to 1_700_000_000_000L),
            "洗衣中", 1_700_000_060_000L, true
        )
        assertResult(
            json("status" to "40", "confirmed" to false, "remainTime" to 90, "now" to 1_700_000_000_000L),
            "洗衣中", 1_700_000_090_000L, true
        )
    }

    @Test fun washingStatusWithInvalidRemainTimeUsesZero() {
        assertResult(
            json("status" to 40, "confirmed" to false, "remainTime" to 0, "now" to 1_700_000_000_000L),
            "洗衣中", 0L, true
        )
        assertResult(
            json("status" to 40, "confirmed" to false, "remainTime" to -5, "now" to 1_700_000_000_000L),
            "洗衣中", 0L, true
        )
    }

    @Test fun onlyWashingStatusProducesDeadline() {
        // 待启动/待支付阶段即使回包带 remainTime 也不产生截止时间。
        assertResult(
            json("status" to 20, "confirmed" to true, "remainTime" to 600, "now" to 1_700_000_000_000L),
            "已支付，待启动", 0L, true
        )
        assertResult(
            json("status" to 10, "confirmed" to false, "remainTime" to 600, "now" to 1_700_000_000_000L),
            "待支付", 0L, false
        )
        // 洗衣中缺少 now 或 remainTime 非有限数值时不换算。
        assertResult(
            json("status" to 40, "confirmed" to true, "remainTime" to 600),
            "洗衣中", 0L, true
        )
        assertResult(
            json("status" to 40, "confirmed" to true, "remainTime" to "NaN", "now" to 1_700_000_000_000L),
            "洗衣中", 0L, true
        )
    }

}
