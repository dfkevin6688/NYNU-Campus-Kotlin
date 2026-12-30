package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.testing.TEST_NOON
import cn.nynu.campusdemo.testing.areasData
import cn.nynu.campusdemo.testing.roomsData
import cn.nynu.campusdemo.testing.readData
import cn.nynu.campusdemo.testing.loginRequiredData
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 官方回包校验/分层的纯合成测试：只有合法官方结果才授权/成功；畸形、空、错误码不算成功。 */
class PowerOfficialReplyTest {
    @Test
    fun authorizationRequiresValidNonEmptyOfficialAreasReply() {
        assertEquals(PowerAuthorization.Authorized, PowerOfficialReply.authorize(PowerReadReply(areasData())))
        assertEquals(
            PowerAuthorization.Unavailable(PowerNativeCopy.AUTH_UNAVAILABLE),
            PowerOfficialReply.authorize(PowerReadReply(null)),
        )
        // 空校区、全非法校区、畸形 JSON 均不授权。
        val empty = JSONObject().put("areas", JSONArray()).put("buildings", JSONArray())
        assertEquals(PowerAuthorization.Unavailable(PowerNativeCopy.AUTH_FORMAT), PowerOfficialReply.authorize(PowerReadReply(empty)))
        val badArea = JSONObject()
            .put("areas", JSONArray().put(JSONObject().put("id", "bad").put("name", "甲校区")))
            .put("buildings", JSONArray())
        assertTrue(PowerOfficialReply.authorize(PowerReadReply(badArea)) is PowerAuthorization.Unavailable)
        // 与旧选房器一致：混入畸形/重复行时忽略坏行，只要官方仍给出至少一个可用校区就确认授权。
        val duplicateArea = JSONObject()
            .put(
                "areas",
                JSONArray()
                    .put(JSONObject().put("id", "1").put("name", "甲校区"))
                    .put(JSONObject().put("id", "1").put("name", "乙校区")),
            )
            .put("buildings", JSONArray())
        assertEquals(PowerAuthorization.Authorized, PowerOfficialReply.authorize(PowerReadReply(duplicateArea)))
        val orphanBuilding = JSONObject()
            .put("areas", JSONArray().put(JSONObject().put("id", "1").put("name", "甲校区")))
            .put(
                "buildings",
                JSONArray().put(JSONObject().put("areaId", "9").put("buildId", "10").put("title", "甲1楼")),
            )
        assertEquals(PowerAuthorization.Authorized, PowerOfficialReply.authorize(PowerReadReply(orphanBuilding)))
        val malformed = JSONObject().put("areas", "oops").put("buildings", JSONArray())
        assertTrue(PowerOfficialReply.authorize(PowerReadReply(malformed)) is PowerAuthorization.Unavailable)

        // 登录/续登失败 → LoginRequired（官方边界），其余错误 → Unavailable；两者都不授权。
        val login = PowerOfficialReply.authorize(
            PowerReadReply(loginRequiredData("请先在「我的」登录学校账号"), issue = "请先在「我的」登录学校账号"),
        )
        assertTrue(login is PowerAuthorization.LoginRequired)
        assertEquals("请先在「我的」登录学校账号", (login as PowerAuthorization.LoginRequired).message)
        val flagged = PowerOfficialReply.authorize(
            PowerReadReply(null, "自动登录未完成，请手动登录学校账号后重试", authRequired = true),
        )
        assertTrue(flagged is PowerAuthorization.LoginRequired)
        assertEquals(
            PowerAuthorization.Unavailable(PowerNativeCopy.BUSY),
            PowerOfficialReply.authorize(
                PowerReadReply(JSONObject().put("code", "busy").put("error", "正在同步其他数据，请稍后"), issue = "正在同步其他数据，请稍后"),
            ),
        )
        val timeout = PowerOfficialReply.authorize(PowerReadReply(null, "电费查询超时，请稍后重试"))
        assertEquals(PowerAuthorization.Unavailable("电费查询超时，请稍后重试"), timeout)
    }

    @Test
    fun officialRoomsAreValidatedAndGroupedLocallyWithoutInventingRooms() {
        val building = DormBuilding(DormArea("1", "甲校区"), "12", "甲3楼", "1")
        val groups = requireNotNull(
            PowerOfficialRooms.fromBuilding(
                building,
                roomsData("101" to "A101", "101" to "A101-dup", "102" to "A102", "201" to "A201", "110" to "B110", "bad" to "A999"),
            ),
        )
        assertEquals(listOf("A 座 1 楼", "A 座 2 楼", "B 座 1 楼"), groups.map { it.floor.title })
        assertEquals(listOf("101", "102"), groups[0].rooms.map { it.id })
        assertEquals("A101", groups[0].rooms[0].name) // 同 ID 先到为准，不生成重复房间
        assertEquals(listOf("201"), groups[1].rooms.map { it.id })
        assertEquals(listOf("110"), groups[2].rooms.map { it.id })

        assertNull(PowerOfficialRooms.fromBuilding(building, JSONObject()))
        assertNull(PowerOfficialRooms.fromBuilding(building, roomsData("bad-id" to "A101")))
        assertNull(PowerOfficialRooms.fromBuilding(building, JSONObject().put("rooms", "oops")))
        val floorRooms = requireNotNull(
            PowerOfficialRooms.fromFloor(building, DormFloor("A", 1), roomsData("101" to "A101", "201" to "A201", "110" to "B110")),
        )
        assertEquals(listOf("101"), floorRooms.rooms.map { it.id })
        assertNull(PowerOfficialRooms.fromFloor(building, DormFloor("A", 3), roomsData("101" to "A101")))
    }

    @Test
    fun officialReadRepliesAreValidatedAndErrorsKeepExistingCopy() {
        val accepted = PowerOfficialReply.read(
            PowerReadKind.Read,
            PowerReadReply(readData("45", TEST_NOON, "A101")),
        )
        assertTrue(accepted is PowerReadOutcome.Accepted)
        assertEquals("45", (accepted as PowerReadOutcome.Accepted).data.getString("power"))

        val malformed = PowerOfficialReply.read(
            PowerReadKind.Read,
            PowerReadReply(JSONObject().put("power", "bad").put("at", 5L)),
        )
        assertTrue(malformed is PowerReadOutcome.Failed)
        assertFalse((malformed as PowerReadOutcome.Failed).authRequired)

        val login = PowerOfficialReply.read(
            PowerReadKind.Read,
            PowerReadReply(loginRequiredData("请登录"), issue = "请登录"),
        )
        assertTrue(login is PowerReadOutcome.Failed)
        assertEquals("login_required", (login as PowerReadOutcome.Failed).code)
        assertTrue(login.authRequired)
        assertEquals("请登录", login.message)

        val flagged = PowerOfficialReply.read(
            PowerReadKind.Rooms,
            PowerReadReply(null, "自动登录未完成，请手动登录学校账号后重试", authRequired = true),
        )
        assertTrue(flagged is PowerReadOutcome.Failed)
        assertTrue((flagged as PowerReadOutcome.Failed).authRequired)
        assertEquals("login_required", flagged.code)

        val rooms = PowerOfficialReply.read(PowerReadKind.Rooms, PowerReadReply(roomsData("101" to "A101")))
        assertTrue(rooms is PowerReadOutcome.Accepted)
        assertTrue(
            PowerOfficialReply.read(PowerReadKind.Rooms, PowerReadReply(JSONObject().put("rooms", "oops"))) is PowerReadOutcome.Failed,
        )
        val timeout = PowerOfficialReply.read(PowerReadKind.Rooms, PowerReadReply(null, "电费查询超时，请稍后重试"))
        assertTrue(timeout is PowerReadOutcome.Failed)

        // 既有错误文案保持。
        assertEquals("正在同步，请稍后重试", PowerNativeCopy.readFailure("busy", true))
        assertEquals("22:40–02:30 不可用", PowerNativeCopy.readFailure("settling", false))
        assertEquals("找不到房间，请重新选择宿舍", PowerNativeCopy.readFailure("room_missing", true))
        assertEquals("刷新失败，已保留上次读数", PowerNativeCopy.readFailure("upstream", true))
        assertEquals("查询失败，请稍后重试", PowerNativeCopy.readFailure("upstream", false))
        assertEquals("暂未读到这一层的房间，请重试", PowerNativeCopy.roomsFailure("upstream", true))
        assertEquals("暂未读到该楼栋的房间，请重试", PowerNativeCopy.roomsFailure("upstream", false))
        assertEquals("正在同步，请稍后重试", PowerNativeCopy.roomsFailure("busy", false))
        assertNotNull(PowerNativeCopy.sanitize("  ", "回退"))
        assertEquals("回退", PowerNativeCopy.sanitize("  ", "回退"))
        assertEquals("a" + "b".repeat(139), PowerNativeCopy.sanitize("a" + "b".repeat(200), "回退"))
    }
}
