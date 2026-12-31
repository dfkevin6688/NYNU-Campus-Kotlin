package cn.nynu.campusdemo.feature.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Shared navigation planning/mapping tests: initial planning and off-route replanning use the same
 * endpoint plan, and a single state update keeps route, candidates, entrance state, continuous
 * route and progress consistent while navigation stays active.
 */
class CampusNavigationReplanTest {
    private fun node(x: Float, y: Float, turn: Int = 1) = "[$x,$y,$turn]"
    private fun edge(u: Int, v: Int, road: Int, lenMm: Int, highway: String, name: String, pts: String) =
        "[$u,$v,$road,$lenMm,0,\"$highway\",\"$name\",$pts]"
    private fun flat(vararg p: Float): String = p.joinToString(",", "[", "]")

    /**
     * 楼栋锚点在 (0,0)：东侧最近路 road100 距楼 10m，西侧路 road200 距楼 20m，两路经 y=±200 的横路连通
     * （横路距楼 200m，不进入 120m 候选范围）。东起点 (200,0) 在 road100 上：最近候选约 190m、
     * 西侧候选约 620m；西起点 (-200,0) 在 road200 上：最近候选约 610m、西侧候选约 180m。
     */
    private fun networkJson(): String {
        val nodes = listOf(
            node(10f, -200f),   // 0 东侧路南端
            node(10f, 200f),    // 1 东侧路北端
            node(-20f, -200f),  // 2 西侧路南端
            node(-20f, 200f),   // 3 西侧路北端
            node(200f, 0f),     // 4 东起点
            node(10f, 0f),      // 5 东侧路中点（最近候选投影）
            node(-200f, 0f),    // 6 西起点
            node(-20f, 0f),     // 7 西侧路中点（次近候选投影）
        ).joinToString(",", "[", "]")
        val edges = listOf(
            edge(0, 5, 100, 200000, "path", "东侧路", flat(10f, -200f, 10f, 0f)),
            edge(5, 1, 100, 200000, "path", "东侧路", flat(10f, 0f, 10f, 200f)),
            edge(4, 5, 100, 190000, "service", "东侧路", flat(200f, 0f, 10f, 0f)),
            edge(2, 7, 200, 200000, "path", "西侧路", flat(-20f, -200f, -20f, 0f)),
            edge(7, 3, 200, 200000, "path", "西侧路", flat(-20f, 0f, -20f, 200f)),
            edge(6, 7, 200, 180000, "service", "西侧路", flat(-200f, 0f, -20f, 0f)),
            edge(0, 2, 300, 30000, "path", "南横路", flat(10f, -200f, -20f, -200f)),
            edge(1, 3, 300, 30000, "path", "北横路", flat(10f, 200f, -20f, 200f)),
        ).joinToString(",")
        return """{"schema":1,"version":"replan-test","status":"test","origin":[112.48,32.97],
            "kx":93400.0,"ky":110540.0,"nodes":$nodes,"edges":[$edges]}""".trimIndent()
    }

    private fun manifest(): CampusMapManifest = CampusMapManifest(
        schema = 1, version = "replan-test", demo = false, zones = emptyList(),
        buildings = listOf(
            MapBuildingInfo(
                id = 9901, name = "测试楼", aliases = emptyList(), zone = "central",
                indoorFile = "", floors = listOf(MapFloorInfo(0, "1楼")), centerX = 0f, centerY = 0f,
            ),
        ),
        roomIndex = emptyList(), checksums = emptyMap(),
    )

    private fun baseState(startX: Float = 200f, startY: Float = 0f, startLabel: String = "东侧起点") =
        CampusMapUiState(
            loading = false, manifest = manifest(), navPrototypeEnabled = true, navNetworkReady = true,
            navStartX = startX, navStartY = startY, navStartLabel = startLabel,
            navEndX = 0f, navEndY = 0f, navEndLabel = "测试楼", navEndUnverified = true,
            navEndBuildingPkg = 9901, entrances = EntranceRegistry.EMPTY,
        )

    @Test fun initialPlanCandidatesAndSelectedRouteShareSameOrigin() {
        val router = NavRouter(NavNetwork.parse(networkJson())!!)
        val result = computeNavRecompute(baseState(), router)
        val state = result.state
        val route = state.navRoute
        assertNotNull(route)
        assertTrue(route!!.ok)
        assertEquals(2, state.navEndCandidates.size)
        val selected = state.navEndCandidates.single { it.selected }
        val west = state.navEndCandidates.single { !it.selected }
        assertEquals(100, selected.roadId)
        assertEquals(10f, selected.distanceM, 0.05f)
        assertEquals(190f, selected.routeLengthM!!, 1.0f)
        assertEquals(200, west.roadId)
        assertEquals(20f, west.distanceM, 0.05f)
        assertEquals(620f, west.routeLengthM!!, 1.5f)
        // 选中的候选路线与面板主路线来自同一规划结果。
        assertEquals(selected.routeLengthM!!, route.lengthM, 1.0f)
        assertTrue(west.routeLengthM!! > selected.routeLengthM!! + 150f)
        assertFalse(state.navEndConfirmedEntrance)
        assertEquals(ContinuousRouteStatus.OUTDOOR_ONLY, state.navContinuous!!.status)
        assertEquals(route.lengthM, state.navContinuous!!.segments.first().lengthM, 1.0f)
        assertNotNull(result.trackerRoute)
        assertFalse(state.navNavigating)
    }

    @Test fun offRouteReplanFromWestUpdatesCandidatesRouteStartAndKeepsNavigationStage() {
        val router = NavRouter(NavNetwork.parse(networkJson())!!)
        val initial = computeNavRecompute(baseState(), router).state
        val oldSelected = initial.navEndCandidates.single { it.selected }
        val oldWest = initial.navEndCandidates.single { !it.selected }
        val navigating = initial.copy(
            navNavigating = true, navStage = StagedNavStage.OUTDOOR, navStageNotice = "阶段提示保持",
            navStagePrompt = false, navProgress = NavProgressTracker(initial.navRoute!!.points)
                .update(200f, 0f, 5f, 1.5f, 1_000L),
        )
        val fallbackProgress = navigating.navProgress!!

        // 偏航到西起点：同一楼栋终点，但路线候选长度和起点信息全部应同步变化。
        val out = computeOffRouteReplan(
            state = navigating, router = router,
            localX = -200f, localY = 0f, accuracyM = 5f, headingDeg = 1.5f, nowMs = 10_000L,
            fallbackProgress = fallbackProgress, fallbackPrompt = false, fallbackDistEntrance = null,
        )
        assertTrue(out.attempted)
        assertTrue(out.succeeded)
        assertNotNull(out.tracker)
        assertNotNull(out.route)
        assertNotNull(out.progress)
        val state = out.state
        // 导航仍在进行、阶段与终点保持不变。
        assertTrue(state.navNavigating)
        assertEquals(StagedNavStage.OUTDOOR, state.navStage)
        assertEquals("阶段提示保持", state.navStageNotice)
        assertEquals(0f, state.navEndX!!, 0f)
        assertEquals(0f, state.navEndY!!, 0f)
        assertEquals("测试楼", state.navEndLabel)
        assertEquals(9901, state.navEndBuildingPkg)
        assertFalse(state.navArrived)

        // 对应起点信息更新为当前位置（偏航重算路线实际起点）。
        assertEquals(-200f, state.navStartX!!, 0.05f)
        assertEquals(0f, state.navStartY!!, 0.05f)
        assertEquals("当前位置", state.navStartLabel)

        // 候选距离/选中项/路线长度随起点同步更新，无旧候选残留。
        // MAP-01 调整：原策略固定最近道路候选（西侧起点仍选东侧 road100，路线约 610m）；
        // 现在最近候选可达时按「路网里程 + 额外吸附距离」比较，西侧候选（距 20m、路线 180m）
        // 比东侧候选（距 10m、路线 610m）少 430m，超过 max(30m, 15%)，应切换到西侧候选。
        val newRoute = state.navRoute!!
        assertTrue(newRoute.ok)
        assertSame(out.route, newRoute)
        assertEquals(180f, newRoute.lengthM, 1.5f)
        assertEquals(2, state.navEndCandidates.size)
        val newSelected = state.navEndCandidates.single { it.selected }
        val newEast = state.navEndCandidates.single { !it.selected }
        assertEquals(200, newSelected.roadId)
        assertEquals(20f, newSelected.distanceM, 0.05f)
        assertEquals(180f, newSelected.routeLengthM!!, 2.0f)
        assertEquals(100, newEast.roadId)
        assertEquals(10f, newEast.distanceM, 0.05f)
        assertEquals(610f, newEast.routeLengthM!!, 2.0f)
        assertTrue("起点变化后同一候选的沿路长度随起点重算", newEast.routeLengthM!! > oldSelected.routeLengthM!! + 150f)
        assertTrue(newSelected.routeLengthM!! < oldWest.routeLengthM!! - 150f)
        assertEquals(newSelected.routeLengthM!!, newRoute.lengthM, 1.5f)
        assertFalse(state.navEndConfirmedEntrance)

        // 连续路线与进度来自同一次重算，且路线起点从当前位置开始。
        assertEquals(ContinuousRouteStatus.OUTDOOR_ONLY, state.navContinuous!!.status)
        assertEquals(newRoute.lengthM, state.navContinuous!!.segments.first().lengthM, 1.0f)
        val progress = out.progress!!
        assertEquals(state.navProgress, progress)
        assertEquals(newRoute.lengthM, out.tracker!!.totalLengthM, 0.5f)
        assertEquals(-200f, newRoute.startX, 0.1f)
        assertTrue(state.navNotice!!.contains("已重新规划"))
        // 普通面板退出导航后使用同一状态：关闭导航不会把旧候选带回来。
        val exited = state.copy(navNavigating = false)
        assertEquals(2, exited.navEndCandidates.size)
        assertTrue(exited.navEndCandidates.single { it.selected }.selected)
        assertEquals(newSelected.routeLengthM, exited.navEndCandidates.single { it.selected }.routeLengthM)
        // 显式清除后候选与路线一起清空。
        val cleared = exited.clearedNavRoute()
        assertNull(cleared.navRoute)
        assertTrue(cleared.navEndCandidates.isEmpty())
        assertFalse(cleared.navEndConfirmedEntrance)
        assertNull(cleared.navContinuous)
    }

    @Test fun offRouteReplanFailureKeepsOldRouteCandidatesAndMarksFailure() {
        val router = NavRouter(NavNetwork.parse(networkJson())!!)
        val initial = computeNavRecompute(baseState(), router).state
        val navigating = initial.copy(navNavigating = true, navStage = StagedNavStage.OUTDOOR)
        val progress = NavProgressTracker(initial.navRoute!!.points).update(200f, 0f, 5f, 1.5f, 1_000L)

        // Far from any road -> planning fails (TOO_FAR_FROM_ROAD).
        val far = computeOffRouteReplan(
            navigating, router, 10_000f, 10_000f, 5f, 1.5f, 10_000L, progress, false, null,
        )
        assertTrue(far.attempted)
        assertFalse(far.succeeded)
        assertNull(far.tracker)
        assertNull(far.route)
        assertSame(initial.navRoute, far.state.navRoute)
        assertEquals(initial.navEndCandidates, far.state.navEndCandidates)
        assertEquals(initial.navContinuous, far.state.navContinuous)
        assertEquals(200f, far.state.navStartX!!, 0f)
        assertEquals("东侧起点", far.state.navStartLabel)
        assertTrue(far.state.navNavigating)
        assertEquals(StagedNavStage.OUTDOOR, far.state.navStage)
        assertEquals(progress, far.state.navProgress)
        assertTrue(far.state.navNotice!!.contains("偏航后重算失败"))
        assertTrue(far.state.navNotice!!.contains("仍显示原路线"))
        assertNotNull(far.state.navRoute)

        // Missing offline router -> failure keeps old route as well.
        val noRouter = computeOffRouteReplan(
            navigating, null, -200f, 0f, 5f, 1.5f, 20_000L, progress, false, null,
        )
        assertFalse(noRouter.succeeded)
        assertSame(initial.navRoute, noRouter.state.navRoute)
        assertEquals(initial.navEndCandidates, noRouter.state.navEndCandidates)
        assertTrue(noRouter.state.navNotice!!.contains("偏航后重算失败"))
        assertTrue(noRouter.state.navNavigating)
    }

    @Test fun ordinaryPointEndpointClearsBuildingCandidatesOnPlanAndOffRoute() {
        val router = NavRouter(NavNetwork.parse(networkJson())!!)
        val building = computeNavRecompute(baseState(), router).state
        assertEquals(2, building.navEndCandidates.size)

        val point = building.copy(
            navEndX = 10f, navEndY = 50f, navEndLabel = "普通点", navEndUnverified = false,
            navEndBuildingPkg = 0, navTargetRoomLabel = "", navTargetRoomKey = "",
        )
        val recomputed = computeNavRecompute(point, router)
        val state = recomputed.state
        assertTrue(state.navRoute!!.ok)
        assertTrue(state.navEndCandidates.isEmpty())
        assertFalse(state.navEndConfirmedEntrance)
        assertEquals("普通点", state.navEndLabel)

        val navigating = state.copy(navNavigating = true)
        val progress = NavProgressTracker(state.navRoute!!.points).update(10f, 60f, 5f, 0f, 1_000L)
        val offRoute = computeOffRouteReplan(
            navigating, router, 10f, 70f, 5f, 0f, 10_000L, progress, false, null,
        )
        assertTrue(offRoute.succeeded)
        assertTrue(offRoute.state.navEndCandidates.isEmpty())
        assertFalse(offRoute.state.navEndConfirmedEntrance)
        assertTrue(offRoute.state.navRoute!!.ok)
        assertTrue(offRoute.state.navNavigating)
        assertEquals("当前位置", offRoute.state.navStartLabel)
        assertEquals(0, offRoute.state.navEndBuildingPkg)
    }

    @Test fun missingEndpointsNoRouterSwapAndClearNeverLeakOldCandidates() {
        val router = NavRouter(NavNetwork.parse(networkJson())!!)
        val building = computeNavRecompute(baseState(), router).state
        assertEquals(2, building.navEndCandidates.size)

        // Missing start/end -> derived route state is cleared including candidates/entrance/continuous.
        for (broken in listOf(
            building.copy(navStartX = null),
            building.copy(navEndY = null),
        )) {
            val r = computeNavRecompute(broken, router)
            assertNull(r.state.navRoute)
            assertNull(r.trackerRoute)
            assertTrue(r.state.navEndCandidates.isEmpty())
            assertFalse(r.state.navEndConfirmedEntrance)
            assertNull(r.state.navContinuous)
            assertNull(r.state.navStaged)
            assertEquals(StagedNavStage.IDLE, r.state.navStage)
            assertFalse(r.state.navNavigating)
            assertNull(r.state.navNotice)
        }

        // No router -> explicit NO_NETWORK notice and no stale candidates.
        val noNet = computeNavRecompute(building, null)
        assertNull(noNet.state.navRoute)
        assertTrue(noNet.state.navEndCandidates.isEmpty())
        assertFalse(noNet.state.navEndConfirmedEntrance)
        assertNull(noNet.state.navContinuous)
        assertEquals(NavUnreachableReason.NO_NETWORK.label, noNet.state.navNotice)
        assertFalse(noNet.state.navNavigating)

        // Swap clears old building candidates/target package; recompute as ordinary point keeps empty.
        val swapped = building.swappedNavEndpoints()
        assertTrue(swapped.navEndCandidates.isEmpty())
        assertFalse(swapped.navEndConfirmedEntrance)
        assertEquals(0, swapped.navEndBuildingPkg)
        assertEquals(200f, swapped.navEndX!!, 0f)
        val swappedState = computeNavRecompute(swapped, router).state
        assertTrue(swappedState.navRoute!!.ok)
        assertTrue(swappedState.navEndCandidates.isEmpty())
        assertFalse(swappedState.navEndConfirmedEntrance)

        // Clear removes route, candidates, entrance flag, continuous route and navigation state.
        val cleared = building.copy(navNavigating = true, navStage = StagedNavStage.OUTDOOR).clearedNavRoute()
        assertNull(cleared.navRoute)
        assertNull(cleared.navStartX)
        assertNull(cleared.navEndX)
        assertTrue(cleared.navEndCandidates.isEmpty())
        assertFalse(cleared.navEndConfirmedEntrance)
        assertNull(cleared.navContinuous)
        assertNull(cleared.navProgress)
        assertFalse(cleared.navNavigating)
        assertEquals(StagedNavStage.IDLE, cleared.navStage)
    }
}
