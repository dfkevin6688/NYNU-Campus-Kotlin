package cn.nynu.campusdemo.feature.laundry.scan

/** 订单号契约（与控制器/旧页一致）：1–32 位数字且不能全为 0。 */
fun laundryScanValidOrder(id: String): Boolean =
    id.matches(Regex("[0-9]{1,32}")) && !id.matches(Regex("0+"))

/**
 * 只有明确读到待支付（10）且同一订单尚未确认付款、也未处于等待支付确认时才允许获取付款参数。
 * 状态未读出（-1）、详情超时、17/20/终态或已确认付款（checkedPay）一律不可再次付款。
 */
fun laundryScanPayable(state: LaundryScanState): Boolean =
    laundryScanValidOrder(state.orderId) && state.orderStatus == 10 &&
        !state.checkedPay && !state.awaitingPay

/** 付款按钮展示条件：已确认付款后不再展示付款入口，避免确认与待付提示冲突。 */
fun laundryScanPayVisible(state: LaundryScanState): Boolean =
    laundryScanValidOrder(state.orderId) && state.orderStatus == 10 && !state.checkedPay

/** 付款按钮可用条件：与控制器入口共用 [laundryScanPayable]，并保留防连点 busy 限制。 */
fun laundryScanPayEnabled(state: LaundryScanState): Boolean =
    laundryScanPayable(state) && !state.busy

/**
 * 订单区展示条件：只要求本会话持有有效订单号，不再依赖 scanned。
 * 恢复路径不会伪造 scanned 或设备字段，订单区与设备扫码区各自独立判断。
 */
fun laundryScanOrderVisible(state: LaundryScanState): Boolean =
    laundryScanValidOrder(state.orderId)

/** 只有明确已支付待启动（20）且订单号有效时才展示“返回支付宝启动”。 */
fun laundryScanReopenVisible(state: LaundryScanState): Boolean =
    laundryScanValidOrder(state.orderId) && state.orderStatus == 20

/** 状态文案：付款已确认而订单详情仍为 10/17 时显示等待更新，不显示“待支付”。 */
fun laundryScanStatusLabel(status: Int, confirmed: Boolean): String = when {
    confirmed && (status == 10 || status == 17) -> "已支付，等待订单更新"
    status == 10 -> "待支付"
    status == 17 -> "支付确认中"
    status == 20 -> "已支付，待启动"
    status == 21 -> "启动中"
    status == 40 -> "洗衣中"
    status in 50..54 -> "已结束"
    else -> status.toString()
}

/** 支付等待阶段的短轮询间隔与次数上限（沿用既有行为：约 2.5 秒一次，最多 24 次）。 */
const val LAUNDRY_SCAN_PAY_POLL_INTERVAL_MS: Long = 2_500L
const val LAUNDRY_SCAN_PAY_POLL_MAX_ATTEMPTS: Int = 24

/** 待启动/启动中等前置阶段订单详情复查间隔（建议 5–10 秒，取 6 秒）。 */
const val LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS: Long = 6_000L

/** 洗衣中订单详情复查间隔（建议 15–30 秒，取 20 秒）；临近服务端截止时间时提前到截止点。 */
const val LAUNDRY_SCAN_WASHING_POLL_INTERVAL_MS: Long = 20_000L

/** 服务端明确返回的终态（沿用既有 50..54 契约）；倒计时归零、网络失败、未知状态都不是终态。 */
fun laundryScanTerminalStatus(status: Int): Boolean = status in 50..54

/**
 * 订单面板的剩余时间文案：只有洗衣中（40）且服务端换算出的截止时间有效时才显示。
 * 不足 1 分钟显示「不足 1 分钟」；已到期或无效返回 null（是否结束仍以服务端状态为准）。
 */
fun laundryScanRemainingText(remainUntil: Long, status: Int, now: Long): String? {
    if (status != 40 || remainUntil <= 0L || now <= 0L) return null
    val remaining = remainUntil - now
    if (remaining <= 0L) return null
    if (remaining < 60_000L) return "不足 1 分钟"
    val minutes = (remaining + 59_999L) / 60_000L
    return "剩余 $minutes 分钟"
}

/**
 * 当前挂载的订单面板/待处理页是否应继续复查订单详情。
 * - 支付等待阶段交给专用 checkPay 短轮询；
 * - 10 待支付且未有本机付款确认时不自动轮询（仍由用户主动付款）；
 * - 17 是服务端明确的「支付确认中」：即使本机付款确认尚未写入（冷启动/重进面板/待处理页恢复），
 *   也要继续按待启动节奏核对订单详情，直到服务端给出 20/40 或终态；
 * - 终态会被清理，不再复查；未知结果（-1）与已确认付款后的阶段持续复查直到拿到明确结果。
 */
fun laundryScanShouldPollOrder(state: LaundryScanState): Boolean {
    if (!laundryScanValidOrder(state.orderId)) return false
    if (state.awaitingPay) return false
    val status = state.orderStatus
    return when {
        status in 20..49 -> true
        status in 50..54 -> false
        status == 17 -> true
        status == 10 -> state.checkedPay
        status < 0 -> true
        else -> state.checkedPay
    }
}

/**
 * 下一次订单详情复查的等待毫秒数；不应复查时返回 null。
 * - 待启动等阶段：5–10 秒（取 6 秒）；
 * - 洗衣中：15–30 秒（取 20 秒），若服务端截止时间更早到来则提前到截止点复查一次；
 * - 请求失败后按同一节奏重试。
 */
fun laundryScanOrderPollDelayMs(state: LaundryScanState, now: Long): Long? {
    if (!laundryScanShouldPollOrder(state)) return null
    val base = if (state.orderStatus == 40) LAUNDRY_SCAN_WASHING_POLL_INTERVAL_MS else LAUNDRY_SCAN_PENDING_POLL_INTERVAL_MS
    if (state.orderStatus == 40 && state.remainUntil > 0L && now > 0L) {
        val remaining = state.remainUntil - now
        if (remaining > 0L) return minOf(base, remaining)
    }
    return base
}
