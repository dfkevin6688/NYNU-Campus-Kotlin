package cn.nynu.campusdemo

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.power.DormBuilding
import cn.nynu.campusdemo.feature.power.DormChoice
import cn.nynu.campusdemo.feature.power.DormDirectory
import cn.nynu.campusdemo.feature.power.DormFloor
import cn.nynu.campusdemo.feature.power.NativeDormFloorLookup

class NativeDormFloorLookupTest {
    private val directory = requireNotNull(DormDirectory.parse(
        """{"areas":[{"id":"1","name":"Fixture Area"}],"buildings":[{"areaId":"1","buildId":"2","compCode":"8","title":"Fixture Building"}],"rooms":{}}"""
    ))
    private val building = directory.buildings(directory.areas.single()).single()
    private val floor = DormFloor("A", 1)

    private fun approvedReply() = JSONObject().put("rooms", JSONArray()
        .put(JSONObject().put("roomId", "10").put("title", "A110"))
        .put(JSONObject().put("roomId", "11").put("title", "B110"))
        .put(JSONObject().put("roomId", "12").put("title", "A210")))

    private class Harness(timeoutMs: Long = 5_000L) {
        val lookup = NativeDormFloorLookup<Any>({ 12L }, timeoutMs)
        var owner = NativeDormFloorLookup.Selection(Any(), 1L)
        var uiRevision = 1L
        var dispatchAllowed = true
        var bundled = true
        val calls = mutableListOf<Call>()

        data class Call(val source: Any, val id: String, val params: JSONObject, val accepted: (Boolean) -> Unit)

        val current: (NativeDormFloorLookup.Selection<Any>) -> Boolean = {
            owner === it && owner.source === it.source && uiRevision == it.revision
        }
        suspend fun read(building: DormBuilding, floor: DormFloor) =
            lookup.read(owner, building, floor, current, { dispatchAllowed }, { bundled }) { source,id,body,accepted ->
                calls += Call(source, id, body, accepted)
            }

        fun retry(newRevision: Long) {
            lookup.close(owner)
            owner = NativeDormFloorLookup.Selection(Any(), newRevision)
            uiRevision = newRevision
        }
    }

    @Test fun actualReadDispatchesOnceAndExposesOnlyTheApprovedFloor() = runBlocking {
        val h = Harness()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { h.read(building, floor) }
        assertNull(h.read(building, floor))
        val sent = h.calls.single()
        assertSame(h.owner.source, sent.source)
        assertEquals("1", sent.params.getString("areaId"))
        assertEquals("2", sent.params.getString("buildId"))
        assertEquals("8", sent.params.getString("compCode"))
        assertEquals(3, sent.params.length())
        sent.accepted(true)
        assertTrue(h.lookup.complete(sent.id, approvedReply(), null, h.current))
        assertEquals(listOf("10"), pending.await()?.rooms?.map { it.id })
        assertNotNull(h.owner.floorRooms?.binding(DormChoice("1", "2", "10"), 1L))
        assertNull(h.owner.floorRooms?.binding(DormChoice("1", "2", "11"), 1L))
    }

    @Test fun noDispatchWhenAuthorityChangesOrTheFloorIsNotBundled() = runBlocking {
        val h = Harness()
        h.uiRevision++
        assertNull(h.read(building,floor))
        h.uiRevision--
        h.dispatchAllowed = false
        assertNull(h.read(building,floor))
        h.dispatchAllowed = true
        h.bundled = false
        assertNull(h.read(building,floor))
        assertTrue(h.calls.isEmpty())
    }

    @Test fun closeReopenCannotApplyTheOldReplyOrRejectTheNewTicket() = runBlocking {
        val h = Harness()
        val former = h.owner
        val old = async(start = CoroutineStart.UNDISPATCHED) { h.read(building,floor) }
        h.retry(2L)
        val next = async(start = CoroutineStart.UNDISPATCHED) { h.read(building,floor) }
        assertNull(old.await())
        val (first, second) = h.calls
        assertNotEquals(first.id, second.id)
        first.accepted(false)
        assertTrue(h.lookup.complete(first.id, approvedReply(), null, h.current))
        assertFalse(next.isCompleted)
        assertTrue(h.lookup.complete(second.id, approvedReply(), null, h.current))
        assertNotNull(next.await())
        assertNull(former.floorRooms)
    }

    @Test fun leavingOrCancellingNeverDisplaysAnOutOfScopeResult() = runBlocking {
        val h = Harness()
        val inFlight = async(start = CoroutineStart.UNDISPATCHED) { h.read(building,floor) }
        h.uiRevision++
        assertTrue(h.lookup.complete(h.calls[0].id, approvedReply(), null, h.current))
        assertNull(inFlight.await())
        assertNull(h.owner.floorRooms)
        h.retry(2L)
        val cancelled = async(start = CoroutineStart.UNDISPATCHED) { h.read(building,floor) }
        cancelled.cancelAndJoin()
        assertTrue(h.lookup.complete(h.calls[1].id, approvedReply(), null, h.current))
        val retry = async(start = CoroutineStart.UNDISPATCHED) { h.read(building,floor) }
        assertTrue(h.lookup.complete(h.calls[2].id, approvedReply(), null, h.current))
        assertNotNull(retry.await())
    }

    @Test fun declinedFailedAndExpiredInternalRepliesNeverBecomeChoices() = runBlocking {
        val h = Harness()
        val declined = async(start = CoroutineStart.UNDISPATCHED) { h.read(building,floor) }
        h.calls[0].accepted(false)
        assertNull(declined.await())

        val failed = async(start = CoroutineStart.UNDISPATCHED) { h.read(building,floor) }
        assertTrue(h.lookup.complete(h.calls[1].id, approvedReply().put("code","upstream"), null, h.current))
        assertNull(failed.await())
        assertFalse(h.lookup.complete("external", approvedReply(), null, h.current))

        val timed = Harness(10L)
        assertNull(timed.read(building,floor))
        assertTrue(timed.lookup.complete(timed.calls.single().id, approvedReply(), null, timed.current))
        assertNull(timed.owner.floorRooms)
    }
}
