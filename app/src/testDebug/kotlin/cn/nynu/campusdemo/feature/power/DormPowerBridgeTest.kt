package cn.nynu.campusdemo.feature.power

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.power.DormPowerBridge
import cn.nynu.campusdemo.host.HostPageReadReply

class DormPowerBridgeTest {
    @Test fun dormAdmissionIsDelayedToTheUiAndChecksTheLivePageFirst() {
        val f = Fixture()
        f.allow = true
        f.dorm("A", "read", "{}")
        assertTrue(f.events.isEmpty())
        f.allow = false
        f.runNext()
        assertEquals(listOf("owner"), f.events)
        assertTrue(f.feedback.isEmpty())
        assertEquals("", f.coordinator.currentPower())
    }

    @Test fun dormMissingOrOverlongIdsAreDroppedButUsableMalformedIdsGetReply() {
        val f = Fixture()
        for (id in listOf(null, "", "a".repeat(65))) {
            f.dorm(id, "read", "{}")
            f.runNext()
        }
        assertTrue(f.feedback.isEmpty())
        assertTrue(f.events.all { it == "owner" })
        for ((id, mode, data) in listOf(
            Triple("has space", "read", "{}"), Triple("ok", null, "{}"),
            Triple("mode", "unknown", "{}"), Triple("payload", "read", "x".repeat(4097)),
            Triple("absent", "read", null),
        )) {
            f.dorm(id, mode, data)
            f.runNext()
        }
        assertEquals(listOf("has space", "ok", "mode", "payload", "absent"), f.feedback.map { it.id })
        assertTrue(f.feedback.all { it.code == "upstream" && it.message == "查询请求无效" })
        assertTrue(f.events.none { it == "busy" || it.startsWith("launch") })
    }

    @Test fun busyDormReplyDoesNotStartOrReplaceExistingRequest() {
        val f = Fixture()
        f.coordinator.beginPower("resident")
        f.busy = true
        f.dorm("other", "areas", "{}")
        f.runNext()
        assertEquals("resident", f.coordinator.currentPower())
        assertEquals(listOf("owner", "busy", "feedback"), f.events)
        assertEquals(listOf(Problem("other", "busy", "正在同步其他数据，请稍后")), f.feedback)
    }

    @Test fun validDormReadClaimsBeforePassingExactInputsAndStartupFailureReleasesBeforeFeedback() {
        val f = Fixture()
        val params = "x".repeat(4096)
        f.dorm("owner", "rooms", params)
        f.runNext()
        assertEquals("owner", f.coordinator.currentPower())
        assertEquals(Triple("owner", "rooms", params), f.launched)
        f.events.clear()
        f.startFailure = IllegalStateException("synthetic")
        f.dorm("error", "read", "{}")
        f.runNext()
        assertEquals(listOf("owner", "busy", "launch:error", "release", "feedback"), f.events)
        assertEquals(listOf(Problem("error", "upstream", "暂时无法查询电费")), f.feedback)
    }

    private data class Problem(val id: String, val code: String, val message: String)

    private class Fixture {
        var allow = true
        var busy = false
        var startFailure: Exception? = null
        var launched: Triple<String, String, String>? = null
        val events = mutableListOf<String>()
        val ui = ArrayDeque<Runnable>()
        val feedback = mutableListOf<Problem>()
        val coordinator = DormPowerBridge(HostPageReadReply<String>({ ui.add(it) }, { true }, { "surface" }, { true }, { _, _ -> }))
        fun dorm(id: String?, mode: String?, params: String?) {
            coordinator.request(id, mode, params, { events += "owner"; allow }, { events += "busy"; busy },
                { request, query, arguments ->
                    assertEquals(request, coordinator.currentPower())
                    events += "launch:$request"
                    startFailure?.let { throw it }
                    launched = Triple(request, query, arguments)
                }, { events += "release" }, { request, data, issue ->
                    feedback += Problem(request, data.getString("code"), issue)
                    assertEquals(issue, data.getString("error"))
                    events += "feedback"
                })
        }
        fun runNext() = ui.removeFirst().run()
    }
}
