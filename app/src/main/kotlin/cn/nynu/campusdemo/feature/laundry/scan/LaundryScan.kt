package cn.nynu.campusdemo.feature.laundry.scan

import android.content.Context
import cn.nynu.campusdemo.laundryOrder
import cn.nynu.campusdemo.CampusServiceMessages
import cn.nynu.campusdemo.UjingApi
import cn.nynu.campusdemo.feature.laundry.HomeLaundryUsage
import cn.nynu.campusdemo.feature.laundry.UjingSessionRules
import cn.nynu.campusdemo.feature.laundry.removeLaundryOrder
import cn.nynu.campusdemo.feature.laundry.UjingVaultSessionBackend
import cn.nynu.campusdemo.feature.laundry.UjingFavoritesStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

internal data class ScanProgram(
    val id: Long,
    val name: String,
    val minutes: String,
    val cents: Int,
)

internal data class LaundryScanState(
    val busy: Boolean = false,
    val message: String = "",
    val error: String = "",
    val scanned: Boolean = false,
    val qrCode: String = "",
    val deviceLabel: String = "",
    val originalDeviceName: String = "",
    val storeName: String = "",
    val available: Boolean = false,
    val reason: String = "",
    val deviceId: String = "",
    val storeId: String = "",
    val deviceTypeId: Int = 0,
    val moduleType: Int = -1,
    val serviceSubjectId: String = "",
    val temperatureEnabled: Boolean = false,
    val requiresSupplies: Boolean = false,
    val programs: List<ScanProgram> = emptyList(),
    val selected: Int = -1,
    val temperature: Int = 1,
    val orderId: String = "",
    val orderStatus: Int = -1,
    val orderTitle: String = "",
    val awaitingPay: Boolean = false,
    val awaitingStart: Boolean = false,
    val checkedPay: Boolean = false,
)

/**
 * Native U净 scan → device → order → Alipay handoff flow (slice 2/3).
 *
 * QR text is sent unchanged to `scan` (the QR encodes the machine/device info; the server resolves
 * the device). After `createOrder`, `alipay` returns a link that opens the Alipay mini-program; the
 * user pays and starts the machine there, then returns to this app. Payment success is never
 * inferred locally: only the server `payStatus` / `orderDetail` results are shown. Order prefs use
 * the same keys as the old `ujing` path so the old page fallback stays consistent.
 */
internal class LaundryScanController(
    context: Context,
    private val openAlipay: (String) -> Boolean,
    private val onState: (LaundryScanState) -> Unit,
) {
    private val app = context.applicationContext
    private val session = UjingVaultSessionBackend(app)
    private val sessionRevision = session.revision()
    private val prefs = app.getSharedPreferences(UjingSessionRules.PREFS, Context.MODE_PRIVATE)
    private val executor = Executors.newSingleThreadExecutor()
    private var state = LaundryScanState()
    @Volatile private var closed = false
    /** 当前流程由收藏设备进入：面板不提供扫码/相册按钮，提示文案不再要求「重新扫码」。 */
    @Volatile private var fromFavorite = false

    private fun rescanOrRetry(prefix: String): String =
        if (fromFavorite) "$prefix，请稍后重试" else "$prefix，请重新扫码"

    @Synchronized private fun update(block: (LaundryScanState) -> LaundryScanState) {
        if (closed || !session.current(sessionRevision)) return
        state = block(state)
        onState(state)
    }

    @Synchronized private fun busy(): Boolean = state.busy

    private fun fail(message: String, clearBusy: Boolean = true) {
        update { it.copy(busy = if (clearBusy) false else it.busy, error = message, message = "") }
    }

    private fun readOrderId(): String = session.session().orderId
    private fun validOrder(id: String): Boolean = id.matches(Regex("[0-9]{1,32}")) && !id.matches(Regex("0+"))

    /** Reads the persisted order (if any) so returning to the app resumes the order state. */
    fun start() {
        val saved = readOrderId()
        if (validOrder(saved)) {
            update { it.copy(orderId = saved) }
            run { refreshOrder() }
        } else {
            update { it.copy(message = "扫描洗衣机上的二维码开始") }
        }
    }

    fun onResume() {
        if (state.awaitingPay) checkPay() else if (state.orderId.isNotEmpty()) refreshOrder()
    }

    fun close() {
        closed = true
        executor.shutdownNow()
    }

    /** Favorites run the exact same scan contract; no stored label supplies equipment capabilities. */
    fun useFavorite(deviceId: String) {
        if (busy() || validOrder(readOrderId()) || session.session().orderPending) return
        fromFavorite = true
        val code = UjingFavoritesStore.washerQr(app, deviceId)
        if (code == null) {
            fail("收藏缺少可用的设备二维码，请取消收藏后重新扫码。")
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
            val reply = UjingApi.scan(token, qr)
            val body = reply.optJSONObject("data")
            val payload = body?.optJSONObject("result")
            if (!UjingApi.succeeded(reply) || payload == null) {
                fail(issue(reply) ?: "二维码未返回可识别的洗衣机")
                return@submit
            }
            val deviceId = payload.optString("deviceId")
            // Fail before program lookup or order bookkeeping if a stored code no longer identifies its washer.
            if (expectedDeviceId != null && deviceId != expectedDeviceId) {
                fail("收藏的二维码与原设备不一致，请取消收藏后重新扫码。")
                return@submit
            }
            val found = payload.optString("orderId")
            val available = enabled(payload.opt("createOrderEnabled"))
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
                        .remove("orderPending").commit()
                } else if (pending && deviceId.isNotEmpty() && deviceId == prefs.getString("orderDeviceId", "") && available) {
                    editor.removeLaundryOrder().commit()
                } else true
            }
            if (!saved) { fail("订单状态已变化或未能保存，请重试"); return@submit }
            val orderId = if (existing) found else ""
            update {
                it.copy(
                    busy = false,
                    scanned = true,
                    deviceId = deviceId,
                    deviceLabel = deviceLabel(payload),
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
                editor.putBoolean("orderPending", true).putString("orderDeviceId", current.deviceId)
                    .putString("orderStoreId", current.storeId).putInt("orderDeviceTypeId", current.deviceTypeId)
                    .putInt("orderModuleType", current.moduleType).putString("orderServiceSubjectId", subject).commit()
            }
            if (!claimed) { fail("无法记录下单状态，请先查询已有订单"); return@submit }
            val body = JSONObject().put("type", 1).put("deviceId", current.deviceId)
                .put("deviceTypeId", current.deviceTypeId).put("deviceWashModelId", program.id)
                .put("storeId", current.storeId)
            if (current.temperatureEnabled && current.temperature != 0) body.put("washTemperatureId", current.temperature)
            val reply = try { UjingApi.createOrder(token, body) } catch (e: Exception) { fail("网络异常，请稍后重试"); return@submit }
            val created = reply.optJSONObject("data")?.optString("orderId").orEmpty()
            if (UjingApi.succeeded(reply) && validOrder(created)) {
                val saved = session.writeOrder(sessionRevision, token) { editor ->
                    if (closed || !session.session().orderPending || readOrderId().isNotEmpty() ||
                        prefs.getString("orderDeviceId", "") != current.deviceId) return@writeOrder false
                    editor.putString("orderId", created).remove("orderPending").commit()
                }
                if (!saved) { fail("订单已创建，本机未能记录，请重新查询已有订单"); return@submit }
                update { it.copy(busy = false, orderId = created, orderStatus = -1, message = "订单已创建", error = "") }
                refreshOrder(alreadyBusy = true)
            } else {
                val reason = issue(reply) ?: "下单结果未确认"
                fail(if (fromFavorite) "$reason，请稍后重试查询已有订单" else "$reason，请重新扫码查询已有订单")
            }
        }
    }

    /** Refreshes the order detail; on resume also used to confirm that the Alipay step completed. */
    fun refreshOrder(alreadyBusy: Boolean = false) {
        if (!alreadyBusy && busy()) return
        val orderId = state.orderId.ifEmpty { readOrderId() }
        if (!validOrder(orderId)) return
        if (!alreadyBusy) update { it.copy(busy = true, error = "", message = "正在查询订单…") }
        submit {
            val token = session.token(sessionRevision)
            if (token.isEmpty()) { fail("请先登录 U净"); return@submit }
            val reply = try { UjingApi.orderDetail(token, orderId) } catch (e: Exception) { fail("网络异常，请稍后重试"); return@submit }
            val payload = reply.optJSONObject("data")
            if (!UjingApi.succeeded(reply) || payload == null) {
                fail(issue(reply) ?: "订单状态查询失败")
                return@submit
            }
            val status = payload.optInt("status", -1)
            val saved = session.writeOrder(sessionRevision, token, orderId) { editor ->
                if (closed) return@writeOrder false
                if (status == 40 || status == 50) HomeLaundryUsage.save(prefs, session.session().phone, orderId)
                if (status in 50..54) editor.removeLaundryOrder().commit()
                else {
                    val summary = laundryOrder(JSONObject().put("status", status)
                        .put("remainTime", payload.opt("remainTime")).put("now", System.currentTimeMillis()))
                        .put("id", orderId).put("title", orderTitle(payload).take(96))
                    editor.putString("homeOrder", summary.toString()).commit()
                }
            }
            if (!saved) { fail("订单状态已变化或未能保存，请刷新"); return@submit }
            update {
                it.copy(
                    busy = false,
                    orderId = orderId,
                    orderStatus = status,
                    orderTitle = orderTitle(payload),
                    awaitingPay = false,
                    awaitingStart = status == 20,
                    checkedPay = status == 3,
                    error = "",
                    message = orderMessage(status),
                )
            }
        }
    }

    /** Opens Alipay with the payment link for a pending order (status 10). */
    fun pay() {
        if (busy()) return
        val orderId = state.orderId
        val deviceId = state.deviceId.ifEmpty { prefs.getString("orderDeviceId", "").orEmpty() }
        val subject = prefs.getString("orderServiceSubjectId", prefs.getString("serviceSubjectId", "")).orEmpty()
        if (!validOrder(orderId)) { fail(rescanOrRetry("订单编号无效")); return }
        if (!deviceId.matches(Regex("[A-Za-z0-9_-]{1,128}")) || !subject.matches(Regex("[A-Za-z0-9_-]{1,128}"))) {
            fail(rescanOrRetry("订单缺少支付所需信息"))
            return
        }
        update { it.copy(busy = true, error = "", message = "正在打开支付宝…") }
        submit {
            val token = session.token(sessionRevision)
            if (token.isEmpty()) { fail("请先登录 U净"); return@submit }
            val reply = try { UjingApi.alipay(token, orderId, subject, deviceId) } catch (e: Exception) { fail("网络异常，请稍后重试"); return@submit }
            val payload = reply.optJSONObject("data")
            if (!UjingApi.succeeded(reply) || payload == null) { fail(issue(reply) ?: "未能获取支付宝支付信息"); return@submit }
            val info = payload.optJSONObject("payInfo") ?: payload
            val url = info.optString("url", "")
            if (url.isNotEmpty() && !savePayLink(token, orderId, url)) {
                fail("订单状态已变化或未能保存，请刷新"); return@submit
            }
            val query = payload.optBoolean("skipPay", false) || payload.optBoolean("jumpToQuery", false)
            if (query) {
                update { it.copy(busy = false, awaitingPay = true, message = "等待 U净确认付款结果", error = "") }
                return@submit
            }
            if (url.isEmpty()) {
                fail("U净未返回可拉起的支付宝链接，请在 U净官方 App 完成这笔订单")
                return@submit
            }
            if (!session.current(sessionRevision) || readOrderId() != orderId) return@submit
            val opened = openAlipay(url)
            if (!opened) {
                fail("未能拉起支付宝，请确认已安装支付宝后再试")
                return@submit
            }
            update { it.copy(busy = false, awaitingPay = true, message = "已打开支付宝，付款并启动后返回这里自动核对", error = "") }
        }
    }

    /** Server-side payment confirmation (`payStatus`); status 3 means paid. */
    fun checkPay() {
        if (busy()) return
        val orderId = state.orderId.ifEmpty { readOrderId() }
        if (!validOrder(orderId)) return
        update { it.copy(busy = true, error = "") }
        submit {
            val token = session.token(sessionRevision)
            if (token.isEmpty()) { fail("请先登录 U净"); return@submit }
            val reply = try { UjingApi.lastPayStatus(token, orderId) } catch (e: Exception) { fail("网络异常，请稍后重试"); return@submit }
            val status = reply.optJSONObject("data")?.opt("status")?.toString()?.toIntOrNull()
            if (UjingApi.succeeded(reply) && status == 3) {
                update { it.copy(busy = false, checkedPay = true, awaitingPay = false, message = "支付成功，正在确认订单…") }
                refreshOrder(alreadyBusy = true)
            } else {
                update {
                    it.copy(
                        busy = false,
                        checkedPay = false,
                        message = "暂未确认付款，可稍后再查询",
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
                    val reply = runCatching { UjingApi.alipay(token, orderId, subject, deviceId) }.getOrNull()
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
        val reply = runCatching { UjingApi.programs(token, deviceId) }.getOrNull()
        val data = reply?.optJSONObject("data")
        if (reply == null || !UjingApi.succeeded(reply) || data == null) {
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
            if (name.isEmpty() || enabled(model.opt("hide"))) continue
            // prices are in cents; prefer the existing options projection (cents), else the same
            // fallback the old page used: promotionPrice when > 0, otherwise basePrice.
            val raw = model.opt("cents")?.toString()?.toDoubleOrNull()
                ?: model.opt("promotionPrice")?.toString()?.toDoubleOrNull()?.takeIf { it > 0 }
                ?: model.opt("basePrice")?.toString()?.toDoubleOrNull()
            val cents = raw?.toInt() ?: 0
            if (enabled(model.opt("isDefault"))) defaultIndex = programs.size
            programs += ScanProgram(id, name, model.optString("time"), cents)
        }
        update {
            it.copy(
                busy = false,
                storeName = data.optString("storeName", it.storeName),
                deviceLabel = deviceLabelFrom(data, payload, it.deviceLabel),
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
                temperatureEnabled = enabled(data.opt("isWashTemperatureEnable")),
                requiresSupplies = enabled(data.opt("isForceDetergent")) || enabled(data.opt("isForceDisinfectant")),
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

    private fun deviceLabel(payload: JSONObject): String = deviceLabelFrom(payload, payload, "")

    private fun deviceLabelFrom(data: JSONObject, payload: JSONObject, fallback: String): String {
        val store = data.optString("storeName", payload.optString("storeName", "")).trim()
        val deviceNo = data.optString("deviceNo", payload.optString("deviceNo", "")).trim()
        val name = data.optString("deviceName", payload.optString("deviceName", "")).trim()
        val label = listOf(store, deviceNo.ifEmpty { name }).filter { it.isNotEmpty() }.joinToString(" · ")
        return label.ifEmpty { fallback }
    }

    private fun orderTitle(payload: JSONObject): String {
        val store = payload.optString("storeName").trim()
        val deviceNo = payload.optString("deviceNo").trim()
        val model = payload.optJSONObject("deviceWashModel")?.optString("workModelName").orEmpty().trim()
        return listOf(store, deviceNo, model).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    private fun orderMessage(status: Int): String = when (status) {
        10 -> "订单待支付，请前往支付宝付款"
        17 -> "支付确认中，请稍后查询"
        20 -> "已支付，请在支付宝小程序中启动洗衣机"
        21 -> "洗衣机启动中，请留意机器提示"
        in 50..54 -> if (fromFavorite) "订单已结束" else "订单已结束，可重新扫码"
        else -> "订单状态：$status"
    }

    private fun issue(reply: JSONObject?): String? {
        if (reply == null) return null
        val code = reply.optInt("code", -999)
        val msg = reply.optString("msg")
        val text = CampusServiceMessages.laundry(code, msg)
        return text.ifBlank { null }
    }

    private fun enabled(value: Any?): Boolean = when (value) {
        null, JSONObject.NULL -> false
        is Boolean -> value
        is Number -> value.toDouble() != 0.0
        is String -> value == "1" || value.equals("true", ignoreCase = true)
        else -> false
    }

    private fun savePayLink(token: String, orderId: String, url: String) =
        session.writeOrder(sessionRevision, token, orderId) {
            !closed && it.putString("orderAlipayUrl", url).putString("orderAlipayOrder", orderId).commit()
        }
}
