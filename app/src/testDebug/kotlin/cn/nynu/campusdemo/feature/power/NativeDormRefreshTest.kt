package cn.nynu.campusdemo.feature.power

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.power.DormPowerBridge
import cn.nynu.campusdemo.feature.power.MeterCache
import cn.nynu.campusdemo.feature.power.NativeDormRefresh
import cn.nynu.campusdemo.feature.power.PowerLedger
import cn.nynu.campusdemo.feature.power.PowerLedgerView
import cn.nynu.campusdemo.feature.power.PowerPoint
import cn.nynu.campusdemo.feature.power.powerAmount
import cn.nynu.campusdemo.host.HostPageReadReply

class NativeDormRefreshTest {
    @Test fun coldStartDoesNotReadUntilExistingCacheHydratesAValidRoom() {
        val fake = Fixture()
        fake.refresh()
        fake.owner.acceptCache(fake.source, 1, """{"label":"demo only"}""", "load",
            MeterCache.Snapshot("{}", PowerLedger(null, emptyList()), 1))
        fake.refresh()
        assertTrue(fake.calls.isEmpty())
        fake.bind(room = "3")
        fake.refresh()
        assertEquals(1, fake.calls.size)
        assertEquals("3", JSONObject(fake.calls.single().second).getString("roomId"))
        assertTrue(fake.display.busy)
    }

    @Test fun duplicateAndLegacyBusyAndSettlementDoNotStartUnauthorizedExtraReads() {
        val f = Fixture()
        f.bind()
        f.refresh(oldPageBusy = true)
        f.refresh(settling = true)
        assertTrue(f.calls.isEmpty())
        assertEquals("22:40–02:30 不可用", f.display.issue)
        f.refresh()
        f.refresh()
        assertEquals(1, f.calls.size)
        assertEquals(1, f.watchdogs.size)
    }

    @Test fun acceptedReadUsesOnlyBoundStoreAndUpdatesTheLedgerDisplay() {
        val f = Fixture()
        f.bind(room = "6")
        f.refresh()
        val fakeResult = JSONObject().put("power", "45").put("at", 2_000L)
        assertTrue(f.finish(fakeResult))
        assertFalse(f.display.busy)
        assertEquals("6", JSONObject(f.storedRoom!!).getString("roomId"))
        val projected = PowerLedgerView(f.display.ledger)
        assertEquals("45.00", powerAmount(projected.current!!.power))
        assertEquals(1, projected.rowCount(true))
        assertEquals("合成房间 6", f.display.room)
        assertEquals(1, f.writes)
    }

    @Test fun upstreamBusyOrFailureAndCacheFailurePreserveThePreviousReading() {
        val f = Fixture()
        val before = PowerLedger(PowerPoint(1L, 11.6), listOf(PowerPoint(1L, 11.6)))
        f.bind(ledger = before)
        f.refresh()
        assertTrue(f.finish(JSONObject().put("code", "busy")))
        assertEquals(0, f.writes)
        assertEquals("正在同步，请稍后重试", f.display.issue)
        assertSame(before, f.display.ledger)
        f.refresh()
        f.saveWorks = false
        assertTrue(f.finish(JSONObject().put("power", "99").put("at", 2L)))
        assertEquals("刷新失败，已保留上次读数", f.display.issue)
        assertSame(before, f.display.ledger)
    }

    @Test fun staleResultFromChangedRoomOrEpochNeverWritesOrDisruptsNewOwner() {
        val f = Fixture()
        f.bind(room = "1")
        f.refresh()
        val old = f.calls.single().first
        f.bind(room = "2")
        f.refresh()
        val new = f.calls.last().first
        assertNotEquals(old, new)
        assertTrue(f.finish(JSONObject().put("power", "1"), id = old))
        assertEquals(0, f.writes)
        assertTrue(f.display.busy)
        f.liveRevision++
        assertTrue(f.finish(JSONObject().put("power", "5").put("at", 3L), id = new))
        assertEquals(0, f.writes)
        assertFalse(f.display.busy)
        assertFalse(f.finish(null, id = "power-1-1"))
    }

    @Test fun losingOriginalViewStripsTheLedgerAndCannotWrite() {
        val f = Fixture()
        f.bind()
        f.refresh()
        assertTrue(f.finish(JSONObject().put("power", "6").put("at", 20L)))
        assertEquals("6.00", powerAmount(f.display.ledger!!.last!!.power))
        f.refresh()
        f.liveRevision++
        assertTrue(f.finish(JSONObject().put("power", "8").put("at", 30L)))
        assertEquals(1, f.writes)
        assertNull(f.display.ledger)
        assertFalse(f.display.busy)
    }

    @Test fun timedOutRequestDoesNotWriteOrClearLaterRequests() {
        val f = Fixture()
        f.bind()
        f.refresh()
        val old = f.calls.single().first
        f.owner.expire(old, f.allowed)
        assertFalse(f.display.busy)
        assertEquals("查询失败，请稍后重试", f.display.issue)
        f.refresh()
        assertTrue(f.finish(JSONObject().put("power", "5").put("at", 3L), id = old))
        assertEquals(0, f.writes)
        assertTrue(f.display.busy)
    }

    @Test fun cachedViewUpdatesBothRoutesAndAnOlderCacheDeliveryCannotRevertNativeRefresh() {
        val f = Fixture()
        val old = PowerLedger(PowerPoint(100L, 14.5), listOf(PowerPoint(100L, 14.5)))
        f.bind(ledger = old)
        assertSame(old, f.display.ledger)
        f.refresh()
        val delayed = f.nextSnapshot(old)
        assertTrue(f.finish(JSONObject().put("power", "13.5").put("at", 40_000L)))
        val updated = checkNotNull(f.display.ledger)
        f.owner.acceptCache(f.source, f.liveRevision, f.binding("3"), "record", delayed)
        assertSame(updated, f.display.ledger)
        assertEquals("13.50", powerAmount(PowerLedgerView(f.display.ledger).current!!.power))
        assertEquals(listOf(13.5, 14.5), (0..1).map { PowerLedgerView(f.display.ledger).row(it).power })
    }

    @Test fun aCompatibilityAutomaticRecordCannotReplaceTheCurrentRoom() {
        val f = Fixture()
        f.bind("3")
        f.bind("6")
        val oldReply = f.nextSnapshot(PowerLedger(PowerPoint(1L, 77.0), emptyList()))
        f.owner.acceptCache(f.source, f.liveRevision, f.binding("3"), "record", oldReply)
        assertNull(f.display.ledger!!.last)
        f.owner.acceptCache(f.source, f.liveRevision, f.binding("6"), "record", oldReply)
        assertEquals(77.0, f.display.ledger!!.last!!.power, 0.0)
        f.owner.clear()
        assertNull(f.display.room)
        assertNull(f.display.ledger)
    }

    @Test fun composeRefreshAndOriginalGateUseOneProviderAndDoNotReplyToTheOldPage() {
        val path = NativePath()
        path.f.bind("3")
        path.request()
        path.request()
        assertEquals(1, path.ui.size)
        assertEquals(1, path.f.watchdogs.size)
        path.drainUi()
        val sent = path.wire.single()
        assertEquals("read", sent.second)
        assertEquals("3", JSONObject(sent.third).getString("roomId"))
        assertEquals(0, path.f.writes)
        path.reply(sent.first, JSONObject().put("power", "7").put("at", 3_000L))
        path.drainUi()
        assertEquals(1, path.f.writes)
        assertEquals(0, path.oldPageReplies)
        assertEquals("7.00", powerAmount(path.f.display.ledger!!.last!!.power))
        assertFalse(path.f.display.busy)
    }

    @Test fun routeDenialsDoNotStartAProviderOrRetryViaTheCompatibilityPath() {
        for ((originalGate, boundRoomStillCurrent, sameEpoch) in listOf(
            Triple(false, true, true), Triple(true, false, true), Triple(true, true, false),
        )) {
            val path = NativePath()
            path.f.bind()
            path.request()
            path.originalGate = originalGate
            path.boundRoomStillCurrent = boundRoomStillCurrent
            if (!sameEpoch) path.f.liveRevision++
            path.drainUi()
            assertEquals(0, path.wire.size)
            assertEquals(0, path.oldPageReplies)
            val timedOut = path.f.watchdogs.single()
            path.f.owner.expire(timedOut, path.f.allowed)
            assertFalse(path.f.display.busy)
            assertEquals(0, path.wire.size)
        }
    }

    @Test fun changedRoomDropsQueuedReadAndTheOneCurrentTicketRemainsTheOnlyLaunch() {
        val path = NativePath()
        path.f.bind("3")
        path.request()
        path.f.bind("6")
        path.request()
        path.drainUi()
        val current = path.wire.single()
        assertEquals("6", JSONObject(current.third).getString("roomId"))
        val oldId = path.f.watchdogs.first()
        path.reply(oldId, JSONObject().put("power", "99").put("at", 1_000L))
        path.drainUi()
        assertEquals(0, path.f.writes)
        assertEquals(current.first, path.bridge.currentPower())
        assertTrue(path.f.display.busy)
        path.reply(current.first, JSONObject().put("power", "4").put("at", 2_000L))
        path.drainUi()
        assertEquals(1, path.f.writes)
        assertEquals(0, path.oldPageReplies)
    }

    @Test fun originalBusyGateAndLateRepliesPreserveCurrentNativeReadingWithoutFallback() {
        val path = NativePath()
        path.f.bind("3")
        path.request()
        path.drainUi()
        val old = path.wire.single().first
        path.f.bind("6")
        path.request() // Old account reader is still occupied.
        path.drainUi()
        assertEquals(1, path.wire.size)
        assertEquals("正在同步，请稍后重试", path.f.display.issue)
        path.reply(old, JSONObject().put("power", "99").put("at", 1_000L))
        path.drainUi()
        assertEquals(0, path.f.writes)
        path.request()
        path.drainUi()
        val recent = path.wire.last().first
        assertNotEquals(old, recent)
        path.reply(recent, JSONObject().put("power", "8").put("at", 2_000L))
        path.drainUi()
        assertEquals(1, path.f.writes)
        assertEquals(0, path.oldPageReplies)
    }

    private class NativePath {
        val f = Fixture()
        var originalGate = true
        var boundRoomStillCurrent = true
        var occupied = false
        var oldPageReplies = 0
        val ui = ArrayDeque<Runnable>()
        val wire = mutableListOf<Triple<String, String, String>>()
        val bridge = DormPowerBridge(HostPageReadReply<Any>({ ui.add(it) }, { true }, { f.source },
            { true }, { _, _ -> oldPageReplies++ }))

        fun request() {
            f.owner.refresh(f.allowed, false, false, { id, query ->
                bridge.requestNativeRead(id, query, { originalGate },
                    { f.owner.ownsPendingDispatch(id) { source, revision -> f.allowed(source, revision) && boundRoomStillCurrent } },
                    { occupied }, { request, mode, body ->
                        occupied = true
                        wire += Triple(request, mode, body)
                    }, { occupied = false }, { request, body, issue -> reply(request, body, issue) })
            }, { f.watchdogs.add(it) })
        }

        fun reply(id: String, payload: JSONObject?, issue: String? = null) {
            bridge.complete(id, payload, issue, { occupied = false }, DormPowerBridge.NativeResult {
                request, body, problem -> f.finish(body, id = request, issue = problem)
            })
        }

        fun drainUi() { while (ui.isNotEmpty()) ui.removeFirst().run() }
    }

    private class Fixture {
        val source = Any()
        var liveRevision = 1L
        var writes = 0
        var saveWorks = true
        var storedRoom: String? = null
        var display = NativeDormRefresh.Display()
        val calls = mutableListOf<Pair<String, String>>()
        val watchdogs = mutableListOf<String>()
        val allowed: (Any, Long) -> Boolean = { existing, rev -> existing === source && rev == liveRevision }
        val owner = NativeDormRefresh<Any>({ display = it }, { 123L })
        private var sequence = 0L
        fun binding(room: String) = JSONObject().put("areaId", "1").put("buildId", "2").put("roomId", room)
            .put("roomName", "合成房间 " + room).toString()
        fun nextSnapshot(ledger: PowerLedger) = MeterCache.Snapshot(ledger.json(), ledger, ++sequence)
        fun bind(room: String = "3", ledger: PowerLedger = PowerLedger(null, emptyList())) =
            owner.acceptCache(source, liveRevision, binding(room), "load", nextSnapshot(ledger))
        fun refresh(oldPageBusy: Boolean = false, settling: Boolean = false) {
            owner.refresh(allowed, oldPageBusy, settling, { id, query -> calls += id to query }, { watchdogs += it })
        }
        fun finish(data: JSONObject?, id: String = calls.last().first, issue: String? = null) =
            owner.complete(id, data, issue, allowed, { origin, raw, reply ->
                assertSame(source, origin)
                storedRoom = raw
                writes++
                if (saveWorks) nextSnapshot((display.ledger ?: PowerLedger(null, emptyList())).record(reply)) else null
            })
    }
}
