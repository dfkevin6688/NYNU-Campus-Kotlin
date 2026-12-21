package cn.nynu.campusdemo.feature.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CampusContinuousRouteTest {
    private val outdoor = NavRoute(
        NavRouteStatus.OK,
        points = floatArrayOf(0f, 0f, 10f, 0f, 20f, 0f),
        lengthM = 20f,
    )

    @Test fun entranceRegistryKeepsEmergencyCandidatesUnverifiedAndRejectsThemAsDailyEndpoint() {
        val emergency = MapBuildingEntrance("emg-1", 5573, "紧急出口", 0f, 0f,
            kind = MapEntranceKind.EMERGENCY_CANDIDATE, openStatus = "open", verification = MapEntranceVerification.UNVERIFIED)
        assertFalse(emergency.usableAsDailyEndpoint)
        // 即使被误标为 CONFIRMED_DAILY，没有现场核验也不能用作日常端点
        val fakeConfirmed = emergency.copy(kind = MapEntranceKind.CONFIRMED_DAILY, openStatus = "open")
        assertFalse(fakeConfirmed.usableAsDailyEndpoint)
        val daily = MapBuildingEntrance("daily-1", 5573, "正门", 0f, 0f,
            kind = MapEntranceKind.CONFIRMED_DAILY, openStatus = "open", verification = MapEntranceVerification.FIELD_CONFIRMED)
        assertTrue(daily.usableAsDailyEndpoint)
        val reg = EntranceRegistry(listOf(emergency, daily), listOf(emergency))
        assertEquals(listOf("daily-1"), reg.dailyEntrancesFor(5573).map { it.id })
        assertEquals(emptyList<String>(), reg.dailyEntrancesFor(5571).map { it.id })
    }

    @Test fun parsesEntranceWhitelistJsonAndDropsBadCoordinates() {
        val reg = EntranceParser.parse(
            """{"schema":1,"confirmed":[],"emergencyCandidates":[
                {"id":"emg-1","buildingId":5573,"name":"候选","x":1.5,"y":2.5,"kind":"EMERGENCY_CANDIDATE","openStatus":"unverified","verification":"UNVERIFIED"},
                {"id":"bad","buildingId":5573,"name":"坏","x":null,"y":2.5}
            ]}"""
        )
        assertTrue(reg.confirmed.isEmpty())
        assertEquals(1, reg.emergencyCandidates.size)
        assertFalse(reg.emergencyCandidates[0].usableAsDailyEndpoint)
    }

    @Test fun unverifiedEntranceKeepsOutdoorOnlyRouteAndNeverClaimsArrivalIndoors() {
        val r = ContinuousRoutePlanner.build(outdoor, entrance = null, indoorRoute = null, targetRoomLabel = "张衡教学楼 520")
        assertEquals(ContinuousRouteStatus.OUTDOOR_ONLY, r.status)
        assertFalse(r.complete)
        assertEquals(ContinuousSegmentKind.OUTDOOR_WALK, r.segments[0].kind)
        assertEquals(ContinuousSegmentKind.ENTRANCE_TRANSITION, r.segments[1].kind)
        assertFalse(r.segments[1].verified)
        assertTrue(r.notices.any { "入口尚未核实" in it })
        assertTrue(r.notices.any { "已找到目标教室" in it && "520" in it })
        // emergency 候选即使传入也不能升级为已确认入口
        val emg = MapBuildingEntrance("e", 5573, "紧急", 0f, 0f, kind = MapEntranceKind.EMERGENCY_CANDIDATE)
        assertEquals(ContinuousRouteStatus.OUTDOOR_ONLY, ContinuousRoutePlanner.build(outdoor, emg).status)
    }

    @Test fun indoorPreviewIsKeptSeparateWhenEntranceUnverifiedAndCompleteOnlyWhenConfirmed() {
        val floors = mapOf(0 to testFloor(0, listOf(
            testRoom(1, "0:a", "classroom", 0f, 2f, 3f, 5f, "101"),
            testRoom(2, "0:c", "corridor", 0f, 0f, 10f, 2f, "走廊"),
            testRoom(7, "0:b0", "classroom", 6f, 2f, 9f, 5f, "102"),
        )))
        val indoor = IndoorRouter.route(floors, "0:a", "0:b0")
        val preview = ContinuousRoutePlanner.build(outdoor, null, indoor)
        assertEquals(ContinuousRouteStatus.INDOOR_PREVIEW, preview.status)
        assertFalse(preview.complete)
        assertTrue(preview.segments.any { it.kind == ContinuousSegmentKind.INDOOR_SAME_FLOOR })
        assertTrue(preview.notices.any { "手动确认" in it })
        // 已确认入口 + 室内可达：仅在该条件下允许标记为完整分段（仍保留原型提示）
        val confirmed = MapBuildingEntrance("d", 5573, "正门", 0f, 0f,
            kind = MapEntranceKind.CONFIRMED_DAILY, openStatus = "open", verification = MapEntranceVerification.FIELD_CONFIRMED)
        val floors2 = mapOf(0 to testFloor(0, listOf(
            testRoom(1, "0:a", "classroom", 0f, 2f, 3f, 5f, "101"),
            testRoom(2, "0:c", "corridor", 0f, 0f, 10f, 2f, "走廊"),
            testRoom(3, "0:b", "classroom", 6f, 2f, 9f, 5f, "102"),
        )))
        val indoor2 = IndoorRouter.route(floors2, "0:a", "0:b")
        assertTrue(indoor2.ok)
        val full = ContinuousRoutePlanner.build(outdoor, confirmed, indoor2, "101→102")
        assertEquals(ContinuousRouteStatus.COMPLETE, full.status)
        assertTrue(full.complete)
        assertTrue(full.segments.any { it.kind == ContinuousSegmentKind.ENTRANCE_TRANSITION && it.verified })
        assertTrue(full.notices.any { "未现场核验" in it })
    }

    @Test fun unreachableOutdoorRouteIsReportedWithoutFabricatingSegments() {
        val bad = NavRoute(NavRouteStatus.UNREACHABLE, reason = NavUnreachableReason.NOT_CONNECTED)
        val r = ContinuousRoutePlanner.build(bad, null)
        assertEquals(ContinuousRouteStatus.UNREACHABLE, r.status)
        assertTrue(r.segments.isEmpty())
        assertTrue(r.notices.any { "暂无已连通" in it })
    }

    private fun testShape(x0: Float, y0: Float, x1: Float, y1: Float): MapShape {
        val ring = floatArrayOf(x0, y0, x1, y0, x1, y1, x0, y1)
        return MapShape(listOf(MapPolygon.of(listOf(ring))), MapBounds(x0, y0, x1, y1))
    }

    private fun testRoom(id: Int, key: String, cat: String, x0: Float, y0: Float, x1: Float, y1: Float, name: String) =
        IndoorRoom(id, name, cat, testShape(x0, y0, x1, y1), key = key)

    private fun testFloor(level: Int, rooms: List<IndoorRoom>): IndoorFloor {
        var b = MapBounds.EMPTY
        for (r in rooms) b = b.union(r.shape.bounds)
        return IndoorFloor(level, "${level + 1}楼", rooms, emptyList(), b)
    }
}
