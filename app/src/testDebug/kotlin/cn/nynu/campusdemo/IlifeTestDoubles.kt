package cn.nynu.campusdemo

import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject

/** Shared synthetic doubles for the Ilife flows; never touches the network or real credentials. */
internal val ilifeTestZone: ZoneId = ZoneId.of("Asia/Shanghai")

/** Tuesday 2026-12-15 10:00 in Asia/Shanghai (weekdayMon1 == 2). */
internal fun ilifeTestNow(): Long =
    LocalDateTime.of(2026, 12, 15, 10, 0).atZone(ilifeTestZone).toInstant().toEpochMilli()

internal data class IlifeScoreCall(
    val token: String,
    val uid: String,
    val adId: String,
    val signIn: Boolean,
    val weekday: Int,
    val score: Int,
    val candidate: Int,
)

internal class IlifeTestGateway : IlifeGateway {
    val log = mutableListOf<String>()
    val scoreCalls = mutableListOf<IlifeScoreCall>()
    var onSendCode: (String, String, String) -> JSONObject = { _, _, _ -> JSONObject().put("code", 0) }
    var onLogin: (String, String) -> JSONObject = { _, _ -> JSONObject().put("code", 0) }
    var onSetUseScore: (String, Int) -> JSONObject = { _, _ -> JSONObject().put("code", 0) }
    var onStart: (String, String) -> JSONObject = { _, _ -> JSONObject().put("code", 0) }
    var onEnd: (String, String) -> JSONObject = { _, _ -> JSONObject().put("code", 0) }
    var onMissions: (String) -> JSONObject = { _ -> JSONObject().put("code", 0) }
    var onAccScore: (String) -> JSONObject = { _ -> JSONObject().put("code", 0) }
    var onUid: (String) -> String = { "" }
    var onScoreSend: (IlifeScoreCall) -> JSONObject = { _ -> JSONObject().put("code", 0) }
    var onLedger: (String) -> JSONObject = { _ -> JSONObject().put("code", 0) }
    var onSignatureFailure: (JSONObject?) -> Boolean = { response ->
        val message = response?.optString("msg", "") ?: ""
        message.contains("验签") || message.contains("签名")
    }

    override fun sendCode(phone: String, captcha: String, seed: String): JSONObject {
        log += "sendCode:$phone"
        return onSendCode(phone, captcha, seed)
    }

    override fun login(phone: String, sms: String): JSONObject {
        log += "login:$phone"
        return onLogin(phone, sms)
    }

    override fun setUseScore(token: String, value: Int): JSONObject {
        log += "setUseScore:$value"
        return onSetUseScore(token, value)
    }

    override fun start(did: String, token: String): JSONObject {
        log += "start:$did"
        return onStart(did, token)
    }

    override fun end(did: String, token: String): JSONObject {
        log += "end:$did"
        return onEnd(did, token)
    }

    override fun missions(token: String): JSONObject {
        log += "missions"
        return onMissions(token)
    }

    override fun accScore(token: String): JSONObject {
        log += "accScore"
        return onAccScore(token)
    }

    override fun uidOf(token: String): String {
        log += "uid"
        return onUid(token)
    }

    override fun scoreSend(
        token: String, uid: String, adId: String,
        signIn: Boolean, weekday: Int, score: Int, candidate: Int,
    ): JSONObject {
        val call = IlifeScoreCall(token, uid, adId, signIn, weekday, score, candidate)
        scoreCalls += call
        log += "scoreSend:$adId#$candidate"
        return onScoreSend(call)
    }

    override fun scoreLedger(token: String): JSONObject {
        log += "ledger"
        return onLedger(token)
    }

    override fun isSignatureFailure(response: JSONObject?): Boolean = onSignatureFailure(response)
}

internal class IlifeTestStore : IlifeStore {
    var session: Array<String?>? = null
    var uidValue = ""
    var protocol = 0
    var fullDay = ""
    var lastAt = 0L
    val savedSessions = mutableListOf<Pair<String, String>>()
    var forgetCount = 0
    var lastReadArray: Array<String?>? = null

    override fun readSession(): Array<String?>? {
        // The real vault returns a fresh array on every read; keep the stored pair intact so
        // wiping the returned copy (as the caller does) does not erase the saved session.
        val copy = session?.copyOf() ?: return null
        lastReadArray = copy
        return copy
    }

    override fun saveSession(phone: String, token: String) {
        savedSessions += phone to token
        session = arrayOf(phone, token)
    }

    override fun forgetSession() {
        forgetCount++
        session = null
    }

    override fun uid(): String = uidValue

    override fun saveUid(uid: String) {
        uidValue = uid
    }

    override fun pointsProtocol(): Int = protocol

    override fun savePointsProtocol(candidate: Int) {
        protocol = candidate
    }

    override fun pointsFullDay(): String = fullDay

    override fun savePointsFullDay(day: String) {
        fullDay = day
    }

    override fun pointsAt(): Long = lastAt

    override fun savePointsAt(millis: Long) {
        lastAt = millis
    }
}

internal class IlifeTestClock(var time: Long = ilifeTestNow()) : IlifeClock {
    override fun now(): Long = time
}

internal class IlifeTestSleeper : IlifeSleeper {
    val delays = mutableListOf<Long>()
    var allow = true
    override fun sleep(millis: Long): Boolean {
        delays += millis
        return allow
    }
}

internal class IlifeTestRig(
    val gateway: IlifeTestGateway = IlifeTestGateway(),
    val store: IlifeTestStore = IlifeTestStore(),
    val clock: IlifeTestClock = IlifeTestClock(),
    val sleeper: IlifeTestSleeper = IlifeTestSleeper(),
) {
    val progress = mutableListOf<JSONObject>()
    val opened = mutableListOf<String>()
    val points = IlifePointsFlow(gateway, store, IlifeProgress { progress += it }, clock, sleeper, ilifeTestZone)
    val flow = IlifeCallFlow(gateway, store, points, IlifeUrlOpener { opened += it })
}
