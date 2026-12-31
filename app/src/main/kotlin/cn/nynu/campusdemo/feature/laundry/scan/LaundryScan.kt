package cn.nynu.campusdemo.feature.laundry.scan

import android.content.Context
import cn.nynu.campusdemo.feature.laundry.laundryOrder
import cn.nynu.campusdemo.feature.laundry.HomeLaundryUsage
import cn.nynu.campusdemo.feature.laundry.UjingSessionRules
import cn.nynu.campusdemo.feature.laundry.removeLaundryOrder
import cn.nynu.campusdemo.feature.laundry.UjingVaultSessionBackend
import cn.nynu.campusdemo.feature.laundry.UjingFavoritesStore
import cn.nynu.campusdemo.feature.laundry.ujingFavoriteOwner
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

private const val PAY_CONFIRMED_KEY = "orderPayConfirmed"
private const val CONFIRMED_WAIT_MESSAGE = "已确认支付，订单状态更新中，请稍后查询"

/**
 * Native U净 scan → device → order → Alipay handoff flow (slice 2/3).
 *
 * QR text is sent unchanged to `scan` (the QR encodes the machine/device info; the server resolves
 * the device). After `createOrder`, `alipay` returns a link that opens the Alipay mini-program; the
 * user pays and starts the machine there, then returns to this app. Payment success is never
 * inferred locally: only the server `payStatus` / `orderDetail` results are shown. Order prefs use
 * the same keys as the old `ujing` path so the old page fallback stays consistent.
 */
internal class LaundryScanController internal constructor(
    private val session: LaundryScanSessionPort,
    private val prefs: LaundryScanPrefsPort,
    private val api: LaundryScanApiPort,
    private val openAlipay: (String) -> Boolean,
    private val onState: (LaundryScanState) -> Unit,
    private val executor: Executor,
    private val ownsExecutor: Boolean,
    private val app: Context?,
    private val now: () -> Long = System::currentTimeMillis,
    /** 订单终态 50..54 持久化清理成功后回调一次；旧回包/清理失败/切号都不触发。 */
    private val onOrderCompleted: (orderId: String, status: Int) -> Unit = { _, _ -> },
) {
    constructor(
        context: Context,
        openAlipay: (String) -> Boolean,
        onState: (LaundryScanState) -> Unit,
        onOrderCompleted: (orderId: String, status: Int) -> Unit = { _, _ -> },
    ) : this(
        AndroidLaundryScanSessionPort(context), AndroidLaundryScanPrefsPort(context),
        AndroidLaundryScanApiPort, openAlipay, onState,
        Executors.newSingleThreadExecutor(), true, context.applicationContext,
        onOrderCompleted = onOrderCompleted,
    )

    private val sessionRevision = session.revision()
    private var state = LaundryScanState()
    @Volatile private var closed = false
    /** 订单详情查询在途标记：静默复查/手动查询/后台待处理页共用，避免同一订单并发查询。 */
    private var orderDetailInFlight = false
    /** 当前流程由收藏设备进入：面板不提供扫码/相册按钮，提示文案不再要求「重新扫码」。 */
    @Volatile private var fromFavorite = false

    private fun rescanOrRetry(prefix: String): String =
        if (fromFavorite) "$prefix，请稍后重试" else "$prefix，请重新扫码"

    @Synchronized private fun update(block: (LaundryScanState) -> LaundryScanState) {
        if (closed || !session.current(sessionRevision)) return
        state = block(state)
        onState(state)
    }

    /** 只允许当前订单与当前会话的回包更新状态：切单后的迟到回包不得影响新订单。 */
    @Synchronized private fun updateForOrder(orderId: String, block: (LaundryScanState) -> LaundryScanState): Boolean {
        if (closed || !session.current(sessionRevision) || state.orderId != orderId) return false
        state = block(state)
        onState(state)
        return true
    }

    @Synchronized private fun busy(): Boolean = state.busy || orderDetailInFlight

    private fun fail(message: String, clearBusy: Boolean = true) {
        update { it.copy(busy = if (clearBusy) false else it.busy, error = message, message = "") }
    }

    private fun failForOrder(orderId: String, message: String) {
        updateForOrder(orderId) { it.copy(busy = false, error = message, message = "") }
    }

    private fun readOrderId(): String = session.session().orderId
    private fun validOrder(id: String): Boolean = laundryScanValidOrder(id)

    /** 付款确认按“当前会话 + 当前订单”落盘：退出/切号/终态清理会清除，不会被下一个订单继承。 */
    private fun persistedConfirmed(orderId: String): Boolean =
        validOrder(orderId) && prefs.getString(PAY_CONFIRMED_KEY, "") == orderId

    private fun confirmedFor(orderId: String): Boolean =
        persistedConfirmed(orderId) || (state.orderId == orderId && state.checkedPay)

    /** Reads the persisted order (if any) so returning to the app resumes the order state. */
    fun start() {
        val saved = readOrderId()
        if (validOrder(saved)) {
            val confirmed = persistedConfirmed(saved)
            update { it.copy(orderId = saved, checkedPay = confirmed) }
            refreshOrder()
        } else {
            val pending = session.session().orderPending
            update {
                it.copy(
                    message = if (pending) "存在待核对的下单记录，请重新扫码查询已有订单"
                    else "扫描洗衣机上的二维码开始",
                )
            }
        }
    }

    fun onResume() {
        // 回到前台立即复查：支付等待阶段核对付款结果；否则静默复查订单详情（不闪烁/不改写已有提示）。
        if (state.awaitingPay) checkPay() else if (state.orderId.isNotEmpty()) refreshOrder(silent = true)
    }

    fun close() {
        closed = true
        if (ownsExecutor) (executor as? ExecutorService)?.shutdownNow()
    }

    /** Favorites run the exact same scan contract; no stored label supplies equipment capabilities. */
    fun useFavorite(deviceId: String) {
        if (busy() || validOrder(readOrderId()) || session.session().orderPending) return
        fromFavorite = true
        val ctx = app ?: return
        val code = UjingFavoritesStore.washerQr(ctx, deviceId, ujingFavoriteOwner(session.session().phone.orEmpty()))
        if (code == null) {
            fail("这条收藏来自旧版本或缺少归属信息，无法直接读取设备二维码。请关闭后点「扫码使用」重新扫描这台洗衣机，旧版收藏会自动恢复；若仍不行，请在「管理」中取消后重新扫码收藏。")
            return
        }
        scan(code, expectedDeviceId = deviceId)
    }

    fun scan(rawQr: String, expectedDeviceId: String? = null) {
        fromFavorite = expectedDeviceId != null
        val qr = rawQr.trim()
        if (qr.isEmpty() || qr.length > 2048 || qr.any { it.isISOControl() }) {
            fail("未识别出洗衣机二维码，请靠近一点重拍")
            return
        }
        if (busy()) return
        update { it.copy(busy = true, error = "", message = "正在查询洗衣机…", scanned = false, qrCode = qr) }
        submit {
            val token = session.token(sessionRevision)
            if (token.isEmpty()) { fail("请先登录 U净"); return@submit }
            val prior = readOrderId()
            val reply = api.scan(token, qr)
            val body = reply.optJSONObject("data")
            val payload = body?.optJSONObject("result")
            if (!api.succeeded(reply) || payload == null) {
                fail(laundryScanIssue(reply) ?: "二维码未返回可识别的洗衣机")
                return@submit
            }
            val deviceId = payload.optString("deviceId")
            // Fail before program lookup or order bookkeeping if a stored code no longer identifies its washer.
            if (expectedDeviceId != null && deviceId != expectedDeviceId) {
                fail("收藏的二维码与原设备不一致，请取消收藏后重新扫码。")
                return@submit
            }
            val found = payload.optString("orderId")
            val available = laundryScanEnabled(payload.opt("createOrderEnabled"))
            val existing = validOrder(found)
            val pending = session.session().orderPending
            // Same bookkeeping as the old ujing path: remember an existing order for this device.
            val saved = session.writeOrder(sessionRevision, token) { editor ->
                if (closed || readOrderId() != prior) return@writeOrder false
                if (existing && deviceId.isNotEmpty()) {
                    editor.putString("orderId", found).putString("orderDeviceId", deviceId)
                        .putString("orderStoreId", payload.optString("storeId"))
                        .putInt("orderDeviceTypeId", payload.optInt("deviceTypeId", 0))
                        .putInt("orderModuleType", payload.optInt("moduleType", -1))
                        .remove("orderPending")
                    // 付款确认只属于原订单；扫到另一张订单时不能沿用旧确认。
                    if (prefs.getString(PAY_CONFIRMED_KEY, "") != found) editor.remove(PAY_CONFIRMED_KEY)
                    editor.commit()
                } else if (pending && deviceId.isNotEmpty() && deviceId == prefs.getString("orderDeviceId", "") && available) {
                    editor.removeOrder().commit()
                } else true
            }
            if (!saved) { fail("订单状态已变化或未能保存，请重试"); return@submit }
            val orderId = if (existing) found else ""
            // Direct physical scan: repair an existing legacy (ownerless) bookmark for this washer.
            val scanCtx = app
            if (expectedDeviceId == null && scanCtx != null && deviceId.isNotEmpty()) {
                val owner = ujingFavoriteOwner(session.session().phone.orEmpty())
                if (owner.isNotBlank()) UjingFavoritesStore.adoptLegacyWasher(scanCtx, JSONObject()
                    .put("id", deviceId).put("name", laundryScanDeviceLabel(payload))
                    .put("store", payload.optString("storeName")).put("storeId", payload.optString("storeId"))
                    .put("qrCode", qr), owner)
            }
            update {
                it.copy(
                    busy = false,
                    scanned = true,
                    deviceId = deviceId,
                    deviceLabel = laundryScanDeviceLabel(payload),
                    originalDeviceName = payload.optString("deviceName").trim(),
                    storeName = payload.optString("storeName"),
                    available = available,
                    reason = payload.optString("reason"),
                    storeId = payload.optString("storeId"),
                    deviceTypeId = payload.optInt("deviceTypeId", 0),
                    moduleType = payload.optInt("moduleType", -1),
                    serviceSubjectId = payload.optString("serviceSubjectId", prefs.getString("serviceSubjectId", "")),
                    orderId = orderId,
                    orderStatus = -1,
                    awaitingPay = false,
                    awaitingStart = false,
                    checkedPay = false,
                    selected = -1,
                    programs = emptyList(),
                    message = if (existing) "已找到这台机器的订单" else if (deviceId.isNotEmpty()) "正在读取洗衣档位…" else (payload.optString("reason").ifBlank { "U净尚未确认这台洗衣机可用" }),
                )
            }
            if (existing) {
                refreshOrder(alreadyBusy = true)
            } else if (deviceId.isNotEmpty()) {
                loadPrograms(token, deviceId, payload)
            }
        }
    }

    fun selectProgram(index: Int) {
        update { current ->
            if (index !in current.programs.indices) current
            else current.copy(selected = index, error = "", message = "")
        }
    }

    fun selectTemperature(value: Int) {
        if (value !in 0..4) return
        update { it.copy(temperature = value) }
    }

    fun createOrder() {
        if (busy()) return
        val current = state
        val program = current.programs.getOrNull(current.selected)
        if (program == null) { fail("请先选择洗衣档位"); return }
        if (!current.available || current.orderId.isNotEmpty()) { fail("当前设备不可下单"); return }
        if (current.requiresSupplies) { fail("这台机器需要现场准备洗涤用品"); return }
        if (!current.deviceId.matches(Regex("[A-Za-z0-9_-]{1,128}")) ||
            !current.storeId.matches(Regex("[A-Za-z0-9_-]{1,128}")) ||
            current.deviceTypeId <= 0 || program.id <= 0) {
            fail(rescanOrRetry("设备或档位信息不完整"))
            return
        }
        update { it.copy(busy = true, error = "", message = "正在创建订单…") }
        submit {
            val token = session.token(sessionRevision)
            if (token.isEmpty()) { fail("请先登录 U净"); return@submit }
            val subject = prefs.getString("serviceSubjectId", "").orEmpty().ifEmpty { current.serviceSubjectId }
            val claimed = session.writeOrder(sessionRevision, token) { editor ->
                if (closed || session.session().orderPending || validOrder(readOrderId())) return@writeOrder false
                editor.remove(PAY_CONFIRMED_KEY).putBoolean("orderPending", true).putString("orderDeviceId", current.deviceId)
                    .putString("orderStoreId", current.storeId).putInt("orderDeviceTypeId", current.deviceTypeId)
                    .putInt("orderModuleType", current.moduleType).putString("orderServiceSubjectId", subject).commit()
            }
            if (!claimed) { fail("无法记录下单状态，请先查询已有订单"); return@submit }
            val body = JSONObject().put("type", 1).put("deviceId", current.deviceId)
                .put("deviceTypeId", current.deviceTypeId).put("deviceWashModelId", program.id)
                .put("storeId", current.storeId)
            if (current.temperatureEnabled && current.temperature != 0) body.put("washTemperatureId", current.temperature)
            val reply = try { api.createOrder(token, body) } catch (e: Exception) { fail("网络异常，请稍后重试"); return@submit }
            val created = reply.optJSONObject("data")?.optString("orderId").orEmpty()
            if (api.succeeded(reply) && validOrder(created)) {
                val saved = session.writeOrder(sessionRevision, token) { editor ->
                    if (closed || !session.session().orderPending || readOrderId().isNotEmpty() ||
                        prefs.getString("orderDeviceId", "") != current.deviceId) return@writeOrder false
                    editor.putString("orderId", created).remove("orderPending").remove(PAY_CONFIRMED_KEY).commit()
                }
                if (!saved) { fail("订单已创建，本机未能记录，请重新查询已有订单"); return@submit }
                update {
                    it.copy(
                        busy = false, orderId = created, orderStatus = -1, checkedPay = false,
                        awaitingPay = false, awaitingStart = false, message = "订单已创建", error = "",
                    )
                }
                refreshOrder(alreadyBusy = true)
            } else {
                val reason = laundryScanIssue(reply) ?: "下单结果未确认"
                fail(if (fromFavorite) "$reason，请稍后重试查询已有订单" else "$reason，请重新扫码查询已有订单")
            }
        }
    }

    /**
     * 复查订单详情。
     * - [silent] 为 true 时是定时/回前台的后台复查：不显示“正在查询订单…”、不改写已有提示，
     *   失败时保留当前可确认的状态并在下一拍重试；并发由在途标记与 busy 共同拦住。
     * - 同一份回包只调用一次 [laundryOrder] 换算：UI 的 remainUntil 与持久化的 homeOrder 共用结果。
     * - 终态 50..54 在订单归属门禁下清除本地订单摘要/付款确认/关联记录，确认持久化成功后才回调一次完成事件。
     */
    fun refreshOrder(alreadyBusy: Boolean = false, silent: Boolean = false) {
        if (!alreadyBusy && busy()) return
        val orderId = state.orderId.ifEmpty { readOrderId() }
        if (!validOrder(orderId)) return
        synchronized(this@LaundryScanController) {
            if (orderDetailInFlight) return
            orderDetailInFlight = true
        }
        if (!alreadyBusy) {
            if (silent) {
                update {
                    it.copy(
                        orderId = it.orderId.ifEmpty { orderId },
                        checkedPay = it.checkedPay || persistedConfirmed(orderId),
                    )
                }
            } else {
                update {
                    it.copy(
                        orderId = it.orderId.ifEmpty { orderId },
                        busy = true,
                        checkedPay = it.checkedPay || persistedConfirmed(orderId),
                        error = "",
                        message = "正在查询订单…",
                    )
                }
            }
        }
        try {
            executor.execute {
                try {
                    queryOrderDetail(orderId, silent)
                } catch (e: Exception) {
                    orderQueryFailed(orderId, "网络异常，请稍后重试", silent)
                } finally {
                    synchronized(this@LaundryScanController) { orderDetailInFlight = false }
                }
            }
        } catch (_: Exception) {
            synchronized(this@LaundryScanController) { orderDetailInFlight = false }
            fail("操作未能执行，请稍后重试")
        }
    }

    private fun queryOrderDetail(orderId: String, silent: Boolean) {
        val token = session.token(sessionRevision)
        if (token.isEmpty()) { orderQueryFailed(orderId, "请先登录 U净", silent); return }
        val reply = try { api.orderDetail(token, orderId) } catch (e: Exception) {
            orderQueryFailed(orderId, "网络异常，请稍后重试", silent); return
        }
        val payload = reply.optJSONObject("data")
        if (!api.succeeded(reply) || payload == null) {
            orderQueryFailed(orderId, laundryScanIssue(reply) ?: "订单状态查询失败", silent)
            return
        }
        // 订单详情状态与付款确认（lastPayStatus=3）是两套状态码，不能互相推导。
        val status = parseOrderStatus(payload.opt("status")) ?: -1
        val priorConfirmed = confirmedFor(orderId)
        val terminal = laundryScanTerminalStatus(status)
        // 同一份订单回包只换算一次：持久化摘要与 UI 倒计时共用同一个 remainUntil。
        val summary = if (terminal) null else laundryOrder(
            JSONObject().put("status", status)
                .put("confirmed", priorConfirmed)
                .put("remainTime", payload.opt("remainTime"))
                .put("now", now()),
        )
            .put("id", orderId)
            .put("title", laundryScanOrderTitle(payload).take(96))
        val remainUntil = summary?.optLong("remainUntil") ?: 0L
        val saved = session.writeOrder(sessionRevision, token, orderId) { editor ->
            if (closed) return@writeOrder false
            if (status == 40 || status == 50) prefs.saveUsage(session.session().phone, orderId)
            if (terminal) editor.removeOrder().commit()
            else editor.putString("homeOrder", summary.toString()).commit()
        }
        if (!saved) {
            orderQueryFailed(orderId, "订单状态已变化或未能保存，请刷新", silent)
            return
        }
        var completed = false
        val applied = updateForOrder(orderId) { current ->
            if (terminal) {
                completed = true
                current.copy(
                    busy = false,
                    orderId = "",
                    orderStatus = status,
                    orderTitle = laundryScanOrderTitle(payload),
                    awaitingPay = false,
                    awaitingStart = false,
                    checkedPay = false,
                    remainUntil = 0L,
                    error = "",
                    message = orderMessage(status, false),
                )
            } else {
                val confirmed = priorConfirmed || current.checkedPay
                current.copy(
                    busy = false,
                    orderId = orderId,
                    orderStatus = status,
                    orderTitle = laundryScanOrderTitle(payload),
                    awaitingPay = false,
                    awaitingStart = status == 20,
                    checkedPay = confirmed,
                    remainUntil = remainUntil,
                    error = "",
                    message = orderMessage(status, confirmed),
                )
            }
        }
        if (applied && completed) {
            try { onOrderCompleted(orderId, status) } catch (_: Exception) { }
        }
    }

    /** 后台静默复查失败只释放 busy，不改写当前可确认的状态与提示；非静默失败沿用既有核对提示。 */
    private fun orderQueryFailed(orderId: String, message: String, silent: Boolean) {
        if (silent) {
            updateForOrder(orderId) { it.copy(busy = false) }
            return
        }
        orderRefreshFailed(orderId, message)
    }

    /**
     * 订单详情查询失败：已确认付款时只保留“已确认支付，等待订单更新”的核对提示，
     * 不用旧详情或网络错误把状态退回待付，也不清除本机付款确认。
     */
    private fun orderRefreshFailed(orderId: String, message: String) {
        updateForOrder(orderId) { current ->
            if (current.checkedPay || persistedConfirmed(orderId)) {
                current.copy(
                    busy = false, awaitingPay = false, checkedPay = true, error = "",
                    message = CONFIRMED_WAIT_MESSAGE,
                )
            } else {
                current.copy(busy = false, error = message, message = "")
            }
        }
    }

    private fun parseOrderStatus(value: Any?): Int? = when (value) {
        is Number -> value.toDouble().let { if (it.isFinite() && it % 1.0 == 0.0) it.toInt() else null }
        is String -> value.trim().toIntOrNull()
        else -> null
    }

    /** Opens Alipay with the payment link for a pending order (status 10). */
    fun pay() {
        if (busy()) return
        val current = state
        val orderId = current.orderId
        val deviceId = current.deviceId.ifEmpty { prefs.getString("orderDeviceId", "").orEmpty() }
        val subject = prefs.getString("orderServiceSubjectId", prefs.getString("serviceSubjectId", "")).orEmpty()
        if (!validOrder(orderId)) { fail(rescanOrRetry("订单编号无效")); return }
        // 控制器入口与界面共用同一判定：仅明确待付且没有付款确认时才允许获取付款参数。
        if (!laundryScanPayable(current)) {
            if (current.checkedPay || current.awaitingPay) return
            fail(rescanOrRetry("订单状态未确认，请先查询订单状态"))
            return
        }
        if (!deviceId.matches(Regex("[A-Za-z0-9_-]{1,128}")) || !subject.matches(Regex("[A-Za-z0-9_-]{1,128}"))) {
            fail(rescanOrRetry("订单缺少支付所需信息"))
            return
        }
        updateForOrder(orderId) { it.copy(busy = true, error = "", message = "正在打开支付宝…") }
        submit {
            val token = session.token(sessionRevision)
            if (token.isEmpty()) { failForOrder(orderId, "请先登录 U净"); return@submit }
            val reply = try { api.alipay(token, orderId, subject, deviceId) } catch (e: Exception) {
                failForOrder(orderId, "网络异常，请稍后重试"); return@submit
            }
            val payload = reply.optJSONObject("data")
            if (!api.succeeded(reply) || payload == null) {
                failForOrder(orderId, laundryScanIssue(reply) ?: "未能获取支付宝支付信息"); return@submit
            }
            val info = payload.optJSONObject("payInfo") ?: payload
            val url = info.optString("url", "")
            if (url.isNotEmpty() && !savePayLink(token, orderId, url)) {
                failForOrder(orderId, "订单状态已变化或未能保存，请刷新"); return@submit
            }
            val query = payload.optBoolean("skipPay", false) || payload.optBoolean("jumpToQuery", false)
            if (query) {
                updateForOrder(orderId) { it.copy(busy = false, awaitingPay = true, message = "等待 U净确认付款结果", error = "") }
                return@submit
            }
            if (url.isEmpty()) {
                failForOrder(orderId, "U净未返回可拉起的支付宝链接，请在 U净官方 App 完成这笔订单")
                return@submit
            }
            if (!session.current(sessionRevision) || readOrderId() != orderId || state.orderId != orderId) return@submit
            val opened = openAlipay(url)
            if (!opened) {
                failForOrder(orderId, "未能拉起支付宝，请确认已安装支付宝后再试")
                return@submit
            }
            updateForOrder(orderId) {
                it.copy(busy = false, awaitingPay = true, message = "已打开支付宝，付款并启动后返回这里自动核对", error = "")
            }
        }
    }

    /** Server-side payment confirmation (`payStatus`); status 3 means paid. */
    fun checkPay() {
        if (busy()) return
        val orderId = state.orderId.ifEmpty { readOrderId() }
        if (!validOrder(orderId)) return
        update {
            val restored = it.orderId.ifEmpty { orderId }
            it.copy(
                orderId = restored,
                busy = true,
                checkedPay = it.checkedPay || persistedConfirmed(orderId),
                error = "",
            )
        }
        submit {
            val token = session.token(sessionRevision)
            if (token.isEmpty()) { orderRefreshFailed(orderId, "请先登录 U净"); return@submit }
            val reply = try { api.lastPayStatus(token, orderId) } catch (e: Exception) {
                orderRefreshFailed(orderId, "网络异常，请稍后重试"); return@submit
            }
            val status = reply.optJSONObject("data")?.opt("status")?.toString()?.trim()?.toIntOrNull()
            if (api.succeeded(reply) && status == 3) {
                if (closed || !session.current(sessionRevision) || state.orderId != orderId) return@submit
                // 付款确认必须与同会话、同订单绑定落盘；写入门禁失败时不把确认归到别的订单。
                val saved = session.writeOrder(sessionRevision, token, orderId) { editor ->
                    if (closed) return@writeOrder false
                    editor.putString(PAY_CONFIRMED_KEY, orderId).commit()
                }
                if (!saved) { orderRefreshFailed(orderId, "订单状态已变化或未能保存，请刷新"); return@submit }
                updateForOrder(orderId) {
                    it.copy(
                        busy = false, checkedPay = true, awaitingPay = false, error = "",
                        message = CONFIRMED_WAIT_MESSAGE,
                    )
                }
                refreshOrder(alreadyBusy = true)
            } else {
                updateForOrder(orderId) {
                    val confirmed = it.checkedPay
                    it.copy(
                        busy = false,
                        checkedPay = confirmed,
                        awaitingPay = if (confirmed) false else it.awaitingPay,
                        message = if (confirmed) CONFIRMED_WAIT_MESSAGE else "暂未确认付款，可稍后再查询",
                        error = "",
                    )
                }
            }
        }
    }

    /** For paid-but-not-started orders (status 20): reopen the Alipay mini-program start page. */
    fun reopenAlipay() {
        if (busy()) return
        val orderId = state.orderId
        if (!validOrder(orderId)) { fail("订单编号无效"); return }
        if (state.orderStatus != 20) { fail("只有已支付待启动的订单才能返回支付宝启动"); return }
        update { it.copy(busy = true, error = "", message = "正在返回支付宝…") }
        submit {
            if (readOrderId() != orderId) { fail("订单状态已变化，请刷新"); return@submit }
            val saved = prefs.getString("orderAlipayUrl", "").orEmpty()
            var url = if (orderId == prefs.getString("orderAlipayOrder", "")) saved else ""
            if (url.isEmpty()) {
                val token = session.token(sessionRevision)
                if (token.isEmpty()) { fail("请先登录 U净"); return@submit }
                val subject = prefs.getString("orderServiceSubjectId", prefs.getString("serviceSubjectId", "")).orEmpty()
                val deviceId = prefs.getString("orderDeviceId", "").orEmpty()
                if (subject.isNotEmpty() && deviceId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) {
                    val reply = runCatching { api.alipay(token, orderId, subject, deviceId) }.getOrNull()
                    val payload = reply?.optJSONObject("data")
                    val info = payload?.optJSONObject("payInfo") ?: payload
                    url = info?.optString("url", "").orEmpty()
                    if (url.isNotEmpty() && !savePayLink(token, orderId, url)) {
                fail("订单状态已变化或未能保存，请刷新"); return@submit
            }
                }
            }
            if (url.isNotEmpty() && session.current(sessionRevision) && readOrderId() == orderId && openAlipay(url)) {
                update { it.copy(busy = false, awaitingStart = true, message = "已打开支付宝，请从最近使用的小程序启动洗衣机", error = "") }
            } else {
                update { it.copy(busy = false, message = "没有找到支付宝启动页，请到支付宝小程序里启动", error = "") }
            }
        }
    }

    fun dismissError() = update { it.copy(error = "") }

    // ------------------------------------------------------------------ internals

    private fun submit(task: () -> Unit) {
        try {
            executor.execute {
                try { task() } catch (e: Exception) {
                    if (!closed) fail("网络异常，请稍后重试")
                }
            }
        } catch (_: Exception) {
            fail("操作未能执行，请稍后重试")
        }
    }

    private fun loadPrograms(token: String, deviceId: String, payload: JSONObject) {
        val reply = runCatching { api.programs(token, deviceId) }.getOrNull()
        val data = reply?.optJSONObject("data")
        if (reply == null || !api.succeeded(reply) || data == null) {
            update {
                it.copy(
                    busy = false,
                    message = if (it.available) {
                        if (fromFavorite) "档位读取失败，请稍后重试" else "档位读取失败，请重新扫码或稍后重试"
                    } else (it.reason.ifBlank { "U净尚未确认这台洗衣机可用" }),
                )
            }
            return
        }
        val models = data.optJSONArray("deviceWashModel") ?: JSONArray()
        val programs = ArrayList<ScanProgram>(models.length())
        var defaultIndex = -1
        for (i in 0 until models.length()) {
            val model = models.optJSONObject(i) ?: continue
            val id = model.opt("workModelId")?.toString()?.toLongOrNull() ?: continue
            val name = model.optString("workModelName").trim()
            if (name.isEmpty() || laundryScanEnabled(model.opt("hide"))) continue
            // prices are in cents; prefer the existing options projection (cents), else the same
            // fallback the old page used: promotionPrice when > 0, otherwise basePrice.
            val raw = model.opt("cents")?.toString()?.toDoubleOrNull()
                ?: model.opt("promotionPrice")?.toString()?.toDoubleOrNull()?.takeIf { it > 0 }
                ?: model.opt("basePrice")?.toString()?.toDoubleOrNull()
            val cents = raw?.toInt() ?: 0
            if (laundryScanEnabled(model.opt("isDefault"))) defaultIndex = programs.size
            programs += ScanProgram(id, name, model.optString("time"), cents)
        }
        update {
            it.copy(
                busy = false,
                storeName = data.optString("storeName", it.storeName),
                deviceLabel = laundryScanDeviceLabelFrom(data, payload, it.deviceLabel),
                    originalDeviceName = data.optString("deviceName").trim().ifBlank {
                        payload.optString("deviceName").trim().ifBlank { it.originalDeviceName }
                    },
                // The scan payload does not carry the full order context; the programs payload
                // supplies deviceTypeId / storeId / moduleType / serviceSubjectId (same as the old
                // page's loadPrograms), and createOrder validates these fields.
                storeId = data.optString("storeId").ifBlank { it.storeId },
                deviceTypeId = data.optInt("deviceTypeId", it.deviceTypeId),
                moduleType = data.optInt("moduleType", it.moduleType),
                serviceSubjectId = data.optString("serviceSubjectId").ifBlank { it.serviceSubjectId },
                temperatureEnabled = laundryScanEnabled(data.opt("isWashTemperatureEnable")),
                requiresSupplies = laundryScanEnabled(data.opt("isForceDetergent")) || laundryScanEnabled(data.opt("isForceDisinfectant")),
                programs = programs,
                selected = when {
                    programs.isEmpty() -> -1
                    it.selected in programs.indices -> it.selected
                    defaultIndex in programs.indices -> defaultIndex
                    else -> 0
                },
                message = when {
                    programs.isEmpty() -> if (fromFavorite) "没有读到可用档位，请稍后重试" else "没有读到可用档位，请重新扫码"
                    it.orderId.isNotEmpty() -> "已找到这台机器的订单"
                    !it.available -> it.reason.ifBlank { "U净尚未确认这台洗衣机可用" }
                    else -> "请选择洗衣档位后下单"
                },
            )
        }
    }

    private fun orderMessage(status: Int, confirmed: Boolean): String {
        // 付款已由服务端确认时，旧详情（10）、确认中（17）或缺失状态都只显示等待更新。
        if (confirmed && (status == 10 || status == 17 || status < 0)) return CONFIRMED_WAIT_MESSAGE
        return when (status) {
            10 -> "订单待支付，请前往支付宝付款"
            17 -> "支付确认中，请稍后查询"
            20 -> "已支付，请在支付宝小程序中启动洗衣机"
            21 -> "洗衣机启动中，请留意机器提示"
            40 -> "洗衣中，完成后会自动刷新"
            in 50..54 -> if (fromFavorite) "订单已结束" else "订单已结束，可重新扫码"
            -1 -> "订单状态待确认，请稍后查询"
            else -> "订单状态：$status"
        }
    }

    private fun savePayLink(token: String, orderId: String, url: String) =
        session.writeOrder(sessionRevision, token, orderId) {
            !closed && it.putString("orderAlipayUrl", url).putString("orderAlipayOrder", orderId).commit()
        }
}
