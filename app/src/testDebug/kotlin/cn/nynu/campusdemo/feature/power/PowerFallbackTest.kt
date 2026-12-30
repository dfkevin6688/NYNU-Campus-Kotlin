package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.testing.TEST_NOON
import cn.nynu.campusdemo.testing.areasData
import cn.nynu.campusdemo.testing.roomsData
import cn.nynu.campusdemo.testing.readData
import cn.nynu.campusdemo.testing.loginRequiredData
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PowerFallbackTest {
    @Test fun missingAssetReusesOneAuthorizationReplyToSelectAndReadARoom() {
        val fixture = PowerFixture(withBundledDirectory = false)
        val flow = fixture.flow
        val gateway = fixture.gateway
        flow.start()
        assertFalse(flow.openSelection().accepted)
        assertFalse(flow.refresh().accepted)
        val raw = """{"areaFields":[["1","甲校区"]],"buildingFields":[["1","10,7","甲1楼"]]}"""
        val areas = PowerReadContract.decodeOfficial("areas", "{}", raw)
        gateway.reply(data = areas.data, issue = areas.issue)
        assertTrue(flow.state.canPick)
        assertEquals(listOf("甲校区"), flow.areas().map { it.name })
        assertTrue(flow.openSelection().accepted)
        assertTrue(flow.selectArea("1").accepted)
        assertTrue(flow.selectBuilding("10").accepted)
        assertEquals(listOf(PowerReadKind.Areas, PowerReadKind.Rooms), gateway.calls.map { it.request.kind })
        assertEquals("7", gateway.calls.last().request.compCode)
        gateway.reply(data = roomsData("101" to "A101", "102" to "A102"))
        val floors = flow.state.selection?.step as PowerSelectionStep.Floors
        assertEquals(PowerFloorOrigin.Official, floors.origin)
        assertTrue(flow.selectFloor(floors.floors.single().floor).accepted)
        assertTrue(flow.chooseRoom("102").accepted)
        assertEquals("102", gateway.calls.last().request.roomId)
        gateway.reply(data = readData("40.50", TEST_NOON))
        assertEquals(1, fixture.bindingWrites)
        assertEquals(1, fixture.meterWrites)
        assertEquals(40.5, flow.state.ledger?.last?.power ?: -1.0, 0.0)
    }

    @Test fun failureKeepsScopedHistoryAndRetryRecoversWithoutAnotherDirectoryQuery() {
        val fixture = PowerFixture(now = { TEST_NOON + 24 * 60 * 60 * 1000L }, withBundledDirectory = false)
        val flow = fixture.flow
        val gateway = fixture.gateway
        val saved = fixture.bindingOf(fixture.bundledBuilding, DormRoom("101", "A101"))
        fixture.seedBinding(saved)
        fixture.seedReading(saved, "43.90", TEST_NOON - 2000)
        fixture.seedReading(saved, "42.10", TEST_NOON - 1000)
        flow.start()
        gateway.reply(data = areasData().put("buildings", JSONArray()))
        assertEquals(PowerAuthorization.Unavailable(PowerNativeCopy.DIRECTORY_UNAVAILABLE), flow.state.authorization)
        assertEquals(saved.raw, flow.state.binding?.raw)
        assertEquals(42.1, flow.state.ledger!!.last!!.power, 0.0)
        assertEquals(2, flow.state.ledger!!.points.size)
        assertTrue(flow.state.canRefresh)
        assertTrue(flow.openDetails().accepted)
        flow.closeDetails()
        assertTrue(flow.checkAuthorization().accepted)
        assertFalse(flow.checkAuthorization().accepted)
        gateway.reply(data = areasData())
        assertTrue(flow.refresh().accepted)
        gateway.reply(data = loginRequiredData("需要重新登录"))
        assertTrue(flow.state.authorization is PowerAuthorization.LoginRequired)
        assertEquals(2, flow.state.ledger!!.points.size)
        assertEquals(0, fixture.meterWrites)
        assertEquals(listOf(PowerReadKind.Areas, PowerReadKind.Areas, PowerReadKind.Read), gateway.calls.map { it.request.kind })
    }

    @Test fun logoutDropsOldDirectoryAndRoomCallbacks() {
        val fixture = PowerFixture(withBundledDirectory = false)
        val flow = fixture.flow
        val gateway = fixture.gateway
        flow.start()
        val first = gateway.lastTicketId()
        flow.reset()
        gateway.replyTo(first, data = areasData())
        assertTrue(flow.areas().isEmpty())
        assertNull(flow.state.binding)
        assertEquals(PowerAuthorization.Unknown, flow.state.authorization)

        fixture.authorize()
        fixture.openBuilding(fixture.bundledBuilding)
        val rooms = gateway.lastTicketId()
        flow.reset()
        gateway.replyTo(rooms, data = roomsData("101" to "A101"))
        assertTrue(flow.areas().isEmpty())
        assertNull(flow.state.selection)
        assertNull(flow.state.ledger)
        assertEquals(0, fixture.bindingWrites)
        assertEquals(0, fixture.meterWrites)
    }

    @Test fun roomFailureCanRetryAndBackCancelsOnlyItsActiveRead() {
        val fixture = PowerFixture(withBundledDirectory = false)
        val flow = fixture.flow
        val gateway = fixture.gateway
        fixture.authorize()
        fixture.openBuilding(fixture.bundledBuilding)
        gateway.reply(issue = "upstream")
        assertTrue(flow.state.selection?.step is PowerSelectionStep.RoomReadFailed)
        assertTrue(flow.retryRoomsRead().accepted)
        assertFalse(flow.retryRoomsRead().accepted)
        val roomTicket = gateway.calls.last().ticket
        assertTrue(flow.selectionBack().accepted)
        assertEquals(listOf(roomTicket), gateway.cancelled)
        gateway.replyTo(roomTicket.id, data = roomsData("101" to "A101"))
        assertTrue(flow.state.selection?.step is PowerSelectionStep.Buildings)
        assertTrue(flow.selectBuilding(fixture.officialBuilding.id).accepted)
        gateway.reply(data = roomsData("201" to "A201"))
        assertTrue(flow.state.selection?.step is PowerSelectionStep.Floors)
        assertEquals(3, gateway.calls(PowerReadKind.Rooms).size)
    }

    @Test fun explicitMinimumVersionRemainsBlockedUntilAConfirmedCompatibleReply() {
        val required = JSONObject().put("required", true)
        assertTrue(powerFallbackVersionIssue(required, "", false)!!.contains("版本过低"))
        assertNotNull(powerFallbackVersionIssue(null, "upgrade_required", false))
        assertNotNull(powerFallbackVersionIssue(null, "offline", true))
        assertNull(powerFallbackVersionIssue(null, "offline", false))
        assertNull(powerFallbackVersionIssue(JSONObject().put("required", false), "", true))
    }
}
