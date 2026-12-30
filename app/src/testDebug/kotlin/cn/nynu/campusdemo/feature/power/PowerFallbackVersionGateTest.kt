package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.testing.areasData
import cn.nynu.campusdemo.CampusNetworkContract
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerFallbackVersionGateTest {
    @Test fun configuredFallbackSendsNumericIdsAndOnlyReadsAfterVersionAllowsIt() {
        val fixture = Fixture()
        val first = ticket(1)
        assertFalse(CampusNetworkContract.requestId(first.id))
        assertTrue(fixture.read(first))
        assertFalse(fixture.read(ticket(2)))
        assertTrue(fixture.official.isEmpty())
        fixture.reply(issue = "upgrade_required")
        assertTrue(fixture.results.single().second.issue.orEmpty().contains("重试"))

        assertTrue(fixture.read(ticket(2)))
        fixture.reply(data = JSONObject().put("required", true))
        assertTrue(fixture.results.last().second.issue.orEmpty().contains("检查更新"))
        assertTrue(fixture.read(ticket(3)))
        fixture.reply(issue = "offline")
        assertTrue(fixture.results.last().second.issue.orEmpty().contains("重试"))
        assertTrue(fixture.official.isEmpty())

        val retry = ticket(4)
        assertTrue(fixture.read(retry))
        fixture.reply(data = JSONObject().put("required", false))
        assertEquals(listOf(retry to PowerReadRequest.areas()), fixture.official)
        assertEquals(retry, fixture.results.last().first)
        assertEquals(2, fixture.results.last().second.data?.getJSONArray("areas")?.length())
        assertTrue(fixture.read(ticket(5)))
        assertEquals(listOf(retry, ticket(5)), fixture.official.map { it.first })
        val wireIds = fixture.versionCalls.map { it.id }
        assertEquals(4, wireIds.size)
        assertEquals(wireIds.size, wireIds.toSet().size)
        assertTrue(wireIds.all(CampusNetworkContract::requestId))
    }

    @Test fun canceledAndOldOwnerRepliesCannotCompleteTheNewAttemptOrClearItsGate() {
        val fixture = Fixture()
        val old = ticket(1)
        assertTrue(fixture.read(old))
        val oldCall = fixture.versionCalls.single()
        oldCall.complete(JSONObject().put("required", false), "")
        fixture.ownerCurrent = false
        assertFalse(oldCall.active())
        fixture.gate.cancel(old)
        fixture.runPosted()
        assertTrue(fixture.official.isEmpty())
        assertTrue(fixture.results.isEmpty())
        assertFalse(fixture.read(ticket(2)))

        fixture.ownerCurrent = true
        val next = PowerTicket(old.id, old.generation + 1)
        assertTrue(fixture.read(next))
        assertFalse(oldCall.active())
        oldCall.complete(JSONObject().put("required", false), "")
        fixture.runPosted()
        assertTrue(fixture.official.isEmpty())
        assertFalse(fixture.read(ticket(3)))

        fixture.reply(data = JSONObject().put("required", true))
        assertEquals(next, fixture.results.single().first)
        assertTrue(fixture.results.single().second.issue.orEmpty().contains("版本过低"))
        assertTrue(fixture.official.isEmpty())
    }

    @Test fun aRejectedDispatchReleasesTheTicketForRetry() {
        val fixture = Fixture()
        fixture.accept = false
        assertFalse(fixture.read(ticket(1)))
        assertTrue(fixture.versionCalls.isEmpty())
        fixture.accept = true
        assertTrue(fixture.read(ticket(2)))
        fixture.reply(data = JSONObject().put("required", false))
        assertEquals(ticket(2), fixture.official.single().first)
    }

    private class Fixture {
        data class VersionCall(
            val id: String,
            val active: () -> Boolean,
            val complete: (JSONObject?, String) -> Unit,
        )

        var ownerCurrent = true
        var accept = true
        private val posted = ArrayDeque<() -> Unit>()
        val gate = PowerFallbackVersionGate({ ownerCurrent }) { posted.addLast(it) }
        val versionCalls = mutableListOf<VersionCall>()
        val official = mutableListOf<Pair<PowerTicket, PowerReadRequest>>()
        val results = mutableListOf<Pair<PowerTicket, PowerReadReply>>()

        fun read(ticket: PowerTicket): Boolean = gate.read(
            ticket, PowerReadRequest.areas(), ::send,
            { original, request, complete ->
                official += original to request
                complete(PowerReadReply(data = areasData()))
                true
            },
        ) { results += ticket to it }

        private fun send(id: String, active: () -> Boolean, complete: (JSONObject?, String) -> Unit): Boolean {
            if (!accept || !CampusNetworkContract.requestId(id) || !active()) return false
            versionCalls += VersionCall(id, active, complete)
            return true
        }

        fun reply(data: JSONObject? = null, issue: String = "") {
            versionCalls.last().complete(data, issue)
            runPosted()
        }

        fun runPosted() {
            while (posted.isNotEmpty()) posted.removeFirst().invoke()
        }
    }

    private fun ticket(serial: Int) = PowerTicket("native-power-0-$serial", 0)
}
