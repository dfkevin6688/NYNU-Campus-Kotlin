package cn.nynu.campusdemo

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IlifeCallBridgeTest {
    private class Fixture(val rig: IlifeTestRig = IlifeTestRig()) {
        val pending = mutableListOf<Runnable>()
        val ui = mutableListOf<Runnable>()
        val delivered = mutableListOf<String>()
        var scheduled = 0
        var fallback = 0
        var busy = 0
        var accept = true
        var reject = false
        var onPage = true

        fun submit(op: String?, id: String? = "points-7", params: String? = "{}") =
            IlifeCallBridge.submit(id, op, params, rig.flow,
                { task, whenBusy ->
                    scheduled++
                    if (accept) {
                        if (reject) whenBusy.run() else pending += task
                    }
                    accept
                },
                { fallback++; pending += it },
                { busy++ },
                { ui += it },
                { onPage },
                { delivered += it })

        fun work() {
            pending.removeAt(0).run()
        }

        fun post() {
            ui.removeAt(0).run()
        }
    }

    @Test fun malformedIdOpOrParamsAreIgnoredBeforeScheduling() {
        val f = Fixture()
        f.submit("session", id = null)
        f.submit("session", id = "")
        f.submit("session", id = "a".repeat(65))
        f.submit("session", id = "\"x\"")
        f.submit("session", id = "has space")
        f.submit(null)
        f.submit("session", params = null)
        f.submit("session", params = "")
        f.submit("session", params = "[1]")
        f.submit("session", params = "not json")
        assertEquals(0, f.scheduled)
        assertEquals(0, f.fallback)
        assertTrue(f.pending.isEmpty())
        assertTrue(f.rig.gateway.log.isEmpty())
        assertNull(f.rig.store.lastReadArray)
    }

    @Test fun validWorkIsQueuedExactlyOnceAndPostsReplyOnUiThread() {
        val f = Fixture()
        f.rig.store.session = arrayOf("13800000000", "synthetic-token")
        f.submit("session", id = "s-1")
        assertEquals(1, f.scheduled)
        assertEquals(0, f.fallback)
        assertEquals(0, f.ui.size)
        f.work()
        assertTrue(f.delivered.isEmpty())
        assertEquals(1, f.ui.size)
        f.post()
        val reply = f.delivered.single()
        assertTrue(reply.startsWith("window.ilifeResult?.(\"s-1\","))
        assertTrue(reply.contains("\"loggedIn\":true"))
        assertTrue(reply.contains("\"phone\":\"13800000000\""))
        assertTrue(reply.endsWith(",\"\")"))
    }

    @Test fun unknownOperationUsesExistingMessageThroughTheFlow() {
        val f = Fixture()
        f.submit("mystery")
        f.work()
        f.post()
        assertEquals(listOf("window.ilifeResult?.(\"points-7\",{},\"未知操作\")"), f.delivered)
    }

    @Test fun inheritedFailureIsDeliveredAsExistingMessage() {
        val f = Fixture()
        f.rig.gateway.onSendCode = { _, _, _ -> throw IOException("synthetic source failure") }
        f.submit("sendCode", params = """{"phone":"13800000000"}""")
        f.work()
        f.post()
        assertEquals(listOf("window.ilifeResult?.(\"points-7\",{},\"网络异常，请稍后重试\")"), f.delivered)
    }

    @Test fun rejectedSchedulingFallsBackOnceButBusyDoesNotStartFallback() {
        val legacy = Fixture().also { it.accept = false }
        legacy.submit("session")
        assertEquals(1, legacy.fallback)
        assertEquals(1, legacy.pending.size)

        val full = Fixture().also { it.reject = true }
        full.submit("session")
        assertEquals(1, full.busy)
        assertEquals(0, full.fallback)
        assertTrue(full.pending.isEmpty())
        assertNull(full.rig.store.lastReadArray)
    }

    @Test fun lateReplyAfterPageChangeIsDropped() {
        val f = Fixture()
        f.rig.store.session = arrayOf("13800000000", "synthetic-token")
        f.submit("session")
        f.work()
        assertEquals(1, f.ui.size)
        f.onPage = false
        f.post()
        assertTrue(f.delivered.isEmpty())

        f.onPage = true
        f.submit("session", id = "next-1")
        f.work()
        f.post()
        val reply = f.delivered.single()
        assertTrue(reply.startsWith("window.ilifeResult?.(\"next-1\","))
        assertTrue(reply.contains("\"loggedIn\":true"))
        assertTrue(reply.contains("\"phone\":\"13800000000\""))
        assertTrue(reply.endsWith(",\"\")"))
    }

    @Test fun oldSessionIsWipedEvenWhenLaterReadFails() {
        val f = Fixture()
        f.rig.store.session = arrayOf("13800000000", "synthetic-token")
        f.rig.gateway.onSendCode = { _, _, _ -> throw IOException("synthetic source failure") }
        f.submit("sendCode", params = """{"phone":"13800000000"}""")
        f.work()
        f.post()
        assertTrue(f.rig.store.lastReadArray!!.all { it == null })
        assertTrue(f.delivered.single().contains("网络异常，请稍后重试"))
    }
}
