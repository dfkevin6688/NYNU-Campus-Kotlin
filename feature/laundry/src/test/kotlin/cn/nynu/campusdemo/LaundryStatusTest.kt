package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.laundryStatus

class LaundryStatusTest {

    private fun input(
        stopped: Any? = null,
        reason: String? = null,
        createOrderEnabled: Any? = null,
        existingOrder: Any? = null
    ): JSONObject = JSONObject().apply {
        put("stopped", stopped ?: JSONObject.NULL)
        put("reason", reason ?: JSONObject.NULL)
        put("createOrderEnabled", createOrderEnabled ?: JSONObject.NULL)
        put("existingOrder", existingOrder ?: JSONObject.NULL)
    }

    private fun statusOf(o: JSONObject): String = o.getString("status")

    @Test
    fun stoppedDeviceIsDisabledRegardlessOfOtherFields() {
        assertEquals(
            "已停用",
            statusOf(laundryStatus(input(stopped = 1, reason = "洗衣中", createOrderEnabled = true)))
        )
        assertEquals(
            "已停用",
            statusOf(laundryStatus(input(stopped = "true", reason = "不在使用时间")))
        )
    }

    @Test
    fun reasonOutOfServiceTimeMeansPaused() {
        assertEquals(
            "暂停开放",
            statusOf(laundryStatus(input(stopped = false, reason = "当前不在使用时间", createOrderEnabled = true)))
        )
    }

    @Test
    fun enabledAndNoExistingOrderIsFree() {
        assertEquals("空闲", statusOf(laundryStatus(input(createOrderEnabled = true))))
        assertEquals("空闲", statusOf(laundryStatus(input(createOrderEnabled = "1", reason = "洗衣机运行中"))))
        assertEquals("空闲", statusOf(laundryStatus(input(createOrderEnabled = 1))))
    }

    @Test
    fun existingOrderWithOccupiedReasonIsOccupied() {
        assertEquals(
            "占用",
            statusOf(laundryStatus(input(
                createOrderEnabled = false,
                existingOrder = JSONObject().put("id", "o1"),
                reason = "洗衣机正在使用中"
            )))
        )
        assertEquals(
            "占用",
            statusOf(laundryStatus(input(existingOrder = "o1", reason = "洗衣中")))
        )
    }

    @Test
    fun ambiguousDataMeansPendingConfirmation() {
        assertEquals(
            "状态待确认",
            statusOf(laundryStatus(input(existingOrder = JSONObject().put("id", "o1"), reason = "未知")))
        )
        assertEquals("状态待确认", statusOf(laundryStatus(input())))
    }
}
