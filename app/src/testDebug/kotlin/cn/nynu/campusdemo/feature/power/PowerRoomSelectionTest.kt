package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.testing.TEST_NOON
import cn.nynu.campusdemo.testing.areasData
import cn.nynu.campusdemo.testing.roomsData
import cn.nynu.campusdemo.testing.readData
import cn.nynu.campusdemo.testing.loginRequiredData
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 原生选房状态机合成测试：校区/楼栋/楼层/房间、19 栋（无内置楼层）官方 rooms 读本地分层、
 * 选房确认一次性/幂等/保存失败、取消/返回/超时/迟到回包、登录失败保留官方边界、无旧页回退。
 */
class PowerRoomSelectionTest {
    @Test
    fun bundledRoomsConfirmOnceSavesPreferenceThenRefreshes() {
        val f = PowerFixture()
        f.authorize()
        assertEquals(1, f.gateway.calls.size)

        assertTrue(f.flow.openSelection().accepted)
        assertEquals(PowerRejection.Busy, f.flow.refresh().reason) // 选择器打开时不能刷新
        assertTrue(f.gateway.calls(PowerReadKind.Read).isEmpty())
        assertTrue(f.flow.selectArea("1").accepted)
        assertTrue(f.flow.selectBuilding(f.bundledBuilding.id).accepted)
        val floorsStep = f.flow.state.selection!!.step as PowerSelectionStep.Floors
        assertEquals(PowerFloorOrigin.Bundled, floorsStep.origin)
        assertEquals(listOf("A 座 1 楼"), floorsStep.floors.map { it.floor.title })
        assertEquals(listOf("101", "102"), floorsStep.floors.single().rooms.map { it.id })
        assertEquals(1, f.gateway.calls.size) // 内置房间不需要官方 rooms 读

        assertTrue(f.flow.selectFloor(floorsStep.floors.single().floor).accepted)
        val roomsStep = f.flow.state.selection!!.step as PowerSelectionStep.Rooms
        assertEquals(listOf("101", "102"), roomsStep.rooms.map { it.id })
        assertEquals(1, f.gateway.calls.size)

        assertTrue(f.flow.chooseRoom("101").accepted)
        assertNull(f.flow.state.selection)
        assertEquals(1, f.bindingWrites)
        val saved = JSONObject(f.bindingMap.values.single())
        assertEquals("1", saved.getString("areaId"))
        assertEquals("10", saved.getString("buildId"))
        assertEquals("101", saved.getString("roomId"))
        assertEquals("A101", saved.getString("roomName"))
        assertEquals(TEST_NOON, saved.getLong("savedAt"))
        assertEquals("甲校区 · 甲1楼 · A101", f.flow.state.roomLabel)
        assertEquals(1, f.gateway.calls(PowerReadKind.Read).size)
        val readParams = JSONObject(f.gateway.calls(PowerReadKind.Read).single().request.params())
        assertEquals("read", readParams.getString("mode"))
        assertEquals("101", readParams.getString("roomId"))
        assertTrue(f.flow.state.readingBusy)

        f.gateway.reply(data = readData("12.5", TEST_NOON + 1_000L, "A101"))
        assertEquals(12.5, f.flow.state.ledger!!.last!!.power, 0.0)
        assertEquals(1, f.meterWrites)
        assertFalse(f.flow.state.readingBusy)

        // 保存成功后重复确认：不再保存、不再发请求。
        assertEquals(PowerRejection.NoSelection, f.flow.chooseRoom("101").reason)
        assertEquals(1, f.bindingWrites)
        assertEquals(1, f.gateway.calls(PowerReadKind.Read).size)
    }

    @Test
    fun staticFloorBuildingReadsOnlyRequestedFloorThroughOfficialPort() {
        val f = PowerFixture()
        f.authorize()
        f.openBuilding(f.staticBuilding)
        val floorsStep = f.flow.state.selection!!.step as PowerSelectionStep.Floors
        assertEquals(PowerFloorOrigin.Static, floorsStep.origin)
        assertEquals(listOf("A 座 1 楼", "A 座 2 楼"), floorsStep.floors.map { it.floor.title })
        assertTrue(floorsStep.floors.all { it.rooms.isEmpty() })
        assertEquals(1, f.gateway.calls.size) // 选楼栋时还不发 requests

        assertTrue(f.flow.selectFloor(PowerFixture.floor("A", 1)).accepted)
        val loading = f.flow.state.selection!!.step as PowerSelectionStep.LoadingRooms
        assertEquals(PowerFloorOrigin.Static, loading.origin)
        assertEquals("A 座 1 楼", loading.floor!!.title)
        assertEquals(2, f.gateway.calls.size)
        val request = f.gateway.calls(PowerReadKind.Rooms).single().request
        val params = JSONObject(request.params())
        assertEquals("rooms", params.getString("mode"))
        assertEquals("1", params.getString("areaId"))
        assertEquals("11", params.getString("buildId"))
        assertEquals("1", params.getString("compCode"))
        assertFalse(params.has("roomId"))
        // 读取中：确认与切换动作被串行拒绝，不产生第二个请求。
        assertEquals(PowerRejection.Busy, f.flow.chooseRoom("101").reason)
        assertEquals(PowerRejection.Busy, f.flow.selectArea("1").reason)
        assertEquals(2, f.gateway.calls.size)

        f.gateway.reply(
            data = roomsData("101" to "A101", "102" to "A102", "201" to "A201", "110" to "B110", "bad" to "A111"),
        )
        val rooms = f.flow.state.selection!!.step as PowerSelectionStep.Rooms
        assertEquals("A 座 1 楼", rooms.floor.title)
        assertEquals(listOf("101", "102"), rooms.rooms.map { it.id }) // A201/B110 属其他楼层；非法行丢弃
        assertEquals(PowerFloorOrigin.Static, rooms.origin)
        assertEquals(listOf("A 座 1 楼", "A 座 2 楼"), rooms.floors.map { it.floor.title })
        assertTrue(f.flow.chooseRoom("102").accepted)
        assertNull(f.flow.state.selection)
        assertEquals("A102", JSONObject(f.bindingMap.values.single()).getString("roomName"))
        assertEquals(1, f.gateway.calls(PowerReadKind.Read).size)
    }

    @Test
    fun staticFloorRoomsFailureOffersRetryAndBackToTheSameFloors() {
        val f = PowerFixture()
        f.authorize()
        f.openBuilding(f.staticBuilding)
        assertTrue(f.flow.selectFloor(PowerFixture.floor("A", 1)).accepted)
        val firstTicket = f.gateway.lastTicketId()
        f.gateway.reply(data = roomsData("201" to "A201")) // 只返回了 2 楼
        val failed = f.flow.state.selection!!.step as PowerSelectionStep.RoomReadFailed
        assertEquals("暂未读到这一层的房间，请重试", failed.message)
        assertEquals("A 座 1 楼", failed.floor!!.title)

        // 返回同一静态楼层列表，不触发新读取。
        assertTrue(f.flow.selectionBack().accepted)
        val backStep = f.flow.state.selection!!.step as PowerSelectionStep.Floors
        assertEquals(PowerFloorOrigin.Static, backStep.origin)
        assertEquals(listOf("A 座 1 楼", "A 座 2 楼"), backStep.floors.map { it.floor.title })
        assertEquals(2, f.gateway.calls.size)

        // 再次进入同一层：新票据；旧票据迟到回包被忽略；重试成功后保留静态楼层供返回。
        assertTrue(f.flow.selectFloor(PowerFixture.floor("A", 1)).accepted)
        val secondTicket = f.gateway.lastTicketId()
        assertNotEquals(firstTicket, secondTicket)
        f.gateway.replyTo(firstTicket, data = roomsData("101" to "A101"))
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.LoadingRooms)
        f.gateway.reply(data = roomsData("102" to "A102"))
        val rooms = f.flow.state.selection!!.step as PowerSelectionStep.Rooms
        assertEquals(listOf("102"), rooms.rooms.map { it.id })
        assertEquals(listOf("A 座 1 楼", "A 座 2 楼"), rooms.floors.map { it.floor.title })
        assertTrue(f.flow.selectionBack().accepted)
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.Floors)
    }

    @Test
    fun buildingWithoutBundledFloorsUsesOfficialRoomDirectoryAndNeverFallsBackToOldPicker() {
        val f = PowerFixture()
        f.authorize()
        f.openBuilding(f.officialBuilding)
        val loading = f.flow.state.selection!!.step as PowerSelectionStep.LoadingRooms
        assertEquals(PowerFloorOrigin.Official, loading.origin)
        assertNull(loading.floor)
        assertEquals(2, f.gateway.calls.size)
        val request = f.gateway.calls(PowerReadKind.Rooms).single().request
        val params = JSONObject(request.params())
        assertEquals("rooms", params.getString("mode"))
        assertEquals("1", params.getString("areaId"))
        assertEquals("12", params.getString("buildId"))
        assertEquals("1", params.getString("compCode"))
        assertFalse(params.has("roomId"))
        assertEquals(PowerRejection.Busy, f.flow.selectFloor(PowerFixture.floor("A", 1)).reason)

        f.gateway.reply(data = roomsData("101" to "A101", "102" to "A102", "201" to "A201", "110" to "B110"))
        val floors = f.flow.state.selection!!.step as PowerSelectionStep.Floors
        assertEquals(PowerFloorOrigin.Official, floors.origin)
        assertEquals(listOf("A 座 1 楼", "A 座 2 楼", "B 座 1 楼"), floors.floors.map { it.floor.title })
        assertEquals(listOf("101", "102"), floors.floors[0].rooms.map { it.id })
        assertEquals(listOf("201"), floors.floors[1].rooms.map { it.id })
        assertEquals(listOf("110"), floors.floors[2].rooms.map { it.id })
        assertEquals(2, f.gateway.calls.size) // 展示楼层不再发第二次 rooms 读

        assertTrue(f.flow.selectFloor(PowerFixture.floor("A", 2)).accepted)
        assertEquals(2, f.gateway.calls.size) // 房间来自整栋回包，不再读取
        val rooms = f.flow.state.selection!!.step as PowerSelectionStep.Rooms
        assertEquals(listOf("201"), rooms.rooms.map { it.id })
        assertTrue(f.flow.chooseRoom("201").accepted)
        assertNull(f.flow.state.selection)
        val saved = JSONObject(f.bindingMap.values.single())
        assertEquals("12", saved.getString("buildId"))
        assertEquals("201", saved.getString("roomId"))
        assertEquals("A201", saved.getString("roomName"))
        assertEquals(1, f.gateway.calls(PowerReadKind.Read).size)
        f.gateway.reply(data = readData("30", TEST_NOON + 500L, "A201"))
        assertEquals(30.0, f.flow.state.ledger!!.last!!.power, 0.0)
        assertTrue(f.flow.state.authorization === PowerAuthorization.Authorized)
    }

    @Test
    fun wholeBuildingRoomsFailureShowsRetryAndBusyCopyWithoutOldPicker() {
        val f = PowerFixture()
        f.authorize()
        f.openBuilding(f.officialBuilding)
        val first = f.gateway.lastTicketId()
        f.gateway.reply(
            data = JSONObject().put("code", "upstream").put("error", "电费服务暂不可用"),
            issue = "电费服务暂不可用",
        )
        val failed = f.flow.state.selection!!.step as PowerSelectionStep.RoomReadFailed
        assertEquals("暂未读到该楼栋的房间，请重试", failed.message)
        assertNull(failed.floor)
        assertEquals(PowerFloorOrigin.Official, failed.origin)

        assertTrue(f.flow.retryRoomsRead().accepted)
        val second = f.gateway.lastTicketId()
        assertNotEquals(first, second)
        f.gateway.reply(
            data = JSONObject().put("code", "busy").put("error", "正在同步其他数据，请稍后"),
            issue = "正在同步其他数据，请稍后",
        )
        val busy = f.flow.state.selection!!.step as PowerSelectionStep.RoomReadFailed
        assertEquals("正在同步，请稍后重试", busy.message)

        assertTrue(f.flow.retryRoomsRead().accepted)
        val third = f.gateway.lastTicketId()
        assertNotEquals(second, third)
        f.gateway.replyTo(first, data = roomsData("101" to "A101")) // 迟到旧回包
        f.gateway.replyTo(second, data = roomsData("101" to "A101")) // 迟到旧回包
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.LoadingRooms)
        f.gateway.reply(data = roomsData("101" to "A101"))
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.Floors)
        assertEquals(3, f.gateway.calls(PowerReadKind.Rooms).size)
        assertTrue(f.gateway.calls(PowerReadKind.Read).isEmpty())
    }

    @Test
    fun roomsLoginRequiredClosesSelectionAndKeepsOfficialBoundary() {
        val f = PowerFixture()
        f.authorize()
        f.openBuilding(f.officialBuilding)
        val message = "请先在「我的」登录学校账号并勾选记住密码，电费才能自动查询"
        f.gateway.reply(data = loginRequiredData(message), issue = message)

        assertNull(f.flow.state.selection)
        val auth = f.flow.state.authorization
        assertTrue(auth is PowerAuthorization.LoginRequired)
        assertEquals(message, (auth as PowerAuthorization.LoginRequired).message)
        assertFalse(f.flow.state.canPick)
        assertEquals(PowerRejection.NotAuthorized, f.flow.openSelection().reason)
        assertEquals(PowerRejection.NoSelection, f.flow.retryRoomsRead().reason)
        assertEquals(2, f.gateway.calls.size) // areas + rooms，无余额/选房回退请求

        // 走现有官方登录后重新检查授权，再重新打开选房（从校区开始）。
        assertTrue(f.flow.checkAuthorization().accepted)
        f.gateway.reply(
            f.gateway.calls.indexOfLast { it.request.kind == PowerReadKind.Areas },
            data = areasData(),
        )
        assertTrue(f.flow.state.authorization === PowerAuthorization.Authorized)
        assertTrue(f.flow.openSelection().accepted)
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.Areas)
    }

    @Test
    fun cancellingOrLeavingRoomsReadIgnoresLateRepliesAndUsesFreshTickets() {
        val f = PowerFixture()
        f.authorize()
        f.openBuilding(f.officialBuilding)
        val first = f.gateway.lastTicketId()

        assertTrue(f.flow.closeSelection().accepted)
        assertNull(f.flow.state.selection)
        f.gateway.replyTo(first, data = roomsData("101" to "A101"))
        assertNull(f.flow.state.selection) // 迟到回包不能重新打开选择器

        // 重新进入，读取中返回上一步：取消在途读取，迟到回包不能推进步骤。
        f.openBuilding(f.officialBuilding)
        val second = f.gateway.lastTicketId()
        assertNotEquals(first, second)
        assertTrue(f.flow.selectionBack().accepted)
        val back = f.flow.state.selection!!.step as PowerSelectionStep.Buildings
        assertEquals("1", back.area.id)
        f.gateway.replyTo(second, data = roomsData("101" to "A101"))
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.Buildings)

        // 再次进入：新票据；旧回包仍然被丢弃。
        assertTrue(f.flow.selectBuilding(f.officialBuilding.id).accepted)
        val third = f.gateway.lastTicketId()
        assertNotEquals(second, third)
        f.gateway.replyTo(second, data = roomsData("101" to "A101"))
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.LoadingRooms)
        f.gateway.replyTo(third, data = roomsData("101" to "A101"))
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.Floors)
        assertEquals(3, f.gateway.calls(PowerReadKind.Rooms).size)
    }

    @Test
    fun expiredRoomReadBecomesRetryableAndLateReplyIsIgnored() {
        val f = PowerFixture()
        f.authorize()
        f.openBuilding(f.officialBuilding)
        val ticket = f.gateway.lastTicketId()
        assertTrue(f.flow.expire(ticket).accepted)
        val failed = f.flow.state.selection!!.step as PowerSelectionStep.RoomReadFailed
        assertEquals("读取房间目录超时，请重试", failed.message)
        f.gateway.replyTo(ticket, data = roomsData("101" to "A101"))
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.RoomReadFailed)

        assertTrue(f.flow.retryRoomsRead().accepted)
        val next = f.gateway.lastTicketId()
        assertNotEquals(ticket, next)
        f.gateway.reply(data = roomsData("101" to "A101"))
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.Floors)
    }

    @Test
    fun staleRoomConfirmationAfterFloorChangeIsRejected() {
        val f = PowerFixture()
        f.authorize()
        f.openBuilding(f.officialBuilding)
        f.gateway.reply(data = roomsData("101" to "A101", "201" to "A201"))
        assertTrue(f.flow.selectFloor(PowerFixture.floor("A", 1)).accepted)
        assertTrue(f.flow.selectionBack().accepted)
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.Floors)
        assertTrue(f.flow.selectFloor(PowerFixture.floor("A", 2)).accepted)

        val rejected = f.flow.chooseRoom("101") // 1 楼房间已不在当前列表
        assertFalse(rejected.accepted)
        assertEquals(PowerRejection.InvalidSelection, rejected.reason)
        assertEquals(0, f.bindingWrites)
        assertTrue(f.gateway.calls(PowerReadKind.Read).isEmpty())
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.Rooms)

        assertTrue(f.flow.chooseRoom("201").accepted)
        assertEquals(1, f.bindingWrites)
        assertEquals("201", JSONObject(f.bindingMap.values.single()).getString("roomId"))
    }

    @Test
    fun duplicateSelectionClicksAreIdempotentAndNeverDoubleDispatch() {
        val f = PowerFixture()
        f.authorize()
        assertTrue(f.flow.openSelection().accepted)
        assertTrue(f.flow.selectArea("1").accepted)
        // 已打开时重复打开保持当前步骤，不重置。
        assertTrue(f.flow.openSelection().accepted)
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.Buildings)
        // 步骤已变化后的旧点击被拒绝。
        assertEquals(PowerRejection.NotAvailable, f.flow.selectArea("2").reason)

        assertTrue(f.flow.selectBuilding(f.officialBuilding.id).accepted)
        assertEquals(PowerRejection.Busy, f.flow.selectBuilding(f.officialBuilding.id).reason)
        assertEquals(1, f.gateway.calls(PowerReadKind.Rooms).size)
        f.gateway.reply(data = roomsData("101" to "A101", "102" to "A102"))
        assertTrue(f.flow.selectFloor(PowerFixture.floor("A", 1)).accepted)
        assertEquals(PowerRejection.NotAvailable, f.flow.selectFloor(PowerFixture.floor("A", 1)).reason)

        // 确认一次；第二次确认被拒；刷新在途时不能再打开选房。
        assertTrue(f.flow.chooseRoom("101").accepted)
        assertEquals(PowerRejection.NoSelection, f.flow.chooseRoom("102").reason)
        assertEquals(PowerRejection.Busy, f.flow.openSelection().reason)
        assertEquals(1, f.bindingWrites)
        assertEquals(1, f.gateway.calls(PowerReadKind.Read).size)
        assertEquals(1, f.gateway.calls(PowerReadKind.Rooms).size)

        f.gateway.reply(data = readData("20", TEST_NOON + 1_000L, "A101"))
        assertTrue(f.flow.openSelection().accepted) // 刷新结束后可再次选房
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.Areas)
    }

    @Test
    fun failedPreferenceSaveKeepsPickerAndReportsWithoutRefresh() {
        val f = PowerFixture()
        f.authorize()
        f.openBuilding(f.bundledBuilding)
        assertTrue(f.flow.selectFloor(PowerFixture.floor("A", 1)).accepted)

        f.failBindingWrites = true
        val rejected = f.flow.chooseRoom("101")
        assertFalse(rejected.accepted)
        assertEquals(PowerRejection.SaveFailed, rejected.reason)
        val selection = f.flow.state.selection!!
        assertTrue(selection.step is PowerSelectionStep.Rooms)
        assertEquals("无法保存宿舍，请重试", selection.issue)
        assertNull(f.flow.state.binding)
        assertNull(f.flow.state.roomLabel)
        assertTrue(f.gateway.calls(PowerReadKind.Read).isEmpty())
        assertEquals(1, f.bindingWrites)

        f.failBindingWrites = false
        assertTrue(f.flow.chooseRoom("101").accepted)
        assertNull(f.flow.state.selection)
        assertEquals(2, f.bindingWrites)
        assertEquals(1, f.gateway.calls(PowerReadKind.Read).size)
        assertEquals("甲校区 · 甲1楼 · A101", f.flow.state.roomLabel)
    }

    @Test
    fun selectionAndRefreshRequireOfficialAuthorizationNotLocalCache() {
        val f = PowerFixture()
        val binding = f.bindingOf(f.bundledBuilding, DormRoom("101", "A101"))
        f.seedBinding(binding)
        f.seedReading(binding, "45", 1_000L)
        f.flow.start()
        f.gateway.reply(0, data = loginRequiredData("请先在「我的」登录学校账号"), issue = "请先在「我的」登录学校账号")
        assertTrue(f.flow.state.authorization is PowerAuthorization.LoginRequired)
        assertEquals(PowerRejection.NotAuthorized, f.flow.openSelection().reason)
        assertEquals(PowerRejection.NotAuthorized, f.flow.refresh().reason)
        assertEquals(1, f.gateway.calls.size)
        assertEquals(45.0, f.flow.state.ledger!!.last!!.power, 0.0) // 缓存仅展示，不是授权
        assertEquals(0, f.meterWrites)
        // 缓存读数可只读查看详情，但刷新/选房仍被拒绝（展示不等于授权）。
        assertTrue(f.flow.openDetails().accepted)
        assertTrue(f.flow.back())
        assertFalse(f.flow.state.details)

        assertTrue(f.flow.checkAuthorization().accepted)
        f.gateway.reply(f.gateway.calls.indexOfLast { it.request.kind == PowerReadKind.Areas }, data = areasData())
        assertTrue(f.flow.openSelection().accepted)
        assertEquals(0, f.meterWrites)
        assertTrue(f.flow.state.selection!!.step is PowerSelectionStep.Areas)
    }

    @Test
    fun backConsumesPickerThenDetailsBeforeLeavingThePage() {
        val f = PowerFixture()
        f.seedBinding(f.bindingOf(f.bundledBuilding, DormRoom("101", "A101")))
        f.seedReading(f.bindingOf(f.bundledBuilding, DormRoom("101", "A101")), "45", 1_000L)
        f.authorize()
        assertTrue(f.flow.openDetails().accepted)
        assertTrue(f.flow.state.details)
        assertTrue(f.flow.back())
        assertFalse(f.flow.state.details)
        assertFalse(f.flow.back()) // 无选择器/详情时交给宿主结束页面

        assertTrue(f.flow.openSelection().accepted)
        assertTrue(f.flow.back())
        assertNull(f.flow.state.selection) // 在 Areas 返回直接关闭选择器
        assertFalse(f.flow.back())
    }
}
