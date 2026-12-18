package cn.nynu.campusdemo

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** 积分流程里与上游无关的业务错误（直接展示给用户的消息）。 */
internal class IlifePointsException(message: String) : Exception(message)

/**
 * 慧生活积分：读取、签到、领分任务编排。
 *
 * 迁移自 MainActivity.AccountBridge 的 loadPoints / signInPoints / runPoints / runPointsLocked
 * 及其本地辅助方法；JSON 字段、错误语义、候选顺序、冷却与到账核验与原实现保持一致。
 */
internal class IlifePointsFlow(
    private val gateway: IlifeGateway,
    private val store: IlifeStore,
    private val progress: IlifeProgress,
    private val clock: IlifeClock,
    private val sleeper: IlifeSleeper,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    /** 同一时间只允许一轮积分任务；跨 WebView 重建仍然有效（宿主只建一个流程实例）。 */
    private val running = AtomicBoolean(false)

    @Throws(Exception::class)
    fun load(token: String): JSONObject {
        val mission = gateway.missions(token)
        if (mission.optInt("code", -999) != 0) {
            throw IlifePointsException(
                CampusServiceMessages.water(mission.optInt("code", -999), mission.optString("msg")))
        }
        val md = mission.optJSONObject("data")
        val missionScore = md?.optJSONObject("accScoreRsp")

        var acc: JSONObject? = null
        try {
            val response = gateway.accScore(token)
            if (response.optInt("code", -999) == 0) acc = response.optJSONObject("data")
        } catch (_: Exception) { }
        val limitsData = acc ?: missionScore
        var dailyData = limitsData
        if (dailyData != null && dailyData.optJSONObject("daily") == null && missionScore != null) {
            dailyData = missionScore
        }

        val weekday = weekdayMon1()
        val mask = weekMask(dailyData)
        var signed = (mask and (1 shl (weekday - 1))) != 0
        val ltime = dailyLong(dailyData, "ltime")
        if (ltime > 0 && sameLocalDay(ltime, clock.now())) signed = true

        val display = IlifeTaskPresentation.rows(md?.optJSONArray("missions")) { refId ->
            doneCount(limitsData, refId)
        }

        val last = store.pointsAt()
        val dayLocked = isDayLocked()
        val wait = if (dayLocked) millisUntilTomorrow()
        else maxOf(0L, 10 * 60 * 1000L - (clock.now() - last))
        val daily = md?.optJSONObject("dailyRSP")
        var total = totalValue(missionScore)
        if (acc != null && acc.has("totalScore")) total = totalValue(acc)
        return JSONObject()
            .put("score", scoreValue(if (missionScore != null) missionScore else limitsData))
            .put("total", total)
            .put("signed", signed)
            .put("signAdId", if (daily == null) "DAILY_CHECK_IN" else daily.optString("adId", "DAILY_CHECK_IN"))
            .put("signScore", if (daily == null) 5 else daily.optInt("score", 5))
            .put("weekday", weekday)
            .put("wait", wait)
            .put("dayLocked", dayLocked)
            .put("tasks", display.tasks)
            .put("counts", display.counts)
    }

    @Throws(Exception::class)
    fun signIn(token: String, args: JSONObject): JSONObject {
        if (isDayLocked()) throw IlifePointsException("今天已经跑满，明天再来")
        if (!running.compareAndSet(false, true)) throw IlifePointsException("上一轮还在跑，请稍候")
        try {
            var uid = gateway.uidOf(token)
            if (uid.isEmpty()) uid = store.uid()
            if (uid.isEmpty()) throw IlifePointsException("取不到账号标识，请重新登录")
            store.saveUid(uid)

            val weekday = args.optInt("weekday", weekdayMon1())
            val adId = args.optString("adId", "DAILY_CHECK_IN")
            val score = args.optInt("score", 5)
            val winner = store.pointsProtocol()
            var last: JSONObject? = null
            var code = -999
            var signatureBlocked = true
            for (candidate in candidateOrder(winner)) {
                last = gateway.scoreSend(token, uid, adId, true, weekday, score, candidate)
                code = last.optInt("code", -999)
                if (code == 0 || code == 200) {
                    if (candidate != winner) store.savePointsProtocol(candidate)
                    return JSONObject().put("signed", true)
                }
                if (!gateway.isSignatureFailure(last)) {
                    signatureBlocked = false
                    break
                }
            }
            if (signatureBlocked) throw IlifePointsException("签名校验未通过，接口可能已改版")
            throw IlifePointsException(
                CampusServiceMessages.water(code, last?.optString("msg") ?: ""))
        } finally {
            running.set(false)
        }
    }

    @Throws(Exception::class)
    fun run(token: String): JSONObject {
        if (isDayLocked()) throw IlifePointsException("今天已经跑满，明天再来")
        val last = store.pointsAt()
        val wait = 10 * 60 * 1000L - (clock.now() - last)
        if (wait > 0) throw IlifePointsException("刚领过，还要等 " + ((wait + 59999) / 60000) + " 分钟")
        if (!running.compareAndSet(false, true)) throw IlifePointsException("上一轮还在跑，请稍候")
        try {
            return runLocked(token)
        } finally {
            running.set(false)
        }
    }

    fun status(): JSONObject = IlifeTaskPresentation.status(
        { isDayLocked() },
        { millisUntilTomorrow() },
        { store.pointsAt() },
        { clock.now() },
    )

    @Throws(Exception::class)
    private fun runLocked(token: String): JSONObject {
        // uid 以 /acc/view-info 的 id 为准；登录响应里的 uid 只作为兜底。
        var uid = gateway.uidOf(token)
        if (uid.isEmpty()) uid = store.uid()
        if (uid.isEmpty()) throw IlifePointsException("登录信息不完整，请重新登录")
        store.saveUid(uid)

        val mission = gateway.missions(token)
        if (mission.optInt("code", -999) != 0) {
            throw IlifePointsException(
                CampusServiceMessages.water(mission.optInt("code", -999), mission.optString("msg")))
        }
        val md = mission.optJSONObject("data")
        val missionScore = md?.optJSONObject("accScoreRsp")

        var acc: JSONObject? = null
        try {
            val response = gateway.accScore(token)
            if (response.optInt("code", -999) == 0) acc = response.optJSONObject("data")
        } catch (_: Exception) { }
        val limitsData = acc ?: missionScore
        var dailyData = limitsData
        if (dailyData != null && dailyData.optJSONObject("daily") == null && missionScore != null) {
            dailyData = missionScore
        }

        val startScore = scoreValue(if (missionScore != null) missionScore else limitsData)
        var startTotal = totalValue(missionScore)
        if (acc != null && acc.has("totalScore")) startTotal = totalValue(acc)
        val weekday = weekdayMon1()
        val mask = weekMask(dailyData)
        var signed = (mask and (1 shl (weekday - 1))) != 0
        val ltime = dailyLong(dailyData, "ltime")
        if (ltime > 0 && sameLocalDay(ltime, clock.now())) signed = true

        val counts = HashMap<String, Int>()
        readLimits(limitsData, counts)
        val ledger = readLedgerCounts(token)
        for ((key, value) in ledger) {
            if (!counts.containsKey(key)) counts[key] = value
        }

        val daily = md?.optJSONObject("dailyRSP")
        val signAd = if (daily == null) "" else daily.optString("adId", "")
        val signScore = if (daily == null) 0 else daily.optInt("score", 0)
        if (signAd.isNotEmpty()) {
            val signDone = counts[signAd]
            if (signDone != null && signDone > 0) signed = true
        }

        val items = JSONArray()
        val attempts = ArrayList<JSONObject>()
        if (signed) {
            emit(items, pointsItem("每日签到", 0, "skipped", "今日已签到"))
        } else if (signAd.isNotEmpty() && signScore > 0) {
            attempts.add(JSONObject().put("name", "每日签到").put("adId", signAd)
                .put("score", signScore).put("signIn", true).put("weekday", weekday))
        }

        val missions = md?.optJSONArray("missions")
        var truncated = false
        var i = 0
        while (missions != null && i < missions.length()) {
            if (attempts.size >= 30) {
                truncated = true
                break
            }
            val entry = missions.optJSONObject(i)
            i++
            if (entry == null) continue
            val name = entry.optString("name", "任务")
            val refId = entry.optString("refId", "")
            val score = entry.optInt("score", 0)
            val limit = entry.optInt("limit", 0)
            if (refId.isEmpty() || score <= 0 || score > 100 || limit <= 0) continue
            if (entry.optString("url", "").isNotEmpty()) continue
            if (name.contains("权益") || name.contains("借贷") || name.contains("贷款")) continue
            val done = counts[refId] ?: 0
            val runs = if (done == Int.MAX_VALUE) 0 else maxOf(0, limit - done)
            if (runs == 0) {
                emit(items, pointsItem(name, 0, "skipped", "今日已达上限"))
                continue
            }
            val allowed = minOf(runs, 30 - attempts.size)
            if (allowed < runs) truncated = true
            for (r in 0 until allowed) {
                attempts.add(JSONObject().put("name", name).put("adId", refId)
                    .put("score", score).put("signIn", false).put("weekday", weekday))
            }
        }

        var winner = store.pointsProtocol()
        var gainedSum = 0
        var anyFailure = false
        var stopped = ""
        var message = ""
        var index = 0
        while (index < attempts.size && stopped.isEmpty()) {
            val task = attempts[index]
            val adId = task.optString("adId")
            val name = task.optString("name")
            val score = task.optInt("score", 0)
            val signIn = task.optBoolean("signIn")
            val taskWeekday = task.optInt("weekday", weekday)
            var used = winner
            var code = -999
            var response: JSONObject? = null
            var signatureBlocked = true
            try {
                for (candidate in candidateOrder(winner)) {
                    response = gateway.scoreSend(token, uid, adId, signIn, taskWeekday, score, candidate)
                    code = response.optInt("code", -999)
                    if (code == 0 || code == 200) {
                        used = candidate
                        signatureBlocked = false
                        break
                    }
                    if (!gateway.isSignatureFailure(response)) {
                        signatureBlocked = false
                        break
                    }
                }
            } catch (_: Exception) {
                emit(items, pointsItem(name, 0, "failed", "网络异常"))
                stopped = "network"
                message = "网络异常，已停止"
                break
            }

            if (code == 0 || code == 200) {
                if (used != winner) {
                    winner = used
                    store.savePointsProtocol(winner)
                }
                gainedSum += score
                if (signIn) signed = true
                emit(items, pointsItem(name, score, "ok", null))
            } else if (signatureBlocked) {
                emit(items, pointsItem(name, 0, "failed", "签名校验未通过"))
                stopped = "signature"
                message = "签名校验未通过，接口可能已改版"
                break
            } else if (code == -98) {
                emit(items, pointsItem(name, 0, "failed", "操作太频繁"))
                stopped = "-98"
                message = "操作太频繁，今天先到这"
                break
            } else if (code == -99) {
                emit(items, pointsItem(name, 0, "failed", "登录已过期"))
                stopped = "-99"
                message = "登录已过期，请重新登录"
                break
            } else {
                anyFailure = true
                emit(items, pointsItem(name, 0, "failed",
                    CampusServiceMessages.water(code, response?.optString("msg") ?: "")))
                // 同一任务的剩余次数不再尝试，继续下一个任务。
                var next = index + 1
                while (next < attempts.size && adId == attempts[next].optString("adId")) next++
                index = next - 1
            }

            if (index + 1 < attempts.size && !sleeper.sleep(30000L)) {
                stopped = "interrupted"
                message = "已停止"
            }
            index++
        }

        // 到账核验：acc-score 读累计分，mission-lst 读可用分，两个来源合并。
        var endScore = startScore
        var endTotal = startTotal
        var verified = false
        try {
            val after = gateway.accScore(token)
            val afterData = if (after.optInt("code", -999) == 0) after.optJSONObject("data") else null
            if (afterData != null) {
                if (afterData.has("totalScore")) {
                    endTotal = totalValue(afterData)
                    verified = true
                }
                if (afterData.has("validScore")) endScore = scoreValue(afterData)
            }
        } catch (_: Exception) { }
        try {
            val after = gateway.missions(token)
            val afterData = if (after.optInt("code", -999) == 0) after.optJSONObject("data") else null
            val afterScore = afterData?.optJSONObject("accScoreRsp")
            if (afterScore != null) {
                endScore = scoreValue(afterScore)
                if (afterScore.has("totalScore")) {
                    endTotal = totalValue(afterScore)
                    verified = true
                }
            }
        } catch (_: Exception) { }
        val gained = if (verified) maxOf(0, endTotal - startTotal) else gainedSum

        val signRequired = signAd.isNotEmpty() && signScore > 0
        val full = !anyFailure && stopped.isEmpty() && !truncated && (!signRequired || signed)
        if (full) {
            store.savePointsFullDay(todayKey())
        }
        if (attempts.isNotEmpty() && stopped.isEmpty()) {
            store.savePointsAt(clock.now())
        }
        val waitAfter = when {
            full -> millisUntilTomorrow()
            attempts.isNotEmpty() && stopped.isEmpty() -> 10 * 60 * 1000L
            "-98" == stopped -> 10 * 60 * 1000L
            else -> 0L
        }
        if (message.isEmpty()) {
            message = when {
                full -> "今天已经跑满，明天再来"
                attempts.isEmpty() -> "今天能领的都领过了"
                gained == 0 && verified -> "请求已发送，但未核验到积分增加"
                else -> ""
            }
        }

        val result = JSONObject()
            .put("score", endScore).put("total", endTotal)
            .put("gained", gained).put("items", items).put("verified", verified)
            .put("wait", waitAfter).put("dayLocked", full)
        if (stopped.isNotEmpty()) result.put("stopped", stopped)
        if (message.isNotEmpty()) result.put("message", message)
        return result
    }

    private fun todayKey(): String {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        format.timeZone = TimeZone.getTimeZone(zone)
        return format.format(Date(clock.now()))
    }

    private fun isDayLocked(): Boolean = todayKey() == store.pointsFullDay()

    private fun millisUntilTomorrow(): Long {
        val next = Calendar.getInstance(TimeZone.getTimeZone(zone))
        next.timeInMillis = clock.now()
        next.add(Calendar.DAY_OF_YEAR, 1)
        next.set(Calendar.HOUR_OF_DAY, 0)
        next.set(Calendar.MINUTE, 0)
        next.set(Calendar.SECOND, 0)
        next.set(Calendar.MILLISECOND, 0)
        return maxOf(0L, next.timeInMillis - clock.now())
    }

    private fun weekdayMon1(): Int {
        val day = Calendar.getInstance(TimeZone.getTimeZone(zone)).apply { timeInMillis = clock.now() }
            .get(Calendar.DAY_OF_WEEK)
        return if (day == Calendar.SUNDAY) 7 else day - 1
    }

    private fun sameLocalDay(a: Long, b: Long): Boolean {
        val zoneId = TimeZone.getTimeZone(zone)
        val first = Calendar.getInstance(zoneId).apply { timeInMillis = a }
        val second = Calendar.getInstance(zoneId).apply { timeInMillis = b }
        return first.get(Calendar.YEAR) == second.get(Calendar.YEAR) &&
            first.get(Calendar.DAY_OF_YEAR) == second.get(Calendar.DAY_OF_YEAR)
    }

    private fun todayZeroMillis(): Long {
        val zero = Calendar.getInstance(TimeZone.getTimeZone(zone)).apply { timeInMillis = clock.now() }
        zero.set(Calendar.HOUR_OF_DAY, 0)
        zero.set(Calendar.MINUTE, 0)
        zero.set(Calendar.SECOND, 0)
        zero.set(Calendar.MILLISECOND, 0)
        return zero.timeInMillis
    }

    private fun readLimits(data: JSONObject?, out: MutableMap<String, Int>) {
        val limits = data?.optJSONArray("limits")
        for (index in 0 until (limits?.length() ?: 0)) {
            val row = limits?.optJSONObject(index) ?: continue
            val refId = row.optString("refId", "")
            if (refId.isEmpty()) continue
            val value = row.optInt("limit", 0)
            out[refId] = if (value < 0) Int.MAX_VALUE else value
        }
    }

    private fun doneCount(data: JSONObject?, refId: String): Int {
        val limits = data?.optJSONArray("limits")
        for (index in 0 until (limits?.length() ?: 0)) {
            val row = limits?.optJSONObject(index) ?: continue
            if (refId != row.optString("refId", "")) continue
            val value = row.optInt("limit", 0)
            return if (value < 0) Int.MAX_VALUE else value
        }
        return 0
    }

    private fun readLedgerCounts(token: String): Map<String, Int> {
        val counts = HashMap<String, Int>()
        try {
            val ledger = gateway.scoreLedger(token)
            if (ledger.optInt("code", -999) != 0) return counts
            val raw: Any? = ledger.opt("data")
            var rows: JSONArray? = null
            if (raw is JSONArray) {
                rows = raw
            } else if (raw is JSONObject) {
                rows = raw.optJSONArray("list")
                if (rows == null) rows = raw.optJSONArray("records")
                if (rows == null) rows = raw.optJSONArray("searchResult")
            }
            val zero = todayZeroMillis()
            for (index in 0 until (rows?.length() ?: 0)) {
                val row = rows?.optJSONObject(index) ?: continue
                if (row.optLong("ctime", 0) < zero) continue
                val data = row.optJSONObject("data")
                var ad = if (data == null) "" else data.optString("adId", "")
                if (ad.isEmpty()) ad = row.optString("adId", "")
                if (ad.isEmpty()) ad = row.optString("refId", "")
                if (ad.isEmpty()) continue
                counts[ad] = (counts[ad] ?: 0) + 1
            }
        } catch (_: Exception) { }
        return counts
    }

    private fun scoreValue(data: JSONObject?): Int {
        if (data == null) return 0
        val value = data.optInt("validScore", Int.MIN_VALUE)
        if (value != Int.MIN_VALUE) return maxOf(0, value)
        return maxOf(0, data.optInt("score", 0))
    }

    private fun totalValue(data: JSONObject?): Int {
        if (data == null) return 0
        return maxOf(0, data.optInt("totalScore", scoreValue(data)))
    }

    private fun weekMask(data: JSONObject?): Int {
        val daily = data?.optJSONObject("daily")
        return daily?.optInt("week", 0) ?: 0
    }

    private fun dailyLong(data: JSONObject?, key: String): Long {
        val daily = data?.optJSONObject("daily")
        return daily?.optLong(key, 0L) ?: 0L
    }

    private fun pointsItem(name: String, score: Int, status: String, reason: String?): JSONObject {
        val item = JSONObject().put("name", name).put("score", score).put("status", status)
        if (!reason.isNullOrEmpty()) item.put("reason", reason)
        return item
    }

    private fun emit(items: JSONArray, item: JSONObject) {
        try {
            items.put(item)
        } catch (_: Exception) { }
        try {
            progress.emit(item)
        } catch (_: Exception) { }
    }

    private fun candidateOrder(start: Int): IntArray {
        val first = if (start in 0 until CANDIDATE_COUNT) start else 0
        return IntArray(CANDIDATE_COUNT) { (first + it) % CANDIDATE_COUNT }
    }

    companion object {
        /** 领分签名候选数量：0=App 30 秒+登录盐，1=App 30 秒+旧盐，2=旧版 10 秒+旧盐。 */
        const val CANDIDATE_COUNT = 3
    }
}
