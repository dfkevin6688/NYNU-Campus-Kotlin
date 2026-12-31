package cn.nynu.campusdemo.feature.laundry.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** LAUNDRY-01：剩余时间文案、订单详情复查节奏与终态口径（纯规则，合成状态）。 */
class LaundryScanPolicyTest {
    private val baseNow = 1_700_000_000_000L
    private fun state(
        orderId: String = "123",
        status: Int = 40,
        checkedPay: Boolean = true,
        awaitingPay: Boolean = false,
        remainUntil: Long = 0L,
    ) = LaundryScanState(
        orderId = orderId, orderStatus = status, checkedPay = checkedPay,
        awaitingPay = awaitingPay, remainUntil = remainUntil,
    )

    @Test fun remainingTextOnlyForValidWashingDeadline() {
        assertEquals("剩余 10 分钟", laundryScanRemainingText(baseNow + 600_000L, 40, baseNow))
        // 向上取整到分钟，但不足 1 分钟单独提示。
        assertEquals("剩余 2 分钟", laundryScanRemainingText(baseNow + 90_000L, 40, baseNow))
        assertEquals("剩余 1 分钟", laundryScanRemainingText(baseNow + 60_000L, 40, baseNow))
        assertEquals("不足 1 分钟", laundryScanRemainingText(baseNow + 59_999L, 40, baseNow))
        assertEquals("不足 1 分钟", laundryScanRemainingText(baseNow + 1L, 40, baseNow))
        // 已到期不再显示剩余时间（由复查与服务器状态决定是否结束）。
        assertNull(laundryScanRemainingText(baseNow, 40, baseNow))
        assertNull(laundryScanRemainingText(baseNow - 1L, 40, baseNow))
        // 非洗衣中（如已支付待启动 20）或没有有效截止时间不显示倒计时。
        assertNull(laundryScanRemainingText(baseNow + 600_000L, 20, baseNow))
        assertNull(laundryScanRemainingText(0L, 40, baseNow))
        assertNull(laundryScanRemainingText(baseNow + 600_000L, 40, 0L))
        // 状态标签沿用现有文案，并补齐洗衣中。
        assertEquals("已支付，待启动", laundryScanStatusLabel(20, true))
        assertEquals("洗衣中", laundryScanStatusLabel(40, true))
        assertEquals("已支付，等待订单更新", laundryScanStatusLabel(10, true))
    }

    @Test fun pollDelayCoversPendingStartWashingExpiryAndFailureRetry() {
        // 支付等待阶段交给 checkPay 短轮询。
        assertFalse(laundryScanShouldPollOrder(state(status = 10, checkedPay = false, awaitingPay = true)))
        assertNull(laundryScanOrderPollDelayMs(state(status = 10, checkedPay = false, awaitingPay = true), baseNow))

        // 未支付且未确认：不自动轮询详情；确认后仍未更新（10/17）则按待启动节奏复查。
        assertFalse(laundryScanShouldPollOrder(state(status = 10, checkedPay = false)))
        assertEquals(LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS, laundryScanOrderPollDelayMs(state(status = 10, checkedPay = true), baseNow))
        assertEquals(LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS, laundryScanOrderPollDelayMs(state(status = 17, checkedPay = true), baseNow))
        // 补修：17 是服务端明确的支付确认中，冷启动/恢复没有本机付款确认也要继续按节奏核对订单；
        // 10 仍保持“未确认付款不自动轮询”的待支付规则。
        assertTrue(laundryScanShouldPollOrder(state(status = 17, checkedPay = false)))
        assertEquals(LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS, laundryScanOrderPollDelayMs(state(status = 17, checkedPay = false), baseNow))
        assertFalse(laundryScanShouldPollOrder(state(status = 17, checkedPay = false, awaitingPay = true)))
        assertNull(laundryScanOrderPollDelayMs(state(status = 17, checkedPay = false, awaitingPay = true), baseNow))
        assertFalse(
            "未确认付款的 10 不得因 17 放行而被连带自动轮询",
            laundryScanShouldPollOrder(state(status = 10, checkedPay = false)),
        )
        assertTrue(LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS in 5_000L..10_000L)
        assertEquals(LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS, laundryScanOrderPollDelayMs(state(status = 20), baseNow))

        // 洗衣中：20 秒节奏（在 15–30 秒范围内）；临近服务端截止时间时提前到截止点。
        assertTrue(LAUNDRY_SCAN_WASHING_POLL_INTERVAL_MS in 15_000L..30_000L)
        assertEquals(LAUNDRY_SCAN_WASHING_POLL_INTERVAL_MS, laundryScanOrderPollDelayMs(state(status = 40), baseNow))
        assertEquals(
            LAUNDRY_SCAN_WASHING_POLL_INTERVAL_MS,
            laundryScanOrderPollDelayMs(state(status = 40, remainUntil = baseNow + 120_000L), baseNow),
        )
        assertEquals(8_000L, laundryScanOrderPollDelayMs(state(status = 40, remainUntil = baseNow + 8_000L), baseNow))
        // 已到截止点（如倒计时归零后复查仍返回旧的截止时间）：回到正常节奏，不紧循环。
        assertEquals(
            LAUNDRY_SCAN_WASHING_POLL_INTERVAL_MS,
            laundryScanOrderPollDelayMs(state(status = 40, remainUntil = baseNow), baseNow),
        )

        // 查询失败/未知状态（-1）继续复查；终态不复查；60/61 不是终态，沿用既有契约按需复查。
        assertEquals(LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS, laundryScanOrderPollDelayMs(state(status = -1), baseNow))
        for (terminal in 50..54) {
            assertTrue(laundryScanTerminalStatus(terminal))
            assertFalse(laundryScanShouldPollOrder(state(status = terminal)))
            assertNull(laundryScanOrderPollDelayMs(state(status = terminal), baseNow))
        }
        assertFalse(laundryScanTerminalStatus(60))
        assertFalse(laundryScanTerminalStatus(61))
        assertEquals(LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS, laundryScanOrderPollDelayMs(state(status = 60, checkedPay = true), baseNow))
        assertFalse(laundryScanShouldPollOrder(state(orderId = "", status = 40, checkedPay = true)))
    }
}
