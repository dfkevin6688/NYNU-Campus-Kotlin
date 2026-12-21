package cn.nynu.campusdemo

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IlifeReadBridgeTest {
    private class Fixture(var session: String = "synthetic session") {
        val pending = mutableListOf<Runnable>()
        val ui = mutableListOf<Runnable>()
        val delivered = mutableListOf<String>()
        val calls = mutableListOf<Pair<IlifeReadBridge.Operation, String>>()
        var sessionReads = 0
        var fallback = 0
        var scheduled = 0
        var busy = 0
        var onPage = true
        var accept = true
        var reject = false
        var response: () -> JSONObject = { JSONObject().put("code", 0) }

        fun submit(op: String?, id: String? = "read-7", params: String? = "{}") =
            IlifeReadBridge.submitWithReader(id, op, params,
                { sessionReads++; session },
                { operation, args, _ -> calls += operation to args.optString("did"); response() },
                { task, whenBusy ->
                    scheduled++
                    if (accept) {
                        if (reject) whenBusy.run() else pending += task
                    }
                    accept
                },
                { task -> fallback++; pending += task },
                { busy++ },
                { ui += it }, { onPage }, { delivered += it })

        fun work() { pending.removeAt(0).run() }
        fun post() { ui.removeAt(0).run() }
    }

    @Test fun onlySixEstablishedReadActionsAreAllowedAndMalformedInputIsIgnored() {
        assertEquals(setOf("status", "scoreBalance", "device", "billDetail", "todaySpend", "bills"),
            IlifeReadBridge.Operation.entries.map { it.wireName }.filter { IlifeReadBridge.handles(it) }.toSet())
        val f = Fixture()
        for (op in listOf(null, "", "points", "start", "end", "sendCode", "login", "logout", "session", "openUrl", "bills ")) {
            assertFalse(IlifeReadBridge.handles(op))
            f.submit(op)
        }
        f.submit("device", "a".repeat(65))
        f.submit("device", "\"x\"")
        f.submit("device", params = null)
        f.submit("status", params = "[1]")
        assertEquals(0, f.scheduled)
        assertEquals(0, f.sessionReads)
    }

    @Test fun acceptedReadIsQueuedExactlyOnceAndReadsSessionOnlyOnWork() {
        val f = Fixture("")
        f.submit("device", params = """{"did":"fake-device"}""")
        assertEquals(1, f.scheduled)
        assertEquals(0, f.fallback)
        assertEquals(0, f.sessionReads)
        f.session = "new synthetic session before reading"
        f.work()
        assertEquals(1, f.sessionReads)
        assertEquals(listOf(IlifeReadBridge.Operation.DEVICE to "fake-device"), f.calls)
        assertEquals(0, f.delivered.size)
        f.post()
        assertEquals(listOf("window.ilifeResult?.(\"read-7\",{},\"\")"), f.delivered)
    }

    @Test fun legacyFallsBackOnceButBusyReadDoesNotStartFallbackOrOpenAReader() {
        val legacy = Fixture().also { it.accept = false }
        legacy.submit("bills")
        assertEquals(1, legacy.fallback)
        assertEquals(1, legacy.pending.size)
        val full = Fixture().also { it.reject = true }
        full.submit("bills")
        assertEquals(1, full.busy)
        assertEquals(0, full.fallback)
        assertEquals(0, full.sessionReads)
        assertTrue(full.pending.isEmpty())
    }

    @Test fun signedOutRollupIsQuietButOtherReadsSaySignInWithoutReadingData() {
        val f = Fixture("")
        f.submit("todaySpend")
        f.work()
        f.post()
        assertTrue(f.delivered[0].endsWith("{\"loggedIn\":false},\"\")"))
        f.submit("device")
        f.work()
        f.post()
        assertTrue(f.delivered[1].contains("请先登录慧生活"))
        assertTrue(f.calls.isEmpty())
    }

    @Test fun postingStillRechecksTheCurrentOwnerBeforeDelivering() {
        val f = Fixture()
        f.submit("device")
        f.work()
        assertEquals(1, f.ui.size)
        f.onPage = false
        f.post()
        assertTrue(f.delivered.isEmpty())
    }

    @Test fun readFailureAndExplicitExpiryKeepTheirDistinctOldWireState() {
        val f = Fixture()
        f.response = { throw IOException("synthetic source failure") }
        f.submit("todaySpend")
        f.work()
        f.post()
        assertTrue(f.delivered[0].contains("{\"loggedIn\":true}"))
        assertTrue(f.delivered[0].contains("网络异常，请稍后重试"))
        f.response = { JSONObject().put("code", -21) }
        f.submit("todaySpend")
        f.work()
        f.post()
        assertTrue(f.delivered[1].contains("{\"loggedIn\":false}"))
    }
}
