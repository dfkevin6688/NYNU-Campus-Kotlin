package cn.nynu.campusdemo

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IlifePointsFlowTest {
    private val token = "synthetic-token"
    private val now = ilifeTestNow()
    private val fourteenHours = 14 * 60 * 60 * 1000L

    private fun ok(data: Any? = null) = JSONObject().put("code", 0).put("data", data)

    private fun missionRow(name: String, refId: String, score: Int, limit: Int, url: String = "") =
        JSONObject().put("name", name).put("refId", refId).put("score", score).put("limit", limit).put("url", url)

    private fun limitRow(refId: String, limit: Int) = JSONObject().put("refId", refId).put("limit", limit)

    private fun limits(vararg rows: JSONObject) = JSONArray().apply { rows.forEach { put(it) } }

    private fun daily(week: Int = 0, ltime: Long = 0L) = JSONObject().put("week", week).put("ltime", ltime)

    private fun missionsReply(
        missions: JSONArray = JSONArray(),
        missionScore: JSONObject? = null,
        dailyRsp: JSONObject? = null,
    ): JSONObject {
        val data = JSONObject().put("missions", missions)
        if (missionScore != null) data.put("accScoreRsp", missionScore)
        if (dailyRsp != null) data.put("dailyRSP", dailyRsp)
        return JSONObject().put("code", 0).put("data", data)
    }

    private fun failure(block: () -> Unit): String =
        assertThrows(IlifePointsException::class.java) { block() }.message ?: ""

    private fun items(rig: IlifeTestRig): List<Pair<String, String>> =
        rig.progress.map { it.getString("name") to it.getString("status") }

    // ---- 读取 ----

    @Test fun loadProjectsMissionScoreWithAccScoreLimitsAndExistingDefaults() {
        val rig = IlifeTestRig()
        rig.store.lastAt = now - 60_000L
        rig.gateway.onMissions = { _ ->
            missionsReply(
                JSONArray().put(missionRow("看视频A", "ad-a", 3, 2)),
                missionScore = JSONObject().put("validScore", 120).put("totalScore", 500)
                    .put("daily", daily(week = 0)).put("limits", limits(limitRow("ad-a", 1))),
                dailyRsp = JSONObject().put("adId", "DAILY_CHECK_IN").put("score", 5),
            )
        }
        rig.gateway.onAccScore = { _ ->
            ok(JSONObject().put("validScore", 130).put("totalScore", 520)
                .put("limits", limits(limitRow("ad-a", 2))))
        }
        val data = rig.points.load(token)
        assertEquals(120, data.getInt("score"))
        assertEquals(520, data.getInt("total"))
        assertFalse(data.getBoolean("signed"))
        assertEquals("DAILY_CHECK_IN", data.getString("signAdId"))
        assertEquals(5, data.getInt("signScore"))
        assertEquals(2, data.getInt("weekday"))
        assertEquals(540_000L, data.getLong("wait"))
        assertFalse(data.getBoolean("dayLocked"))
        assertEquals(1, data.getJSONArray("tasks").length())
        assertEquals(2, data.getJSONObject("counts").getInt("ad-a"))
    }

    @Test fun loadFallsBackToMissionScoreAndMarksSignedFromLtimeAndDefaults() {
        val rig = IlifeTestRig()
        rig.gateway.onMissions = { _ ->
            missionsReply(
                missionScore = JSONObject().put("validScore", 80).put("totalScore", 300)
                    .put("daily", daily(week = 0, ltime = now)),
            )
        }
        rig.gateway.onAccScore = { _ -> throw IOException("synthetic acc-score failure") }
        val fallback = rig.points.load(token)
        assertEquals(80, fallback.getInt("score"))
        assertEquals(300, fallback.getInt("total"))
        assertTrue(fallback.getBoolean("signed"))
        assertEquals("DAILY_CHECK_IN", fallback.getString("signAdId"))
        assertEquals(5, fallback.getInt("signScore"))

        rig.gateway.onMissions = { _ ->
            missionsReply(
                missionScore = JSONObject().put("validScore", 80).put("daily", daily(week = 1 shl 1)),
                dailyRsp = JSONObject().put("adId", "custom-ad").put("score", 9),
            )
        }
        val masked = rig.points.load(token)
        assertTrue(masked.getBoolean("signed"))
        assertEquals("custom-ad", masked.getString("signAdId"))
        assertEquals(9, masked.getInt("signScore"))
        assertEquals(80, masked.getInt("total"))
    }

    @Test fun loadRejectsMissionErrorWithMappedProviderMessage() {
        val rig = IlifeTestRig()
        rig.gateway.onMissions = { _ -> JSONObject().put("code", -99).put("msg", "synthetic") }
        assertEquals(CampusServiceMessages.water(-99, "synthetic"), failure { rig.points.load(token) })
        assertTrue(rig.gateway.log.none { it == "accScore" || it == "ledger" })
    }

    @Test fun loadLockedDayWaitsUntilTomorrowRegardlessOfLastAttempt() {
        val rig = IlifeTestRig()
        rig.store.fullDay = "2026-12-15"
        rig.store.lastAt = now - 1000L
        rig.gateway.onMissions = { _ -> missionsReply() }
        val data = rig.points.load(token)
        assertTrue(data.getBoolean("dayLocked"))
        assertEquals(fourteenHours, data.getLong("wait"))
    }

    @Test fun statusReflectsLockedDayAndCooldown() {
        val rig = IlifeTestRig()
        rig.store.fullDay = "2026-12-15"
        val locked = rig.points.status()
        assertTrue(locked.getBoolean("dayLocked"))
        assertEquals(fourteenHours, locked.getLong("wait"))

        rig.store.fullDay = ""
        rig.store.lastAt = now - 1000L
        val cooling = rig.points.status()
        assertFalse(cooling.getBoolean("dayLocked"))
        assertEquals(599_000L, cooling.getLong("wait"))

        rig.store.lastAt = now - 600_000L
        assertEquals(0L, rig.points.status().getLong("wait"))
    }

    // ---- 签到 ----

    @Test fun signInRejectsLockedDayAndRequiresUid() {
        val rig = IlifeTestRig()
        rig.store.fullDay = "2026-12-15"
        assertEquals("今天已经跑满，明天再来", failure { rig.points.signIn(token, JSONObject()) })
        assertTrue(rig.gateway.scoreCalls.isEmpty())

        rig.store.fullDay = ""
        rig.store.uidValue = ""
        rig.gateway.onUid = { "" }
        assertEquals("取不到账号标识，请重新登录", failure { rig.points.signIn(token, JSONObject()) })
        assertTrue(rig.gateway.scoreCalls.isEmpty())
    }

    @Test fun signInUsesStoredUidAsFallbackAndSavesLiveUid() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "stored-uid"
        rig.gateway.onUid = { "" }
        val args = JSONObject().put("weekday", 4).put("adId", "DAILY_CHECK_IN").put("score", 7)
        assertEquals(true, rig.points.signIn(token, args).getBoolean("signed"))
        assertEquals("stored-uid", rig.gateway.scoreCalls.single().uid)
        assertEquals(4, rig.gateway.scoreCalls.single().weekday)
        assertEquals(7, rig.gateway.scoreCalls.single().score)

        val live = IlifeTestRig()
        live.store.uidValue = "stored-uid"
        live.gateway.onUid = { "live-uid" }
        assertTrue(live.points.signIn(token, JSONObject()).getBoolean("signed"))
        assertEquals("live-uid", live.gateway.scoreCalls.single().uid)
        assertEquals("live-uid", live.store.uidValue)
    }

    @Test fun signInTriesCandidatesInRollingOrderAndPersistsWinner() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.store.protocol = 1
        rig.gateway.onScoreSend = { call ->
            when (call.candidate) {
                1 -> JSONObject().put("code", -1).put("msg", "验签失败")
                2 -> JSONObject().put("code", 0)
                else -> JSONObject().put("code", -1).put("msg", "签名异常")
            }
        }
        assertTrue(rig.points.signIn(token, JSONObject()).getBoolean("signed"))
        assertEquals(listOf(1, 2), rig.gateway.scoreCalls.map { it.candidate })
        assertEquals(2, rig.store.protocol)

        val base = IlifeTestRig()
        base.store.uidValue = "uid-1"
        base.gateway.onScoreSend = { call ->
            when (call.candidate) {
                0 -> JSONObject().put("code", -1).put("msg", "签名错误")
                1 -> JSONObject().put("code", 0)
                else -> JSONObject().put("code", -1).put("msg", "验签失败")
            }
        }
        assertTrue(base.points.signIn(token, JSONObject()).getBoolean("signed"))
        assertEquals(listOf(0, 1), base.gateway.scoreCalls.map { it.candidate })
        assertEquals(1, base.store.protocol)
    }

    @Test fun signInStopsOnNonSignatureErrorWithoutRetryingCandidates() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.gateway.onScoreSend = { JSONObject().put("code", -98).put("msg", "synthetic") }
        assertEquals(CampusServiceMessages.water(-98, "synthetic"),
            failure { rig.points.signIn(token, JSONObject()) })
        assertEquals(listOf(0), rig.gateway.scoreCalls.map { it.candidate })
    }

    @Test fun signInReportsSignatureProtocolChangeWhenEveryCandidateIsRejected() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.gateway.onScoreSend = { JSONObject().put("code", -1).put("msg", "签名错误") }
        assertEquals("签名校验未通过，接口可能已改版",
            failure { rig.points.signIn(token, JSONObject()) })
        assertEquals(listOf(0, 1, 2), rig.gateway.scoreCalls.map { it.candidate })
        assertEquals(0, rig.store.protocol)
    }

    @Test fun signInAllowsOnlyOneRunWhileAnotherIsInFlight() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        rig.gateway.onScoreSend = {
            entered.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
            JSONObject().put("code", 0)
        }
        var first: JSONObject? = null
        var firstError: Throwable? = null
        val worker = Thread {
            try {
                first = rig.points.signIn(token, JSONObject())
            } catch (error: Throwable) {
                firstError = error
            }
        }
        worker.start()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        assertEquals("上一轮还在跑，请稍候", failure { rig.points.signIn(token, JSONObject()) })
        release.countDown()
        worker.join(5000)
        assertNull(firstError)
        assertTrue(first!!.getBoolean("signed"))
        assertEquals(1, rig.gateway.scoreCalls.size)
    }

    // ---- 领分 ----

    @Test fun runRejectsLockedDayBeforeCooldownAndCooldownBeforeRunning() {
        val rig = IlifeTestRig()
        rig.store.fullDay = "2026-12-15"
        rig.store.lastAt = now - 1000L
        assertEquals("今天已经跑满，明天再来", failure { rig.points.run(token) })

        rig.store.fullDay = ""
        rig.store.lastAt = now - 300_000L
        assertEquals("刚领过，还要等 5 分钟", failure { rig.points.run(token) })
        assertTrue(rig.gateway.log.isEmpty())
    }

    @Test fun runRejectsSecondRunWhileInFlight() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        rig.gateway.onMissions = { _ ->
            entered.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
            missionsReply()
        }
        var firstError: Throwable? = null
        val worker = Thread {
            try {
                rig.points.run(token)
            } catch (error: Throwable) {
                firstError = error
            }
        }
        worker.start()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        assertEquals("上一轮还在跑，请稍候", failure { rig.points.run(token) })
        release.countDown()
        worker.join(5000)
        assertNull(firstError)
    }

    @Test fun runRequiresUidBeforeCallingMissions() {
        val rig = IlifeTestRig()
        rig.store.uidValue = ""
        rig.gateway.onUid = { "" }
        assertEquals("登录信息不完整，请重新登录", failure { rig.points.run(token) })
        assertEquals(listOf("uid"), rig.gateway.log)

        rig.store.uidValue = "stored-uid"
        rig.gateway.onMissions = { _ -> JSONObject().put("code", -21).put("msg", "synthetic") }
        assertEquals(CampusServiceMessages.water(-21, "synthetic"), failure { rig.points.run(token) })
        assertTrue(rig.gateway.log.contains("missions"))
        assertTrue(rig.gateway.scoreCalls.isEmpty())
    }

    @Test fun runSkipsSignedInDailyAndLocksDayWithoutSavingAttemptTime() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.store.lastAt = 12345L
        rig.gateway.onMissions = { _ ->
            missionsReply(
                missionScore = JSONObject().put("validScore", 50).put("totalScore", 200)
                    .put("daily", daily(week = 1 shl 1)),
                dailyRsp = JSONObject().put("adId", "DAILY_CHECK_IN").put("score", 5),
            )
        }
        rig.gateway.onAccScore = { _ -> ok(JSONObject().put("validScore", 50).put("totalScore", 200)) }
        val result = rig.points.run(token)
        assertEquals(listOf("每日签到" to "skipped"), items(rig))
        assertEquals("今日已签到", rig.progress.single().getString("reason"))
        assertTrue(result.getBoolean("dayLocked"))
        assertEquals("今天已经跑满，明天再来", result.getString("message"))
        assertEquals(fourteenHours, result.getLong("wait"))
        assertEquals(0, result.getInt("gained"))
        assertTrue(result.getBoolean("verified"))
        assertEquals("2026-12-15", rig.store.fullDay)
        assertEquals(12345L, rig.store.lastAt)
        assertTrue(rig.gateway.scoreCalls.isEmpty())
    }

    @Test fun runExecutesDailySignMissionsAndLedgerWithVerification() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.gateway.onUid = { "uid-1" }
        var accCalls = 0
        rig.gateway.onAccScore = { _ ->
            accCalls++
            if (accCalls == 1) {
                ok(JSONObject().put("validScore", 100).put("totalScore", 500)
                    .put("daily", daily(week = 0))
                    .put("limits", limits(limitRow("ad-a", 1), limitRow("ad-done", 1))))
            } else {
                ok(JSONObject().put("validScore", 105).put("totalScore", 509))
            }
        }
        var missionCalls = 0
        rig.gateway.onMissions = { _ ->
            missionCalls++
            if (missionCalls == 1) {
                missionsReply(
                    JSONArray()
                        .put(missionRow("看视频A", "ad-a", 3, 2))
                        .put(missionRow("看视频B", "ad-b", 2, 2))
                        .put(missionRow("已完成", "ad-done", 4, 1))
                        .put(missionRow("权益阅读", "ad-rights", 9, 1))
                        .put(missionRow("带链接", "ad-url", 5, 1, "https://example.invalid/x"))
                        .put(missionRow("零分", "ad-zero", 0, 1))
                        .put(missionRow("超额", "ad-big", 101, 1))
                        .put(missionRow("无上限", "ad-inf", 2, 0)),
                    missionScore = JSONObject().put("validScore", 120).put("totalScore", 510)
                        .put("daily", daily(week = 0)),
                    dailyRsp = JSONObject().put("adId", "DAILY_CHECK_IN").put("score", 5),
                )
            } else {
                ok(JSONObject().put("accScoreRsp", JSONObject().put("validScore", 106).put("totalScore", 511)))
            }
        }
        rig.gateway.onLedger = { _ ->
            ok(JSONObject().put("list", JSONArray()
                .put(JSONObject().put("ctime", now).put("data", JSONObject().put("adId", "ad-b")))
                .put(JSONObject().put("ctime", now - 24 * 60 * 60 * 1000L)
                    .put("data", JSONObject().put("adId", "ad-b")))))
        }
        val result = rig.points.run(token)
        assertEquals(listOf(
            "已完成" to "skipped",
            "每日签到" to "ok",
            "看视频A" to "ok",
            "看视频B" to "ok",
        ), items(rig))
        assertEquals("今日已达上限", rig.progress.first().getString("reason"))
        assertEquals(listOf(
            IlifeScoreCall(token, "uid-1", "DAILY_CHECK_IN", true, 2, 5, 0),
            IlifeScoreCall(token, "uid-1", "ad-a", false, 2, 3, 0),
            IlifeScoreCall(token, "uid-1", "ad-b", false, 2, 2, 0),
        ), rig.gateway.scoreCalls)
        assertEquals(listOf(30_000L, 30_000L), rig.sleeper.delays)
        assertEquals(106, result.getInt("score"))
        assertEquals(511, result.getInt("total"))
        assertEquals(11, result.getInt("gained"))
        assertTrue(result.getBoolean("verified"))
        assertTrue(result.getBoolean("dayLocked"))
        assertEquals(fourteenHours, result.getLong("wait"))
        assertEquals("今天已经跑满，明天再来", result.getString("message"))
        assertFalse(result.has("stopped"))
        assertEquals("2026-12-15", rig.store.fullDay)
        assertEquals(now, rig.store.lastAt)
        assertEquals("uid-1", rig.store.uidValue)
        assertEquals(0, rig.store.protocol)
    }

    @Test fun runStopsOnRateLimitAndReportsCooldownWithoutLockingDay() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.gateway.onMissions = { _ ->
            missionsReply(dailyRsp = JSONObject().put("adId", "DAILY_CHECK_IN").put("score", 5))
        }
        rig.gateway.onAccScore = { _ -> ok(JSONObject()) }
        rig.gateway.onScoreSend = { JSONObject().put("code", -98).put("msg", "synthetic") }
        val result = rig.points.run(token)
        assertEquals(listOf("每日签到" to "failed"), items(rig))
        assertEquals("操作太频繁", rig.progress.single().getString("reason"))
        assertEquals("-98", result.getString("stopped"))
        assertEquals("操作太频繁，今天先到这", result.getString("message"))
        assertEquals(600_000L, result.getLong("wait"))
        assertFalse(result.getBoolean("dayLocked"))
        assertEquals("", rig.store.fullDay)
        assertEquals(0L, rig.store.lastAt)
        assertEquals(listOf(0), rig.gateway.scoreCalls.map { it.candidate })
    }

    @Test fun runStopsOnExpiredSessionWithItsOwnMessage() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.gateway.onMissions = { _ ->
            missionsReply(dailyRsp = JSONObject().put("adId", "DAILY_CHECK_IN").put("score", 5))
        }
        rig.gateway.onAccScore = { _ -> ok(JSONObject()) }
        rig.gateway.onScoreSend = { JSONObject().put("code", -99).put("msg", "synthetic") }
        val result = rig.points.run(token)
        assertEquals(listOf("每日签到" to "failed"), items(rig))
        assertEquals("登录已过期", rig.progress.single().getString("reason"))
        assertEquals("-99", result.getString("stopped"))
        assertEquals("登录已过期，请重新登录", result.getString("message"))
        assertEquals(0L, result.getLong("wait"))
        assertFalse(result.getBoolean("dayLocked"))
    }

    @Test fun runStopsOnSignatureFailureWhenEveryCandidateIsRejected() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.gateway.onMissions = { _ ->
            missionsReply(dailyRsp = JSONObject().put("adId", "DAILY_CHECK_IN").put("score", 5))
        }
        rig.gateway.onAccScore = { _ -> ok(JSONObject()) }
        rig.gateway.onScoreSend = { JSONObject().put("code", -1).put("msg", "验签失败") }
        val result = rig.points.run(token)
        assertEquals(listOf("每日签到" to "failed"), items(rig))
        assertEquals("签名校验未通过", rig.progress.single().getString("reason"))
        assertEquals("signature", result.getString("stopped"))
        assertEquals("签名校验未通过，接口可能已改版", result.getString("message"))
        assertEquals(listOf(0, 1, 2), rig.gateway.scoreCalls.map { it.candidate })
        assertEquals(0L, result.getLong("wait"))
    }

    @Test fun runStopsOnNetworkErrorAfterEarlierSuccess() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.gateway.onMissions = { _ ->
            missionsReply(
                JSONArray().put(missionRow("看视频A", "ad-a", 3, 1)),
                dailyRsp = JSONObject().put("adId", "DAILY_CHECK_IN").put("score", 5),
            )
        }
        rig.gateway.onAccScore = { _ -> ok(JSONObject()) }
        rig.gateway.onScoreSend = { call ->
            if (call.adId == "DAILY_CHECK_IN") JSONObject().put("code", 0)
            else throw IOException("synthetic source failure")
        }
        val result = rig.points.run(token)
        assertEquals(listOf("每日签到" to "ok", "看视频A" to "failed"), items(rig))
        assertEquals("网络异常", rig.progress.last().getString("reason"))
        assertEquals("network", result.getString("stopped"))
        assertEquals("网络异常，已停止", result.getString("message"))
        assertEquals(5, result.getInt("gained"))
        assertFalse(result.getBoolean("verified"))
        assertFalse(result.getBoolean("dayLocked"))
        assertEquals(0L, result.getLong("wait"))
        assertEquals(listOf(30_000L), rig.sleeper.delays)
        assertEquals(0L, rig.store.lastAt)
    }

    @Test fun runSkipsRemainingSameTaskAfterBusinessError() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.gateway.onMissions = { _ ->
            missionsReply(JSONArray().put(missionRow("看视频A", "ad-a", 3, 3)))
        }
        rig.gateway.onAccScore = { _ ->
            ok(JSONObject().put("limits", limits(limitRow("ad-a", 0))))
        }
        rig.gateway.onScoreSend = { JSONObject().put("code", -15).put("msg", "synthetic") }
        val result = rig.points.run(token)
        assertEquals(1, rig.gateway.scoreCalls.size)
        assertEquals(listOf("看视频A" to "failed"), items(rig))
        assertEquals(CampusServiceMessages.water(-15, "synthetic"),
            rig.progress.single().getString("reason"))
        assertFalse(result.has("stopped"))
        assertFalse(result.has("message"))
        assertFalse(result.getBoolean("dayLocked"))
        assertEquals(600_000L, result.getLong("wait"))
        assertEquals(now, rig.store.lastAt)
        assertTrue(rig.sleeper.delays.isEmpty())
    }

    @Test fun runTruncatesAtThirtyAttemptsAndDoesNotLockDay() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.gateway.onMissions = { _ ->
            missionsReply(JSONArray().put(missionRow("刷分", "ad-many", 1, 100)))
        }
        rig.gateway.onAccScore = { _ -> ok(JSONObject()) }
        rig.gateway.onScoreSend = { JSONObject().put("code", 0) }
        val result = rig.points.run(token)
        assertEquals(30, rig.gateway.scoreCalls.size)
        assertEquals(29, rig.sleeper.delays.size)
        assertEquals(30, result.getInt("gained"))
        assertFalse(result.getBoolean("dayLocked"))
        assertFalse(result.has("message"))
        assertEquals(600_000L, result.getLong("wait"))
        assertEquals("", rig.store.fullDay)
        assertEquals(now, rig.store.lastAt)
    }

    @Test fun runStopsWhenInterruptedBetweenAttempts() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.sleeper.allow = false
        rig.gateway.onMissions = { _ ->
            missionsReply(
                JSONArray().put(missionRow("看视频A", "ad-a", 3, 1)),
                dailyRsp = JSONObject().put("adId", "DAILY_CHECK_IN").put("score", 5),
            )
        }
        rig.gateway.onAccScore = { _ -> ok(JSONObject()) }
        rig.gateway.onScoreSend = { JSONObject().put("code", 0) }
        val result = rig.points.run(token)
        assertEquals(1, rig.gateway.scoreCalls.size)
        assertEquals(listOf(30_000L), rig.sleeper.delays)
        assertEquals("interrupted", result.getString("stopped"))
        assertEquals("已停止", result.getString("message"))
        assertEquals(5, result.getInt("gained"))
        assertFalse(result.getBoolean("dayLocked"))
        assertEquals(0L, result.getLong("wait"))
        assertEquals(0L, rig.store.lastAt)
        assertEquals(listOf("每日签到" to "ok"), items(rig))
    }

    @Test fun runSwitchesProtocolWinnerAfterFallbackAndReusesIt() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.gateway.onMissions = { _ ->
            missionsReply(
                JSONArray().put(missionRow("看视频A", "ad-a", 3, 1)),
                dailyRsp = JSONObject().put("adId", "DAILY_CHECK_IN").put("score", 5),
            )
        }
        rig.gateway.onAccScore = { _ -> ok(JSONObject()) }
        rig.gateway.onScoreSend = { call ->
            when {
                call.adId == "DAILY_CHECK_IN" && call.candidate == 0 ->
                    JSONObject().put("code", -1).put("msg", "验签失败")
                else -> JSONObject().put("code", 0)
            }
        }
        val result = rig.points.run(token)
        assertEquals(listOf(
            "DAILY_CHECK_IN" to 0,
            "DAILY_CHECK_IN" to 1,
            "ad-a" to 1,
        ), rig.gateway.scoreCalls.map { it.adId to it.candidate })
        assertEquals(1, rig.store.protocol)
        assertEquals(8, result.getInt("gained"))
    }

    @Test fun runReportsNoVerifiedIncreaseWhenGainIsZeroButNotFull() {
        val rig = IlifeTestRig()
        rig.store.uidValue = "uid-1"
        rig.gateway.onMissions = { _ ->
            missionsReply(
                JSONArray().put(missionRow("看视频A", "ad-a", 3, 1)),
                dailyRsp = JSONObject().put("adId", "DAILY_CHECK_IN").put("score", 5),
            )
        }
        var accCalls = 0
        rig.gateway.onAccScore = { _ ->
            accCalls++
            if (accCalls == 1) ok(JSONObject().put("validScore", 100).put("totalScore", 500))
            else ok(JSONObject().put("validScore", 105).put("totalScore", 500))
        }
        rig.gateway.onScoreSend = { call ->
            if (call.adId == "DAILY_CHECK_IN") JSONObject().put("code", 0)
            else JSONObject().put("code", -15).put("msg", "synthetic")
        }
        val result = rig.points.run(token)
        assertEquals(0, result.getInt("gained"))
        assertTrue(result.getBoolean("verified"))
        assertEquals("请求已发送，但未核验到积分增加", result.getString("message"))
        assertFalse(result.getBoolean("dayLocked"))
        assertEquals("", rig.store.fullDay)
        assertEquals(now, rig.store.lastAt)
    }
}
