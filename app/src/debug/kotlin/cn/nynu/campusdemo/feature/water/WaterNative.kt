package cn.nynu.campusdemo.feature.water

import cn.nynu.campusdemo.services
import android.content.Context
import android.content.SharedPreferences
import cn.nynu.campusdemo.CampusServiceMessages
import cn.nynu.campusdemo.IlifeCallFlow
import cn.nynu.campusdemo.IlifeProgress
import cn.nynu.campusdemo.IlifeReadApi
import cn.nynu.campusdemo.IlifeReadResponses
import cn.nynu.campusdemo.IlifeUrlOpener
import cn.nynu.campusdemo.LearningVault
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

internal enum class WaterStage { CHECKING, TERMS, LOGIN, READY }

internal data class WaterBillRow(
    val id: String,
    val amount: String,
    val time: String,
    val msg: String,
    val millis: Long,
    val did: String = "",
    val volumeMl: Int? = null,
)

internal fun waterTemperature(name: String, remark: String = ""): String? {
    val hot = '热' in remark
    val cold = '冷' in remark
    return when {
        hot && !cold -> "热水"
        cold && !hot -> "冷水"
        else -> when (name.trimEnd().lastOrNull()) {
            '1' -> "热水"
            '2' -> "冷水"
            else -> null
        }
    }
}

internal data class WaterFav(val did: String, val label: String, val deviceName: String = label)

internal data class WaterPointItem(val name: String, val score: Int, val status: String, val reason: String)

internal data class WaterBillDetail(
    val id: String,
    val amount: String,
    val discount: String,
    val msg: String,
    val deviceName: String,
    val time: String,
)

internal const val WATER_START_HINT = "请在饮水机上按「启动」，接完按「结算」。"

internal data class WaterNativeState(
    val stage: WaterStage = WaterStage.CHECKING,
    val busy: Boolean = false,
    /** busy 来自进入页面/回到前台时的后台静默刷新：不显示加载动画，也不禁用界面操作。 */
    val silent: Boolean = false,
    val message: String = "",
    val error: String = "",
    val phone: String = "",
    val sentPhone: String = "",
    val captchaUrl: String = "",
    val did: String = "",
    val deviceName: String = "",
    val deviceAddress: String = "",
    val cash: Double? = null,
    val gift: Double? = null,
    val favorite: Boolean = false,
    val online: Int? = null,
    val running: Int? = null,
    val out: Double? = null,
    val authorized: Boolean = false,
    val pourEnded: Boolean = false,
    val measuredMl: Int? = null,
    val estimatedLiters: Double? = null,
    val bills: List<WaterBillRow> = emptyList(),
    val billsLoaded: Boolean = false,
    val billsIssue: String = "",
    val todayCents: Long? = null,
    val todayDay: LocalDate? = null,
    val score: Int? = null,
    val favorites: List<WaterFav> = emptyList(),
    val pointsBusy: Boolean = false,
    val pointsItems: List<WaterPointItem> = emptyList(),
    val pointsDone: Boolean = false,
    val pointsGained: Int = 0,
    val pointsNote: String = "",
    val pointsDayLocked: Boolean = false,
    val pointsDeadline: Long = 0L,
    val billDetail: WaterBillDetail? = null,
) {
    /** 界面可见的忙碌状态：静默刷新不算。 */
    val working: Boolean get() = busy && !silent
}

/**
 * Native 慧生活798 (喝水) page state machine — the Kotlin replacement for `water.js`.
 *
 * Endpoints and behaviour follow `docs/慧生活接口-逆向结果.md`: QR → did (`/q/<n>/<did>`),
 * `/dev/start` only authorizes the account on the terminal (water output/settlement stay on the
 * machine), `/ui/app/dev/status` gives online/running/out for live readings, `/bill/lst-owner`
 * gives bills, `payment` is post-discount and may be 0.0 while points pay the rest.
 * All calls reuse the existing Kotlin flows (IlifeCallFlow / IlifeReadApi / Water* snapshots).
 * Native state (terms, favorites) lives in SharedPreferences("water-native").
 */
internal class WaterNativeController(
    context: Context,
    private val reads: IlifeReadApi = IlifeReadApi.live,
    private val clock: java.time.Clock = java.time.Clock.system(ZoneId.of("Asia/Shanghai")),
    private val onState: (WaterNativeState) -> Unit,
) {
    private val app = context.applicationContext
    private val vault = LearningVault(app, "ilife")
    private val prefs: SharedPreferences = app.getSharedPreferences("water-native", Context.MODE_PRIVATE)
    private val callFlow = IlifeCallFlow.live(app, vault, IlifeProgress { item -> onPointsProgress(item) }, IlifeUrlOpener { })
    private val executor = Executors.newSingleThreadExecutor()
    private val zone = ZoneId.of("Asia/Shanghai")
    private var state = WaterNativeState()
    @Volatile private var closed = false
    private val polling = WaterPollWindow(android.os.SystemClock::elapsedRealtime)
    private var observation: WaterMeterObservation? = null
    private var authorizedSession: String? = null
    private var sawRunning = false
    private var estimateBaseline: Double? = null
    private val home = app.services()
    private val homeScope = home.getString("scope", null)

    // Keep only completed, locally observed pours. Never store a device meter or account ID.
    private fun clearHomeWater() {
        if (homeScope == home.getString("scope", null))
            home.edit().remove("waterToday").remove("waterCost").remove("waterPours").remove("waterEstimatedPours").apply()
    }

    private fun recordPour(liters: Double, estimated: Boolean = false) {
        if (homeScope != home.getString("scope", null) || !liters.isFinite() || liters <= 0) return
        val prefix = LocalDate.now(clock.withZone(zone)).toString() + "|"
        val key = if (estimated) "waterEstimatedPours" else "waterPours"
        val previous = home.getString(key, null)?.takeIf { it.startsWith(prefix) }?.split('|')
        val ml = (previous?.getOrNull(1)?.toLongOrNull() ?: 0L) + Math.round(liters * 1000)
        val count = (previous?.getOrNull(2)?.toIntOrNull() ?: 0) + 1
        home.edit().putString(key, "$prefix$ml|$count").remove("waterCost").apply()
    }

    @Synchronized private fun update(block: (WaterNativeState) -> WaterNativeState) {
        if (closed) return
        val previous = state
        state = block(state)
        if (state.stage == WaterStage.LOGIN && previous.stage != WaterStage.LOGIN) clearHomeWater()
        onState(state)
    }

    /** 是否被用户可见的请求占用；静默刷新期间仍允许用户操作（任务在单线程队列中顺序执行）。 */
    @Synchronized private fun busy(): Boolean = state.busy && !state.silent

    private fun fail(message: String) = update { it.copy(busy = false, silent = false, error = message, message = "") }

    fun close() {
        polling.stop()
        closed = true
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
                update { it.copy(stage = WaterStage.READY, busy = true, silent = true, favorites = loadFavorites()) }
                refreshHomeInternal()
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
        if (busy()) return
        val seed = currentSeed
        update { it.copy(busy = true, silent = false, message = "正在发送…", error = "") }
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
        if (busy()) return
        update { it.copy(busy = true, silent = false, message = "正在登录…", error = "") }
        submit {
            val reply = callFlow.handle("login", JSONObject().put("phone", target).put("sms", code))
            if (reply.issue.isNotEmpty()) {
                fail(reply.issue)
            } else {
                clearHomeWater()
                update {
                    it.copy(
                        busy = true,
                        silent = false,
                        stage = WaterStage.READY,
                        phone = target,
                        sentPhone = "",
                        message = "登录成功",
                        error = "",
                    )
                }
                refreshHomeInternal()
            }
        }
    }

    fun logout() {
        if (busy()) return
        submit {
            callFlow.handle("logout", JSONObject())
            resetDevice()
            update {
                it.copy(
                    stage = WaterStage.LOGIN,
                    sentPhone = "",
                    phone = "",
                    bills = emptyList(),
                    billsLoaded = false,
                    todayCents = null,
                    score = null,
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
        update { it.copy(busy = true, silent = false, error = "", message = "正在授权这台饮水机…") }
        submit {
            val token = token()
            if (token.isEmpty()) { fail("请先登录慧生活"); return@submit }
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
            val reply = callFlow.handle("start", JSONObject().put("did", did))
            if (reply.issue.isNotEmpty()) {
                fail(reply.issue)
            } else {
                polling.begin()
                sawRunning = false
                estimateBaseline = (baseline ?: state.out)?.takeIf { it.isFinite() && it >= 0.0 }
                authorizedSession = scope.takeIf { token == token() }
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
        val ticket = polling.acquire() ?: return
        submit {
            try {
                if (!polling.current(ticket)) return@submit
                val token = token()
                if (token.isEmpty()) return@submit
                val reply = runCatching { reads.deviceStatus(did, token) }.getOrNull() ?: return@submit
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
                        (authorizedSession == measuredScope(token) && token == token())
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
                        authorizedSession?.let { markMeasuredPour(it, completed) }
                        recordPour(completed.volumeMl / 1000.0)
                    }
                    if (ended) {
                        // Mirror only the local estimate shown in the completed pour dialog, never in the bill ledger.
                        if (verifiedWaterMeterUnit(did) == null && estimatedLiters != null) {
                            recordPour(estimatedLiters, estimated = true)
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
        val existing = map.optJSONObject(did)
        if (existing != null && existing.optBoolean("favorite", false)) {
            existing.put("favorite", false)
        } else {
            val row = existing ?: JSONObject()
            if (row.optString("label").isBlank()) row.put("label", state.deviceName.ifBlank { "设备 $did" })
            row.put("favorite", true)
            map.put(did, row)
        }
        writeDevices(map)
        update { it.copy(favorite = favoriteIds().contains(did), favorites = loadFavorites(), message = if (favoriteIds().contains(did)) "已收藏" else "已取消收藏") }
    }

    fun removeFavorite(did: String) {
        val map = readDevices()
        map.optJSONObject(did)?.put("favorite", false)
        writeDevices(map)
        update { it.copy(favorites = loadFavorites(), favorite = if (state.did == did) false else state.favorite) }
    }

    /**
     * One-time merge of favourites/devices saved by the old water page in WebView localStorage
     * (`nynu-water-devices-v1`). Native-only entries are kept; an old favourite=true wins.
     */
    fun importLegacyDevices(raw: String?) {
        if (raw.isNullOrBlank()) return
        val legacy = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val map = readDevices()
        var changed = false
        for (key in legacy.keys()) {
            val old = legacy.optJSONObject(key) ?: continue
            if (!key.matches(Regex("[A-Za-z0-9_-]{1,64}"))) continue
            val row = map.optJSONObject(key) ?: JSONObject()
            val oldLabel = old.optString("label").trim()
            if (row.optString("label").isBlank() && oldLabel.isNotEmpty()) row.put("label", oldLabel)
            if (old.optBoolean("favorite", false)) row.put("favorite", true)
            if (row.length() > 0) {
                map.put(key, row)
                changed = true
            }
        }
        if (changed) writeDevices(map)
        if (changed || state.favorites.isEmpty()) {
            update { it.copy(favorites = loadFavorites(), favorite = if (it.did.isNotEmpty()) favoriteIds().contains(it.did) else it.favorite) }
        }
    }

    /** Bill detail from the existing `/bill/view-full` read mapping (`IlifeReadResponses.billDetail`). */
    fun openBill(id: String) {
        if (busy() || id.isEmpty()) return
        update { it.copy(busy = true, silent = false, error = "") }
        submit {
            val token = token()
            if (token.isEmpty()) { fail("请先登录慧生活"); return@submit }
            val reply = runCatching { reads.billFull(id, token) }.getOrNull()
            if (reply == null) { fail("网络异常，请稍后重试"); return@submit }
            val mapped = IlifeReadResponses.billDetail(reply)
            if (mapped.issue.isNotEmpty()) { fail(mapped.issue); return@submit }
            val data = mapped.data
            val payment = data.opt("payment")?.toString()?.toDoubleOrNull()
            val discount = data.opt("discount")?.toString()?.toDoubleOrNull()
            val ctime = data.optLong("ctime", 0L)
            update {
                it.copy(
                    busy = false,
                    billDetail = WaterBillDetail(
                        id = data.optString("id").ifBlank { id },
                        amount = payment?.let { p -> "¥" + String.format(java.util.Locale.ROOT, "%.2f", p) } ?: "未提供",
                        discount = discount?.takeIf { d -> d > 0.0 }
                            ?.let { d -> "¥" + String.format(java.util.Locale.ROOT, "%.2f", d) } ?: "",
                        msg = data.optString("msg"),
                        deviceName = data.optString("deviceName"),
                        time = billTime(ctime),
                    ),
                    error = "",
                )
            }
        }
    }

    fun closeBill() = update { it.copy(billDetail = null) }

    /** Edits the local label of a favourite device (saved in `water-native` prefs). */
    fun renameFavorite(did: String, label: String) {
        if (did.isEmpty()) return
        val map = readDevices()
        val row = map.optJSONObject(did) ?: JSONObject()
        if (!row.has("deviceName")) row.put("deviceName", row.optString("label").removePrefix("设备 $did"))
        row.put("label", label.trim().take(40).ifBlank { "设备 $did" })
        map.put(did, row)
        writeDevices(map)
        update { it.copy(favorites = loadFavorites(), message = "已保存备注") }
    }

    /**
     * 刷新首页账单/今日消费/积分。silent=true 用于进入页面或回到前台：不显示加载动画；
     * 手动刷新（silent=false）在静默刷新进行中点击时，转为可见刷新而不重复请求。
     */
    fun refreshHome(silent: Boolean = false) {
        if (state.busy) {
            if (!silent && state.silent) update { it.copy(silent = false) }
            return
        }
        update { it.copy(busy = true, silent = silent, error = "") }
        submit { refreshHomeInternal() }
    }

    /**
     * 一键领取今日积分: runs the existing IlifePointsFlow task sequence (same as the old page's
     * “确认领取” → `points` run). Progress items arrive through IlifeProgress; the final result
     * carries gained/score/wait/dayLocked/note. Success only means the requests were sent — the
     * official App is still the source of truth for credits landing.
     */
    fun refreshPointsDeadline(expected: Long) {
        if (expected <= 0 || state.pointsDeadline != expected || state.stage != WaterStage.READY) return
        submit {
            val raw = callFlow.handle("points", JSONObject().put("action", "status")).data
            if (raw?.has("wait") == true && raw.has("dayLocked")) update {
                if (it.pointsDeadline != expected || it.stage != WaterStage.READY) it
                else it.copy(pointsDayLocked = raw.optBoolean("dayLocked"), pointsDeadline = waterDeadline(raw.optLong("wait")))
            }
        }
    }

    fun claimPoints() {
        if (busy() || state.pointsBusy) return
        if (state.pointsDayLocked) { update { it.copy(pointsNote = "今天已经跑满，明天再来") }; return }
        update {
            it.copy(
                pointsBusy = true, pointsItems = emptyList(), pointsDone = false,
                pointsGained = 0, pointsNote = "", error = "", message = "正在领取今日积分，请保持 App 在前台…",
            )
        }
        submit {
            val reply = callFlow.handle("points", JSONObject().put("action", "run"))
            if (reply.issue.isNotEmpty()) {
                val issue = reply.issue
                update {
                    val locked = issue.contains("跑满") || it.pointsDayLocked
                    val minutes = Regex("还要等\\s*(\\d+)\\s*分钟").find(issue)?.groupValues?.getOrNull(1)?.toLongOrNull()
                    it.copy(
                        busy = false,
                        pointsBusy = false,
                        pointsNote = issue,
                        pointsDayLocked = locked,
                        pointsDeadline = if (locked) 0L else waterDeadline((minutes ?: 0L).coerceIn(0L,1440L) * 60_000L),
                        message = "",
                        error = issue,
                    )
                }
                return@submit
            }
            val data = reply.data
            val gained = data.optInt("gained", 0)
            val nextScore = data.opt("score")?.toString()?.toIntOrNull()
            val nextItems = data.optJSONArray("items")?.let { rows ->
                val list = ArrayList<WaterPointItem>()
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: continue
                    list += WaterPointItem(
                        name = row.optString("name").ifBlank { "任务" },
                        score = row.optInt("score", 0),
                        status = row.optString("status"),
                        reason = row.optString("reason"),
                    )
                }
                list
            }
            update {
                it.copy(
                    busy = false,
                    pointsBusy = false,
                    pointsDone = true,
                    pointsGained = gained,
                    pointsItems = if (!nextItems.isNullOrEmpty()) nextItems else it.pointsItems,
                    pointsNote = data.optString("message").ifBlank { it.pointsNote },
                    pointsDayLocked = data.optBoolean("dayLocked", it.pointsDayLocked),
                    pointsDeadline = if (data.has("wait")) waterDeadline(data.optLong("wait")) else it.pointsDeadline,
                    score = nextScore ?: it.score,
                    message = if (gained > 0) "本次获得 $gained 分（请求成功不代表到账，以官方 App 为准）" else "",
                    error = "",
                )
            }
        }
    }

    private fun onPointsProgress(item: JSONObject) {
        val entry = WaterPointItem(
            name = item.optString("name").ifBlank { "任务" },
            score = item.optInt("score", 0),
            status = item.optString("status"),
            reason = item.optString("reason"),
        )
        update { it.copy(pointsBusy = true, pointsItems = it.pointsItems + entry) }
    }

    // ------------------------------------------------------------------ internals

    private fun scanDid(did: String) {
        if (did.isEmpty() || busy()) return
        update {
            it.copy(
                busy = true, silent = false, error = "", message = "正在读取饮水机信息…",
                did = did, deviceName = "", deviceAddress = "", cash = null, gift = null,
                favorite = favoriteIds().contains(did), pourEnded = false, online = null, running = null, out = null,
                authorized = false, measuredMl = null, estimatedLiters = null,
            )
        }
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
        val token = token()
        if (token.isEmpty()) {
            update { it.copy(busy = false, silent = false, stage = WaterStage.LOGIN) }
            refreshCaptchaInternal()
            return
        }
        val spendDate = LocalDate.now(clock.withZone(zone))
        var today = state.todayCents.takeIf { state.todayDay == spendDate }
        var bills: List<WaterBillRow> = state.bills
        var loaded = state.billsLoaded
        var issue = ""
        var score: Int? = state.score
        var expired = false

        val billsReply = runCatching { reads.bills(token) }.getOrNull()
        val todayReply = billsReply?.let { first ->
            runCatching { reads.spendOn(token, spendDate, first) }.getOrNull()
        }
        if (todayReply != null) {
            if (todayReply.optInt("code", 0) in listOf(-21, -99)) expired = true
            val problem = IlifeReadResponses.todaySpend(JSONObject(), todayReply)
            if (problem.isEmpty()) {
                today = todayReply.optLong("cents", 0L)
                if (todayReply.has("cents") && !todayReply.isNull("cents") && today >= 0 &&
                    homeScope == home.getString("scope", null) && token == token()) {
                    home.edit().putString("waterCost", "$spendDate|$today").apply()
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
                val rows = mapped.data.optJSONArray("bills")
                val list = ArrayList<WaterBillRow>()
                for (i in 0 until (rows?.length() ?: 0)) {
                    val bill = rows?.optJSONObject(i) ?: continue
                    val payment = bill.opt("payment")?.toString()?.toDoubleOrNull()
                    list += WaterBillRow(
                        id = bill.optString("id"),
                        amount = if (payment != null) "¥" + String.format(java.util.Locale.ROOT, "%.2f", payment) else "金额未提供",
                        time = billTime(bill.optLong("time", 0L)),
                        msg = bill.optString("msg"),
                        millis = bill.optLong("time", 0L),
                        did = bill.optString("did").trim(),
                    )
                }
                val measured = if (token == token()) matchWaterVolumes(list, measuredPours(measuredScope(token))) else emptyMap()
                bills = list.sortedByDescending { it.millis }.map { it.copy(volumeMl = measured[it.id]) }
                if (list.isNotEmpty() && issue.isEmpty() && today == null) {
                    // No separate today record: never invent one from bills.
                }
            }
        }

        val scoreReply = runCatching { reads.scoreBalance(token) }.getOrNull()
        if (scoreReply != null) {
            if (scoreReply.optInt("code", 0) in listOf(-21, -99)) expired = true
            val mapped = IlifeReadResponses.score(scoreReply)
            if (mapped.issue.isEmpty()) score = mapped.data.optInt("score", 0)
        }

        if (expired) {
            callFlow.handle("logout", JSONObject())
            resetDevice()
            update {
                it.copy(
                    busy = false, silent = false, stage = WaterStage.LOGIN, phone = "", sentPhone = "",
                    bills = emptyList(), billsLoaded = false, todayCents = null, score = null,
                    message = "登录已过期，请重新登录", error = "",
                )
            }
            refreshCaptchaInternal()
            return
        }
        val pointsStatus = runCatching { callFlow.handle("points", JSONObject().put("action", "status")) }.getOrNull()?.data
        update {
            it.copy(
                // 静默刷新结束时不覆盖期间用户新发起的可见请求（其 busy/silent 已被改写）。
                busy = it.busy && !it.silent,
                silent = false,
                todayCents = today.takeIf { spendDate == LocalDate.now(clock.withZone(zone)) },
                todayDay = spendDate,
                bills = bills,
                billsLoaded = loaded,
                billsIssue = if (loaded) "" else issue,
                score = score,
                favorites = loadFavorites(),
                pointsDayLocked = pointsStatus?.optBoolean("dayLocked", it.pointsDayLocked) ?: it.pointsDayLocked,
                pointsDeadline = if (pointsStatus?.has("wait") == true) waterDeadline(pointsStatus.optLong("wait")) else it.pointsDeadline,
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

    private fun billTime(millis: Long): String {
        if (millis <= 0L) return ""
        val time = Instant.ofEpochMilli(millis).atZone(zone)
        val today = LocalDate.now(clock.withZone(zone))
        val pattern = if (time.toLocalDate() == today) "HH:mm" else "MM-dd HH:mm"
        return java.time.format.DateTimeFormatter.ofPattern(pattern).format(time)
    }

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
        runCatching { JSONObject(prefs.getString("devices", "{}") ?: "{}") }.getOrDefault(JSONObject())

    private fun writeDevices(map: JSONObject) {
        prefs.edit().putString("devices", map.toString()).apply()
    }

    private fun rememberDevice(did: String, name: String, address: String) {
        val map = readDevices()
        val row = map.optJSONObject(did) ?: JSONObject()
        if (name.isNotBlank()) {
            row.put("deviceName", name)
            if (row.optString("label").isBlank()) row.put("label", name)
        }
        if (address.isNotBlank()) row.put("address", address)
        map.put(did, row)
        writeDevices(map)
    }

    private fun favoriteIds(): Set<String> {
        val map = readDevices()
        val ids = HashSet<String>()
        for (key in map.keys()) {
            if (map.optJSONObject(key)?.optBoolean("favorite", false) == true) ids += key
        }
        return ids
    }

    private fun loadFavorites(): List<WaterFav> {
        val map = readDevices()
        val rows = ArrayList<WaterFav>()
        for (key in map.keys()) {
            val row = map.optJSONObject(key) ?: continue
            if (row.optBoolean("favorite", false)) {
                val label = row.optString("label").ifBlank { "设备 $key" }
                // Legacy favorites stored only the label. Never infer temperature from a device ID.
                val original = row.optString("deviceName", label.takeUnless { it == "设备 $key" }.orEmpty())
                rows += WaterFav(key, label, original)
            }
        }
        return rows.sortedBy { it.label }
    }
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
