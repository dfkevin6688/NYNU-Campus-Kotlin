package cn.nynu.campusdemo.feature.water

import cn.nynu.campusdemo.services
import cn.nynu.campusdemo.common.ExitFence
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.common.identityPrefs
import android.content.Context
import android.content.SharedPreferences
import cn.nynu.campusdemo.CampusServiceMessages
import cn.nynu.campusdemo.IlifeCallFlow
import cn.nynu.campusdemo.IlifeReadApi
import cn.nynu.campusdemo.IlifeReadResponses
import cn.nynu.campusdemo.IlifeUrlOpener
import cn.nynu.campusdemo.feature.learning.LearningVault
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

// A completed read may resume after sign-out. Check ownership and apply the local edit
// inside the same fence as logout, even if the new account happens to reuse a scope.
internal fun ExitFence.writeWaterSummary(
    revision: Long, scope: String?, pending: () -> Boolean, current: () -> String?, edit: () -> Unit
) = use(revision, pending, Unit) {
    if (!scope.isNullOrBlank() && scope == current()) edit()
}

internal class WaterNativeController(
    context: Context,
    private val reads: IlifeReadApi = IlifeReadApi.live,
    private val clock: java.time.Clock = java.time.Clock.system(ZoneId.of("Asia/Shanghai")),
    private val onState: (WaterNativeState) -> Unit,
) {
    private val app = context.applicationContext
    private val vault = LearningVault(app, "ilife")
    private val prefs: SharedPreferences = app.getSharedPreferences("water-native", Context.MODE_PRIVATE)
    private val callFlow = IlifeCallFlow.live(app, vault, IlifeUrlOpener { })
    private val executor = Executors.newSingleThreadExecutor()
    private val zone = ZoneId.of("Asia/Shanghai")
    private var state = WaterNativeState()
    private class HomeRefresh(var ownsBusy: Boolean = true)
    private var homeRefresh: HomeRefresh? = null
    @Volatile private var closed = false
    private val polling = WaterPollWindow(android.os.SystemClock::elapsedRealtime)
    private var observation: WaterMeterObservation? = null
    private var authorizedSession: String? = null
    private var authorizedRevision: Long? = null
    private var billsRevision: Long? = null
    private var sawRunning = false
    private var estimateBaseline: Double? = null
    private val home = app.services()
    private val homeRevision = NativeExit.gate.revision
    private val homeScope = home.getString("scope", null)

    private fun editSummary(expected: Long, edit: () -> Unit) {
        NativeExit.gate.writeWaterSummary(homeRevision, homeScope,
            { app.identityPrefs().getBoolean("pendingLogout", false) }, { home.getString("scope", null) }) {
            if (!closed && vault.revision() == expected) edit()
        }
    }

    // Keep only completed, locally observed pours. Never store a device meter or account ID.
    private fun recordPour(expected: Long, liters: Double, estimated: Boolean = false) = editSummary(expected) {
        if (!liters.isFinite() || liters <= 0) return@editSummary
        val prefix = LocalDate.now(clock.withZone(zone)).toString() + "|"
        val key = if (estimated) "waterEstimatedPours" else "waterPours"
        val previous = home.getString(key, null)?.takeIf { it.startsWith(prefix) }?.split('|')
        val ml = (previous?.getOrNull(1)?.toLongOrNull() ?: 0L) + Math.round(liters * 1000)
        val count = (previous?.getOrNull(2)?.toIntOrNull() ?: 0) + 1
        home.edit().putString(key, "$prefix$ml|$count").remove("waterCost").apply()
    }

    @Synchronized private fun update(block: (WaterNativeState) -> WaterNativeState) {
        if (closed) return
        state = block(state)
        onState(state)
    }

    /** 是否被用户可见的请求占用；静默刷新期间仍允许用户操作（任务在单线程队列中顺序执行）。 */
    @Synchronized private fun busy(): Boolean = state.busy && !state.silent

    @Synchronized private fun startForeground(block: (WaterNativeState) -> WaterNativeState): Boolean {
        if (closed || state.working) return false
        homeRefresh?.ownsBusy = false
        update { block(it).copy(busy = true, silent = false) }
        return true
    }

    @Synchronized private fun startHomeRefresh(
        silent: Boolean,
        block: (WaterNativeState) -> WaterNativeState = { it },
    ): Boolean {
        if (closed || homeRefresh != null) return false
        homeRefresh = HomeRefresh()
        update { block(it).copy(busy = true, silent = silent) }
        return true
    }

    @Synchronized private fun finishHomeRefresh() {
        val refresh = homeRefresh ?: return
        homeRefresh = null
        if (refresh.ownsBusy && state.busy) update { it.copy(busy = false, silent = false) }
    }

    private fun fail(message: String) = update { it.copy(busy = false, silent = false, error = message, message = "") }

    @Synchronized fun close() {
        closed = true
        homeRefresh = null
        polling.stop()
        executor.shutdownNow()
    }

    fun start() {
        if (!prefs.getBoolean("terms", false)) {
            update { it.copy(stage = WaterStage.TERMS) }
            return
        }
        resolveSession()
    }

    fun acceptTerms() {
        prefs.edit().putBoolean("terms", true).apply()
        resolveSession()
    }

    private fun resolveSession() {
        update { it.copy(stage = WaterStage.CHECKING, busy = true, silent = true) }
        submit {
            if (token().isEmpty()) {
                update { it.copy(stage = WaterStage.LOGIN, busy = false, silent = false, phone = readPhone()) }
                refreshCaptchaInternal()
            } else {
                val started = startHomeRefresh(silent = true) { it.copy(stage = WaterStage.READY, favorites = loadFavorites()) }
                if (started) refreshHomeInternal()
            }
        }
    }

    fun refreshCaptcha() {
        if (busy()) return
        update { it.copy(message = "", error = "") }
        refreshCaptchaInternal()
    }

    fun sendCode(phone: String, captcha: String) {
        val target = phone.trim()
        val code = captcha.trim()
        if (!target.matches(Regex("\\d{11}"))) { fail("请输入 11 位手机号"); return }
        if (state.captchaUrl.isEmpty()) { fail("先点「获取图形码」"); return }
        if (code.isEmpty()) { fail("请输入图形验证码"); return }
        val seed = currentSeed
        if (!startForeground { it.copy(message = "正在发送…", error = "") }) return
        submit {
            val reply = callFlow.handle("sendCode", JSONObject().put("phone", target).put("captcha", code).put("seed", seed))
            if (reply.issue.isNotEmpty()) {
                fail(reply.issue)
            } else {
                update {
                    it.copy(
                        busy = false,
                        phone = target,
                        sentPhone = target,
                        captchaUrl = "",
                        message = "短信已发送，请填写验证码",
                    )
                }
            }
        }
    }

    fun login(phone: String, sms: String) {
        val target = phone.trim()
        val code = sms.trim()
        if (target != state.sentPhone || target.isEmpty()) { fail("请先为当前手机号发送短信验证码"); return }
        if (!code.matches(Regex("\\d{6}"))) { fail("请输入 6 位短信验证码"); return }
        if (!startForeground { it.copy(message = "正在登录…", error = "") }) return
        submit {
            val reply = callFlow.handle("login", JSONObject().put("phone", target).put("sms", code))
            if (reply.issue.isNotEmpty()) {
                fail(reply.issue)
            } else {
                val started = startHomeRefresh(silent = false) {
                    it.copy(stage = WaterStage.READY, phone = target, sentPhone = "", message = "登录成功", error = "")
                }
                if (started) refreshHomeInternal()
            }
        }
    }

    fun logout() {
        if (busy()) return
        val expected = vault.revision()
        submit {
            val reply = callFlow.handle("logout", JSONObject(), expected)
            if (reply.issue.isNotEmpty()) { fail(reply.issue); return@submit }
            billsRevision = null
            resetDevice()
            update {
                it.copy(
                    stage = WaterStage.LOGIN,
                    sentPhone = "",
                    phone = "",
                    bills = emptyList(),
                    billsLoaded = false,
                    todayCents = null,
                    message = "已退出登录",
                    error = "",
                )
            }
            refreshCaptchaInternal()
        }
    }

    fun scan(rawQr: String) {
        val qr = rawQr.trim()
        if (qr.isEmpty() || qr.length > 2048 || qr.any { it.isISOControl() }) {
            fail("没识别出二维码，请靠近屏幕并避开反光再拍")
            return
        }
        val did = waterDidFrom(qr)
        if (did == null) { fail("未识别到饮水机二维码"); return }
        scanDid(did)
    }

    /** `/dev/start`: authorizes this account on the terminal; the user still presses 启动 on the machine. */
    fun authorize() {
        if (busy() || state.authorized) return
        val did = state.did
        if (!did.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { fail("设备编号无效，请重新扫码"); return }
        if (!startForeground { it.copy(error = "", message = "正在授权这台饮水机…") }) return
        val expected = vault.revision()
        submit {
            val token = token()
            if (token.isEmpty() || vault.revision() != expected) { fail("请先登录慧生活"); return@submit }
            val scope = measuredScope(token)
            val unit = verifiedWaterMeterUnit(did)
            // An old scan result is not a valid baseline. Only read a fresh baseline for
            // a known meter unit; the current provider contract has no calibrated devices.
            val baseline = unit?.let {
                runCatching { IlifeReadResponses.status(reads.deviceStatus(did, token)) }
                    .getOrNull()?.takeIf { it.issue.isEmpty() && it.data.optInt("running", -1) == 99 }
                    ?.data?.optDouble("out")?.takeIf { it.isFinite() && it >= 0.0 }
            }
            val startedAt = System.currentTimeMillis()
            if (vault.revision() != expected) { fail("登录状态已变化，请重新扫码"); return@submit }
            val reply = callFlow.handle("start", JSONObject().put("did", did), expected)
            if (vault.revision() != expected) { fail("登录状态已变化，请重新扫码"); return@submit }
            if (reply.issue.isNotEmpty()) {
                fail(reply.issue)
            } else {
                polling.begin()
                sawRunning = false
                estimateBaseline = (baseline ?: state.out)?.takeIf { it.isFinite() && it >= 0.0 }
                authorizedSession = scope.takeIf { token == token() }
                authorizedRevision = expected
                observation = if (unit != null && baseline != null && authorizedSession != null)
                    WaterMeterObservation(did, unit, baseline, startedAt) else null
                update {
                    it.copy(
                        busy = false,
                        authorized = true, running = null, pourEnded = false,
                        measuredMl = null, estimatedLiters = null,
                        error = "",
                        message = WATER_START_HINT,
                    )
                }
            }
        }
    }

    /** Reads `/ui/app/dev/status`; while authorized reports live flow delta and detects the end. */
    fun pollVisible(value: Boolean) = polling.visible(value)

    @Synchronized fun poll() {
        if (polling.expire() && state.authorized) {
            observation = null
            authorizedSession = null
            estimateBaseline = null
            update { it.copy(authorized = false, measuredMl = null, estimatedLiters = null,
                message = "监测已结束，请在饮水机上确认结算") }
            return
        }
        val did = state.did
        if (state.busy || !state.authorized || did.isEmpty()) return
        val expected = authorizedRevision ?: return
        val ticket = polling.acquire() ?: return
        submit {
            try {
                if (!polling.current(ticket)) return@submit
                val token = token()
                if (token.isEmpty() || vault.revision() != expected) return@submit
                val reply = runCatching { reads.deviceStatus(did, token) }.getOrNull() ?: return@submit
                if (vault.revision() != expected) return@submit
                val status = IlifeReadResponses.status(reply)
                if (status.issue.isNotEmpty()) {
                    update { if (polling.current(ticket) && it.did == did) it.copy(message = status.issue) else it }
                    return@submit
                }
                val data = status.data
                val out = data.opt("out")?.toString()?.toDoubleOrNull()
                val running = data.opt("running")?.toString()?.toIntOrNull()
                val online = data.opt("online")?.toString()?.toIntOrNull()
                update { current ->
                    if (current.did != did || !polling.current(ticket) || !current.authorized) return@update current
                    val sameSession = !current.authorized ||
                        (authorizedSession == measuredScope(token) && vault.revision() == expected)
                    if (!sameSession) {
                        polling.stop()
                        observation = null
                        authorizedSession = null
                        estimateBaseline = null
                        return@update current.copy(authorized = false, measuredMl = null, estimatedLiters = null)
                    }
                    if (current.authorized && running == 1) sawRunning = true
                    val ended = current.authorized && sawRunning && running == 99
                    val estimatedLiters = if (current.authorized && (running == 1 || ended))
                        estimatedWaterLiters(estimateBaseline, out, current.estimatedLiters)
                    else current.estimatedLiters
                    val measurement = if (current.authorized)
                        observation?.observe(out, running, System.currentTimeMillis()) else null
                    measurement?.completed?.let { completed ->
                        editSummary(expected) { authorizedSession?.let { markMeasuredPour(it, completed) } }
                        recordPour(expected, completed.volumeMl / 1000.0)
                    }
                    if (ended) {
                        // Mirror only the local estimate shown in the completed pour dialog, never in the bill ledger.
                        if (verifiedWaterMeterUnit(did) == null && estimatedLiters != null) {
                            recordPour(expected, estimatedLiters, estimated = true)
                        }
                        polling.stop()
                        estimateBaseline = null
                        observation = null
                        authorizedSession = null
                    }
                    current.copy(
                        online = online,
                        running = running,
                        out = out ?: current.out,
                        measuredMl = if (current.authorized) measurement?.volumeMl else current.measuredMl,
                        estimatedLiters = estimatedLiters,
                        authorized = current.authorized && !ended,
                        pourEnded = ended,
                        message = if (ended) "" else current.message,
                    )
                }
            } finally { polling.release(ticket) }
        }
    }

    /** Stops live polling and clears the scanned device (next scan / 收藏 selection). */
    fun resetScan() {
        resetDevice()
        update { it.copy(message = "可以扫下一台设备了", error = "", favorites = loadFavorites()) }
    }

    fun selectFavorite(did: String) {
        if (busy() || state.authorized || did !in favoriteIds()) return
        // Reuse the same scan path by resolving device/status for the stored id.
        scanDid(did)
    }

    fun toggleFavorite() {
        val did = state.did
        if (did.isEmpty()) return
        val map = readDevices()
        val favorite = WaterDeviceStore.toggle(map, did, state.deviceName.ifBlank { "设备 $did" }, ownerKey())
        writeDevices(map)
        update { it.copy(favorite = favorite, favorites = loadFavorites(), message = if (favorite) "已收藏" else "已取消收藏") }
    }

    fun removeFavorite(did: String) {
        val map = readDevices()
        WaterDeviceStore.remove(map, did)
        writeDevices(map)
        update { it.copy(favorites = loadFavorites(), favorite = if (state.did == did) false else state.favorite) }
    }

    /**
     * One-time merge of favourites/devices saved by the old water page in WebView localStorage
     * (`nynu-water-devices-v1`). Native-only entries are kept; an old favourite=true wins.
     */
    fun importLegacyDevices(raw: String?) {
        if (raw.isNullOrBlank()) return
        val map = readDevices()
        val changed = WaterDeviceStore.mergeLegacy(map, raw) ?: return
        if (changed) writeDevices(map)
        if (changed || state.favorites.isEmpty()) {
            update { it.copy(favorites = loadFavorites(), favorite = if (it.did.isNotEmpty()) favoriteIds().contains(it.did) else it.favorite) }
        }
    }

    /** Bill detail from the existing `/bill/view-full` read mapping (`IlifeReadResponses.billDetail`). */
    fun openBill(id: String) {
        if (id.isEmpty() || !startForeground { it.copy(error = "") }) return
        submit {
            val token = token()
            if (token.isEmpty()) { fail("请先登录慧生活"); return@submit }
            val reply = runCatching { reads.billFull(id, token) }.getOrNull()
            if (reply == null) { fail("网络异常，请稍后重试"); return@submit }
            val mapped = IlifeReadResponses.billDetail(reply)
            if (mapped.issue.isNotEmpty()) { fail(mapped.issue); return@submit }
            val data = mapped.data
            val detail = waterBillDetail(id, data) { billTime(it) }
            update { it.copy(busy = false, billDetail = detail, error = "") }
        }
    }

    fun closeBill() = update { it.copy(billDetail = null) }

    /** Edits the local label of a favourite device (saved in `water-native` prefs). */
    fun renameFavorite(did: String, label: String) {
        if (did.isEmpty()) return
        val map = readDevices()
        WaterDeviceStore.rename(map, did, label, ownerKey())
        writeDevices(map)
        update { it.copy(favorites = loadFavorites(), message = "已保存备注") }
    }

    /**
     * 刷新首页账单/今日消费/积分。silent=true 用于进入页面或回到前台：不显示加载动画；
     * 手动刷新（silent=false）在静默刷新进行中点击时，转为可见刷新而不重复请求。
     */
    @Synchronized fun refreshHome(silent: Boolean = false) {
        if (closed || state.stage != WaterStage.READY) return
        val active = homeRefresh
        if (active != null) {
            if (active.ownsBusy && state.busy && state.silent && !silent) update { it.copy(silent = false) }
            return
        }
        if (!state.busy && startHomeRefresh(silent) { it.copy(error = "") }) submit { refreshHomeInternal() }
    }

    // ------------------------------------------------------------------ internals

    private fun scanDid(did: String) {
        if (did.isEmpty()) return
        val started = startForeground {
            it.copy(
                error = "", message = "正在读取饮水机信息…",
                did = did, deviceName = "", deviceAddress = "", cash = null, gift = null,
                favorite = favoriteIds().contains(did), pourEnded = false, online = null, running = null, out = null,
                authorized = false, measuredMl = null, estimatedLiters = null,
            )
        }
        if (!started) return
        polling.stop()
        submit {
            val token = token()
            if (token.isEmpty()) { fail("请先登录慧生活"); return@submit }
            val deviceReply = runCatching { reads.deviceHome(did, token) }.getOrNull()
            if (deviceReply == null) { fail("网络异常，请稍后重试"); return@submit }
            val device = IlifeReadResponses.device(deviceReply)
            if (device.issue.isNotEmpty()) { fail(device.issue); return@submit }
            val statusReply = runCatching { reads.deviceStatus(did, token) }.getOrNull()
            val status = statusReply?.let { IlifeReadResponses.status(it) }
            val data = device.data
            val statusData = status?.data
            val name = data.optString("name")
            val address = data.optString("address").trim()
            rememberDevice(did, name, address)
            update {
                it.copy(
                    busy = false,
                    did = did,
                    deviceName = name,
                    deviceAddress = address,
                    cash = data.opt("cash")?.toString()?.toDoubleOrNull(),
                    gift = data.opt("gift")?.toString()?.toDoubleOrNull(),
                    favorite = favoriteIds().contains(did),
                    online = statusData?.opt("online")?.toString()?.toIntOrNull(),
                    running = statusData?.opt("running")?.toString()?.toIntOrNull(),
                    out = statusData?.opt("out")?.toString()?.toDoubleOrNull(),
                    favorites = loadFavorites(),
                    message = if (status != null && status.issue.isNotEmpty()) status.issue else "",
                )
            }
        }
    }

    private fun refreshHomeInternal() {
        val expected = vault.revision()
        try {
            readHome(expected)
        } catch (_: Exception) {
            if (currentHomeRead(expected)) update { it.copy(error = "网络异常，请稍后重试", message = "") }
        } finally {
            finishHomeRefresh()
        }
    }

    private fun currentHomeRead(revision: Long) = !closed && vault.revision() == revision

    private fun readHome(expected: Long) {
        val token = token()
        if (!currentHomeRead(expected)) return
        if (token.isEmpty()) {
            update { it.copy(busy = false, silent = false, stage = WaterStage.LOGIN) }
            refreshCaptchaInternal()
            return
        }
        val spendDate = LocalDate.now(clock.withZone(zone))
        val sameBillsSession = billsRevision == expected
        if (!sameBillsSession) update {
            it.copy(todayCents = null, todayDay = null, bills = emptyList(), billsLoaded = false, billDetail = null)
        }
        var today = state.todayCents.takeIf { sameBillsSession && state.todayDay == spendDate }
        var bills: List<WaterBillRow> = if (sameBillsSession) state.bills else emptyList()
        var loaded = sameBillsSession && state.billsLoaded
        var issue = ""
        var expired = false

        val billsReply = runCatching { reads.bills(token) }.getOrNull()
        if (!currentHomeRead(expected)) return
        val todayReply = billsReply?.let { first ->
            runCatching { reads.spendOn(token, spendDate, first) }.getOrNull()
        }
        if (!currentHomeRead(expected)) return
        if (todayReply != null) {
            if (todayReply.optInt("code", 0) in listOf(-21, -99)) expired = true
            val problem = IlifeReadResponses.todaySpend(JSONObject(), todayReply)
            if (problem.isEmpty()) {
                today = todayReply.optLong("cents", 0L)
                if (todayReply.has("cents") && !todayReply.isNull("cents") && today >= 0) {
                    editSummary(expected) { home.edit().putString("waterCost", "$spendDate|$today").apply() }
                }
            } else if (issue.isEmpty()) issue = problem
        }

        if (billsReply == null) issue = "账单暂未同步，请稍后重试"
        if (billsReply != null) {
            if (billsReply.optInt("code", 0) in listOf(-21, -99)) expired = true
            val mapped = IlifeReadResponses.bills(billsReply)
            if (mapped.issue.isNotEmpty()) {
                if (issue.isEmpty()) issue = mapped.issue
            } else {
                loaded = true
                val list = waterBillRows(mapped.data) { billTime(it) }
                val measured = if (token == token()) matchWaterVolumes(list, measuredPours(measuredScope(token))) else emptyMap()
                bills = list.sortedByDescending { it.millis }.map { it.copy(volumeMl = measured[it.id]) }
                if (list.isNotEmpty() && issue.isEmpty() && today == null) {
                    // No separate today record: never invent one from bills.
                }
            }
        }

        editSummary(expected) {
            home.edit().putString("waterBillIssue", if (issue.isNotEmpty() || todayReply == null || todayReply.optLong("cents",-1L) < 0)
                spendDate.toString() else "").apply()
        }
        if (!currentHomeRead(expected)) return
        if (expired) {
            val logout = callFlow.handle("logout", JSONObject(), expected)
            if (logout.issue.isNotEmpty()) {
                if (currentHomeRead(expected)) update { it.copy(error = logout.issue, message = "") }
                return
            }
            billsRevision = null
            resetDevice()
            update {
                it.copy(
                    busy = false, silent = false, stage = WaterStage.LOGIN, phone = "", sentPhone = "",
                    bills = emptyList(), billsLoaded = false, todayCents = null,
                    message = "登录已过期，请重新登录", error = "",
                )
            }
            refreshCaptchaInternal()
            return
        }
        update {
            if (!currentHomeRead(expected)) return@update it
            billsRevision = expected
            it.copy(
                todayCents = today.takeIf { spendDate == LocalDate.now(clock.withZone(zone)) },
                todayDay = spendDate,
                bills = bills,
                billsLoaded = loaded,
                billsIssue = if (loaded) "" else issue,
                favorites = loadFavorites(),
                message = if (issue.isEmpty()) "" else issue,
            )
        }
    }

    private fun refreshCaptchaInternal() {
        val seed = Math.random().toString()
        currentSeed = seed
        val url = "https://i.ilife798.com/api/v1/captcha/?s=" + URLEncoder.encode(seed, "UTF-8") + "&r=" + System.currentTimeMillis()
        update { it.copy(captchaUrl = url, phone = it.phone.ifEmpty { readPhone() }) }
    }

    private fun resetDevice() {
        polling.stop()
        observation = null
        authorizedSession = null
        sawRunning = false
        estimateBaseline = null
        update {
            it.copy(
                did = "", deviceName = "", deviceAddress = "", cash = null, gift = null, favorite = false,
                online = null, running = null, out = null, authorized = false, pourEnded = false,
                measuredMl = null, estimatedLiters = null,
            )
        }
    }

    private fun billTime(millis: Long): String = waterBillTime(millis, clock.millis(), zone)

    private fun submit(task: () -> Unit) {
        try {
            executor.execute {
                try { task() } catch (_: Exception) {
                    if (!closed) fail("网络异常，请稍后重试")
                }
            }
        } catch (_: Exception) {
            fail("操作未能执行，请稍后重试")
        }
    }

    private var currentSeed: String = ""

    @Suppress("UNCHECKED_CAST")
    private fun token(): String {
        val raw = runCatching { vault.read() }.getOrNull() ?: return ""
        val pair = (raw as? Array<String?>) ?: return ""
        return try {
            (pair.getOrNull(1) ?: "").also { pair.fill(null) }
        } catch (_: Exception) {
            ""
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun readPhone(): String {
        val raw = runCatching { vault.read() }.getOrNull() ?: return ""
        val pair = (raw as? Array<String?>) ?: return ""
        return try {
            (pair.getOrNull(0) ?: "").also { pair.fill(null) }
        } catch (_: Exception) {
            ""
        }
    }

    /** Exact vault-session scope, distinct from campus/learning accounts. Do not store the token. */
    private fun measuredScope(token: String): String = MessageDigest.getInstance("SHA-256")
        .digest(("water-native/v1:" + token).toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun measuredPours(scope: String): List<WaterMeasuredPour> = runCatching {
        if (prefs.getString("measuredWaterScope", null) != scope) return emptyList()
        val rows = JSONArray(prefs.getString("measuredWaterPours", "[]") ?: "[]")
        val now = System.currentTimeMillis()
        ((rows.length() - 32).coerceAtLeast(0) until rows.length()).mapNotNull { i ->
            rows.optJSONObject(i)?.let {
                WaterMeasuredPour(it.optString("did"), it.optLong("start"), it.optLong("end"), it.optInt("ml"))
                    .takeIf { row -> row.valid() && now - row.finishedAt in 0..14L * 24 * 60 * 60 * 1000 }
            }
        }
    }.getOrDefault(emptyList())

    private fun markMeasuredPour(scope: String, pour: WaterMeasuredPour) {
        if (!pour.valid() || closed) return
        val rows = JSONArray()
        (measuredPours(scope) + pour).distinct().takeLast(32).forEach {
            rows.put(JSONObject().put("did", it.did).put("start", it.startedAt).put("end", it.finishedAt).put("ml", it.volumeMl))
        }
        prefs.edit().putString("measuredWaterScope", scope).putString("measuredWaterPours", rows.toString()).apply()
    }

    private fun readDevices(): JSONObject =
        WaterDeviceStore.parse(runCatching { prefs.getString("devices", "{}") }.getOrNull() ?: "{}")

    private fun writeDevices(map: JSONObject) {
        prefs.edit().putString("devices", map.toString()).apply()
    }

    private fun rememberDevice(did: String, name: String, address: String) {
        val map = readDevices()
        WaterDeviceStore.remember(map, did, name, address, ownerKey())
        writeDevices(map)
    }

    private fun favoriteIds(): Set<String> = WaterDeviceStore.favoriteIds(readDevices())

    private fun ownerKey(): String = WaterDeviceStore.ownerKey(readPhone().ifBlank { state.phone })

    private fun loadFavorites(): List<WaterFav> = WaterDeviceStore.favorites(readDevices(), ownerKey())
}

/**
 * Extracts the terminal id from a 慧生活798 QR (`/q/<n>/<did>`) or a bare numeric code.
 * Machine QRs from other services (e.g. U净's `...&uuid=<hex>`) must not be mistaken for a did.
 */
internal fun waterDidFrom(qr: String): String? {
    val text = qr.trim()
    Regex("/q/\\d+/(\\d{6,24})").find(text)?.groupValues?.getOrNull(1)?.let { return it }
    return text.takeIf { it.matches(Regex("\\d{10,24}")) }
}
