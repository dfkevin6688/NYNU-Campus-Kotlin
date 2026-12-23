package cn.nynu.campusdemo

import org.json.JSONObject

/** Shared synthetic doubles for the Ilife flows; never touches the network or real credentials. */
internal class IlifeTestGateway : IlifeGateway {
    val log = mutableListOf<String>()
    var onSendCode: (String, String, String) -> JSONObject = { _, _, _ -> JSONObject().put("code", 0) }
    var onLogin: (String, String) -> JSONObject = { _, _ -> JSONObject().put("code", 0) }
    var onSetUseScore: (String, Int) -> JSONObject = { _, _ -> JSONObject().put("code", 0) }
    var onStart: (String, String) -> JSONObject = { _, _ -> JSONObject().put("code", 0) }
    var onEnd: (String, String) -> JSONObject = { _, _ -> JSONObject().put("code", 0) }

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
}

internal class IlifeTestStore : IlifeStore {
    var session: Array<String?>? = null
    val savedSessions = mutableListOf<Pair<String, String>>()
    var forgetCount = 0
    var allowForget = true
    private var revision = 0L
    override fun sessionRevision() = revision
    var lastReadArray: Array<String?>? = null

    override fun readSession(): Array<String?>? {
        // The real vault returns a fresh array on every read; keep the stored pair intact so
        // wiping the returned copy (as the caller does) does not erase the saved session.
        val copy = session?.copyOf() ?: return null
        lastReadArray = copy
        return copy
    }

    override fun saveSession(phone: String, token: String, expected: Long): Boolean {
        if (expected != revision) return false
        savedSessions += phone to token
        session = arrayOf(phone, token)
        revision++
        return true
    }

    override fun forgetSession(expected: Long): Boolean {
        if (expected != revision || !allowForget) return false
        forgetCount++
        session = null
        revision++
        return true
    }
}

internal class IlifeTestRig(
    val gateway: IlifeTestGateway = IlifeTestGateway(),
    val store: IlifeTestStore = IlifeTestStore(),
) {
    val opened = mutableListOf<String>()
    val flow = IlifeCallFlow(gateway, store, IlifeUrlOpener { opened += it })
}
