package cn.nynu.campusdemo.feature.laundry.scan

/** 订单号契约（与控制器/旧页一致）：1–32 位数字且不能全为 0。 */
internal fun laundryScanValidOrder(id: String): Boolean =
    id.matches(Regex("[0-9]{1,32}")) && !id.matches(Regex("0+"))

/**
 * 只有明确读到待支付（10）且同一订单尚未确认付款、也未处于等待支付确认时才允许获取付款参数。
 * 状态未读出（-1）、详情超时、17/20/终态或已确认付款（checkedPay）一律不可再次付款。
 */
internal fun laundryScanPayable(state: LaundryScanState): Boolean =
    laundryScanValidOrder(state.orderId) && state.orderStatus == 10 &&
        !state.checkedPay && !state.awaitingPay

/** 付款按钮展示条件：已确认付款后不再展示付款入口，避免确认与待付提示冲突。 */
internal fun laundryScanPayVisible(state: LaundryScanState): Boolean =
    laundryScanValidOrder(state.orderId) && state.orderStatus == 10 && !state.checkedPay

/** 付款按钮可用条件：与控制器入口共用 [laundryScanPayable]，并保留防连点 busy 限制。 */
internal fun laundryScanPayEnabled(state: LaundryScanState): Boolean =
    laundryScanPayable(state) && !state.busy

/**
 * 订单区展示条件：只要求本会话持有有效订单号，不再依赖 scanned。
 * 恢复路径不会伪造 scanned 或设备字段，订单区与设备扫码区各自独立判断。
 */
internal fun laundryScanOrderVisible(state: LaundryScanState): Boolean =
    laundryScanValidOrder(state.orderId)

/** 只有明确已支付待启动（20）且订单号有效时才展示“返回支付宝启动”。 */
internal fun laundryScanReopenVisible(state: LaundryScanState): Boolean =
    laundryScanValidOrder(state.orderId) && state.orderStatus == 20

/** 状态文案：付款已确认而订单详情仍为 10/17 时显示等待更新，不显示“待支付”。 */
internal fun laundryScanStatusLabel(status: Int, confirmed: Boolean): String = when {
    confirmed && (status == 10 || status == 17) -> "已支付，等待订单更新"
    status == 10 -> "待支付"
    status == 17 -> "支付确认中"
    status == 20 -> "已支付，待启动"
    status == 21 -> "启动中"
    status in 50..54 -> "已结束"
    else -> status.toString()
}
