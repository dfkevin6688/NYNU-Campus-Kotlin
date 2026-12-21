package cn.nynu.campusdemo.feature.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4.12 室内外逐段导航：隔离的合成场景验证（合成入口/室内路线只存在于本测试，不进入真实地图、正式入口白名单或 APK 资源）。
 * 覆盖：已确认入口 + 室内路线的逐段手动确认、乱序确认拒绝、入口未确认/关闭/楼层不一致降级、
 * 目标变更与入口失效降级、以及分段连续路线模型。
 */
class CampusStagedRouteTest {
    private fun rectShape(x0: Float, y0: Float, x1: Float, y1: Float): MapShape {
        val ring = floatArrayOf(x0, y0, x1, y0, x1, y1, x0, y1)
        return MapShape(listOf(MapPolygon(listOf(ring), MapBounds(x0, y0, x1, y1))), MapBounds(x0, y0, x1, y1))
    }

    private fun syntheticBuilding(pkg: Int = 9901, name: String = "合成测试楼"): MapBuildingInfo =
        MapBuildingInfo(
            id = pkg, name = name, aliases = emptyList(), zone = "central", indoorFile = "synthetic-test-only.json",
            floors = listOf(MapFloorInfo(0, "1楼"), MapFloorInfo(1, "2楼")), centerX = 9f, centerY = -5f,
        )

    private fun syntheticFloor(level: Int, label: String, roomName: String): IndoorFloor {
        val y = if (level == 0) 0f else 12f
        val rooms = listOf(
            IndoorRoom(id = level * 10 + 1, name = roomName, category = "classroom", shape = rectShape(0f, y, 6f, y + 4f), key = "r:9901:$level:room"),
            IndoorRoom(id = level * 10 + 2, name = "楼梯", category = "stairs", shape = rectShape(9f, y, 11f, y + 2f), key = "r:9901:$level:stairs"),
            IndoorRoom(id = level * 10 + 3, name = "走廊", category = "corridor", shape = rectShape(0f, y + 4f, 20f, y + 6f), key = "r:9901:$level:corridor"),
        )
        return IndoorFloor(level, label, rooms, emptyList(), MapBounds(0f, y, 20f, y + 6f))
    }

    private fun syntheticIndoorRoute(startLevel: Int = 0, endLevel: Int = 1): IndoorRoute = IndoorRoute(
        status = IndoorRouteStatus.OK,
        totalLengthM = 26f,
        segments = mapOf(startLevel to floatArrayOf(3f, 2f, 10f, 2f), endLevel to floatArrayOf(10f, 14f, 3f, 14f)),
        steps = listOf("$startLevel 楼·${if (startLevel == 0) "101" else "201"} 出发", "楼梯 1F→2F", "到达 $endLevel 楼·${if (endLevel == 1) "201" else "101"}"),
        startLevel = startLevel,
        endLevel = endLevel,
        visitedLevels = listOf(startLevel, endLevel),
        startLabel = "${startLevel + 1}楼·${if (startLevel == 0) "101" else "201"}",
        endLabel = "${endLevel + 1}楼·${if (endLevel == 1) "201" else "101"}",
        doorCandidatesUsed = 2,
        evidence = setOf(IndoorEvidence.SHARED_BOUNDARY_DOOR, IndoorEvidence.STAIRS_ALIGNED),
    )

    private fun syntheticEntrance(
        level: Int = 0, verification: MapEntranceVerification = MapEntranceVerification.FIELD_CONFIRMED,
        kind: MapEntranceKind = MapEntranceKind.CONFIRMED_DAILY, openStatus: String = "open",
        indoorNodeKey: String = "r:9901:0:room",
    ): MapBuildingEntrance = MapBuildingEntrance(
        id = "synthetic-ent-1", buildingId = 9901, name = "合成南门", x = 9f, y = -5f, level = level,
        indoorNodeKey = indoorNodeKey, kind = kind, openStatus = openStatus, source = "synthetic_unit_test_only",
        verification = verification,
    )

    @Test fun confirmedEntranceAndIndoorRouteEnableManualStageConfirmationsOnly() {
        val info = syntheticBuilding()
        val entrance = syntheticEntrance()
        val route = syntheticIndoorRoute()
        assertTrue(entrance.usableAsDailyEndpoint)
        val plan = StagedNavigationPlanner.buildPlan(info, entrance, route, "合成测试楼 201", "r:9901:1:room", "r:9901:0:room")
        assertNotNull(plan)
        assertTrue(plan!!.ready)
        assertEquals(0, plan.entranceFloor)
        assertEquals(1, plan.targetFloor)
        assertEquals("1楼", plan.entranceFloorLabel)
        assertEquals("2楼", plan.targetFloorLabel)
        assertEquals("合成测试楼 201", plan.roomLabel)
        assertTrue(plan.verticalHint.contains("楼梯"))

        // 初始阶段：未开始导航 → 未开始；有就绪计划开始导航 → 室外阶段（不会自动进楼/自动到层/自动到房间）
        assertEquals(StagedNavStage.IDLE, StagedNavigationPlanner.initialStage(false, plan))
        assertEquals(StagedNavStage.OUTDOOR, StagedNavigationPlanner.initialStage(true, plan))
        assertEquals(StagedNavStage.IDLE, StagedNavigationPlanner.initialStage(true, null))

        // 入口附近提示（仅提示，不自动切换阶段）：远/剩余远/精度放宽
        assertFalse(StagedNavigationPlanner.shouldPromptEntrance(StagedNavStage.OUTDOOR, plan, 120f, 10f, 20f))
        assertFalse(StagedNavigationPlanner.shouldPromptEntrance(StagedNavStage.OUTDOOR, plan, 20f, 10f, 300f))
        assertTrue(StagedNavigationPlanner.shouldPromptEntrance(StagedNavStage.OUTDOOR, plan, 20f, 10f, 30f))
        assertTrue(StagedNavigationPlanner.shouldPromptEntrance(StagedNavStage.OUTDOOR, plan, 25f + 15f, 30f, 10f))
        assertFalse(StagedNavigationPlanner.shouldPromptEntrance(StagedNavStage.OUTDOOR, plan, null, 10f, 10f))
        assertFalse(StagedNavigationPlanner.shouldPromptEntrance(StagedNavStage.INDOOR_VERTICAL, plan, 5f, 5f, 5f))

        // 乱序确认一律拒绝
        assertFalse(StagedNavigationPlanner.confirmEntered(StagedNavStage.IDLE, plan).accepted)
        assertFalse(StagedNavigationPlanner.confirmReachedFloor(StagedNavStage.OUTDOOR, plan).accepted)
        assertFalse(StagedNavigationPlanner.confirmArrivedRoom(StagedNavStage.INDOOR_VERTICAL, plan).accepted)

        // 室外 → 用户确认已进入建筑 → 入口楼层 + 楼梯/电梯引导
        val entered = StagedNavigationPlanner.confirmEntered(StagedNavStage.OUTDOOR, plan)
        assertTrue(entered.accepted)
        assertEquals(StagedNavStage.INDOOR_VERTICAL, entered.stage)
        assertEquals(0, entered.focusFloor)
        assertTrue(entered.notice.contains("已确认进入合成测试楼") && entered.notice.contains("1楼") && entered.notice.contains("楼梯"))
        // 同一阶段再次确认 → 拒绝
        assertFalse(StagedNavigationPlanner.confirmEntered(entered.stage, plan).accepted)

        // 用户确认到达目标楼层 → 显示目标层室内路线
        val atFloor = StagedNavigationPlanner.confirmReachedFloor(entered.stage, plan)
        assertTrue(atFloor.accepted)
        assertEquals(StagedNavStage.INDOOR_ROOM, atFloor.stage)
        assertEquals(1, atFloor.focusFloor)
        assertTrue(atFloor.notice.contains("已确认到达2楼") && atFloor.notice.contains("合成测试楼 201"))

        // 用户确认到达房间 → 完成
        val done = StagedNavigationPlanner.confirmArrivedRoom(atFloor.stage, plan)
        assertTrue(done.accepted)
        assertEquals(StagedNavStage.DONE, done.stage)
        assertTrue(done.notice.contains("已确认到达") && done.notice.contains("合成测试楼 201"))
        assertNull(done.focusFloor)
        assertFalse(StagedNavigationPlanner.confirmArrivedRoom(done.stage, plan).accepted)
    }

    @Test fun unconfirmedClosedOrInconsistentEntranceNeverEnablesStagedIndoorFlow() {
        val info = syntheticBuilding()
        val route = syntheticIndoorRoute()

        // 未核实入口：不 ready，提示保持室外局部路线
        val unverified = StagedNavigationPlanner.buildPlan(info, syntheticEntrance(verification = MapEntranceVerification.UNVERIFIED), route, "合成测试楼 201", "r:9901:1:room")
        assertNotNull(unverified)
        assertFalse(unverified!!.ready)
        assertTrue(unverified.notices.joinToString().contains("尚未现场核实"))
        assertTrue(unverified.entrance == null)
        assertFalse(StagedNavigationPlanner.shouldPromptEntrance(StagedNavStage.OUTDOOR, unverified, 1f, 5f, 1f))
        val reject = StagedNavigationPlanner.confirmEntered(StagedNavStage.OUTDOOR, unverified)
        assertFalse(reject.accepted)
        assertEquals(StagedNavStage.OUTDOOR, reject.stage)
        assertNull(reject.focusFloor)

        // 无入口 / 临时关闭 / 未确认开放 → 不可作为日常端点
        assertFalse(StagedNavigationPlanner.buildPlan(info, null, route, "201", "k")!!.ready)
        val closed = syntheticEntrance(kind = MapEntranceKind.TEMPORARILY_CLOSED, openStatus = "closed")
        assertFalse(closed.usableAsDailyEndpoint)
        assertFalse(StagedNavigationPlanner.buildPlan(info, closed, route, "201", "k")!!.ready)
        val closedOpenField = syntheticEntrance(openStatus = "unverified")
        assertFalse(StagedNavigationPlanner.buildPlan(info, closedOpenField, route, "201", "k")!!.ready)

        // 入口已确认但室内路线不可用
        val noIndoor = StagedNavigationPlanner.buildPlan(info, syntheticEntrance(), null, "201", "k")!!
        assertFalse(noIndoor.ready)
        assertTrue(noIndoor.notices.joinToString().contains("室内通行路线不可用"))
        assertFalse(StagedNavigationPlanner.confirmEntered(StagedNavStage.OUTDOOR, noIndoor).accepted)
        val unreachableRoute = syntheticIndoorRoute().copy(status = IndoorRouteStatus.UNREACHABLE, reason = "不可达")
        assertFalse(StagedNavigationPlanner.buildPlan(info, syntheticEntrance(), unreachableRoute, "201", "k")!!.ready)

        // 入口楼层与室内路线起点楼层不一致 / 连接点不一致 → 不自动衔接
        val mismatch = StagedNavigationPlanner.buildPlan(info, syntheticEntrance(), syntheticIndoorRoute(startLevel = 1, endLevel = 0), "201", "k")!!
        assertFalse(mismatch.ready)
        assertTrue(mismatch.notices.joinToString().contains("不一致"))
        val nodeMismatch = StagedNavigationPlanner.buildPlan(info, syntheticEntrance(), route, "201", "k", indoorStartKey = "r:9901:0:other")!!
        assertFalse(nodeMismatch.ready)

        // 信息缺失（无目标楼栋）→ 无计划；非 ready 计划在降级时退回室外并给出原因
        assertNull(StagedNavigationPlanner.buildPlan(null, syntheticEntrance(), route, "201", "k"))
        val (degraded, notice) = StagedNavigationPlanner.degrade(StagedNavStage.INDOOR_ROOM, noIndoor, "入口已关闭")
        assertEquals(StagedNavStage.OUTDOOR, degraded)
        assertTrue(notice != null && notice.contains("已退回室外步行模式"))
        val (stay, noNotice) = StagedNavigationPlanner.degrade(StagedNavStage.OUTDOOR, noIndoor, "入口已关闭")
        assertEquals(StagedNavStage.OUTDOOR, stay)
        assertNull(noNotice)
        val readyPlan = StagedNavigationPlanner.buildPlan(info, syntheticEntrance(), route, "201", "k")!!
        assertEquals(StagedNavStage.INDOOR_VERTICAL to null, StagedNavigationPlanner.degrade(StagedNavStage.INDOOR_VERTICAL, readyPlan, "x"))
        // 室内阶段/已完成阶段在入口失效后都退回室外（重新确认），不假装仍在室内或已到达
        assertEquals(StagedNavStage.OUTDOOR, StagedNavigationPlanner.degrade(StagedNavStage.DONE, noIndoor, "x").first)
    }

    @Test fun targetChangeResetsStageAndContinuousRouteModelKeepsSegmentsSeparate() {
        val info = syntheticBuilding()
        val a = StagedNavigationPlanner.buildPlan(info, syntheticEntrance(), syntheticIndoorRoute(), "合成测试楼 201", "r:9901:1:room")!!
        val b = StagedNavigationPlanner.buildPlan(info, syntheticEntrance(), syntheticIndoorRoute(), "合成测试楼 101", "r:9901:0:room")!!
        // 目标变更（房号/键不同）→ 计划不同；重新规划后阶段回到初始（由 VM 的 recomputeNavRoute 统一重置为 IDLE/OUTDOOR）
        assertTrue(a.targetRoomKey != b.targetRoomKey)
        assertEquals(StagedNavStage.OUTDOOR, StagedNavigationPlanner.initialStage(true, b))
        // 入口关闭后新计划不 ready → 阶段保持未开始（仅室外局部路线，不假装在室内）
        val closedPlan = StagedNavigationPlanner.buildPlan(info, syntheticEntrance(openStatus = "closed"), syntheticIndoorRoute(), "合成测试楼 201", "k")!!
        assertEquals(StagedNavStage.IDLE, StagedNavigationPlanner.initialStage(true, closedPlan))

        // P4.7 连续路线模型：已确认入口 + 室内路线 → COMPLETE，分段类型区分；未确认入口保持 OUTDOOR_ONLY/INDOOR_PREVIEW
        val outdoor = NavRoute(NavRouteStatus.OK, floatArrayOf(0f, 0f, 0f, -20f), 20f)
        val complete = ContinuousRoutePlanner.build(outdoor, syntheticEntrance(), syntheticIndoorRoute(), "合成测试楼 201")
        assertEquals(ContinuousRouteStatus.COMPLETE, complete.status)
        assertTrue(complete.complete)
        assertTrue(complete.segments.any { it.kind == ContinuousSegmentKind.OUTDOOR_WALK })
        assertTrue(complete.segments.any { it.kind == ContinuousSegmentKind.ENTRANCE_TRANSITION && it.verified })
        assertTrue(complete.segments.any { it.kind == ContinuousSegmentKind.ROOM_FINAL })
        assertTrue(complete.notices.joinToString().contains("原型"))
        val preview = ContinuousRoutePlanner.build(outdoor, syntheticEntrance(verification = MapEntranceVerification.UNVERIFIED), syntheticIndoorRoute(), "合成测试楼 201")
        assertEquals(ContinuousRouteStatus.INDOOR_PREVIEW, preview.status)
        assertFalse(preview.complete)
        val outdoorOnly = ContinuousRoutePlanner.build(outdoor, syntheticEntrance(verification = MapEntranceVerification.UNVERIFIED), null, "合成测试楼 201")
        assertEquals(ContinuousRouteStatus.OUTDOOR_ONLY, outdoorOnly.status)
        assertTrue(outdoorOnly.notices.joinToString().contains("入口尚未核实"))
        assertEquals(ContinuousRouteStatus.UNREACHABLE, ContinuousRoutePlanner.build(null, syntheticEntrance(), syntheticIndoorRoute(), "x").status)
    }
}
