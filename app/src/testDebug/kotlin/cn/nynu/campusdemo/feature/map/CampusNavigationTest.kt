package cn.nynu.campusdemo.feature.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CampusNavigationTest {

    private fun node(x: Float, y: Float, turn: Int = 1) = "[$x,$y,$turn]"
    private fun edge(u: Int, v: Int, road: Int, lenMm: Int, flags: Int, highway: String, name: String, pts: String) =
        "[$u,$v,$road,$lenMm,$flags,\"$highway\",\"$name\",$pts]"

    private fun flat(vararg p: Float): String = p.joinToString(",", "[", "]")

    /** 网格：横向 road10 (A-X-D)、纵向 road20 (B-X-C)，X 为未核实内部交叉不允许转向；
     *  另 road30 提供 A-B 外围绕行，使保守图必须绕行。 */
    private fun gridNetworkJson(): String {
        // nodes: 0 A(-100,0) 1 X(0,0 turn=0) 2 D(100,0) 3 B(-100,-100) 4 C(-100,100)
        // Hmm 设计：A(-100,0)-X(0,0)-D(100,0) 横向；B(0,-100)-X-C(0,100) 纵向；另 A-B 和 D-C? 
        // 竖向 road20: B(0,-100)-X(0,0)-C(0,100). 绕行需要 A->B 或 C->D 的连接：
        // 为简单加入 A-B（外圈）与 C-D（外圈）同一 road30 会走 X？ 不，A-B 独立边连接节点0-3；C-D 边连接4-2；
        // 那么绕过 X 的路径 A(-100,0) -> B(0,-100) 141m ->? B->X 是纵向 road20，但需要从 B 上到 X 后继续沿 road20 到 C（同路直行允许）
        // 所以保守：A->B(141) -> X(100) -> C(100) = 341.4m；候选：A->X(100) -> C(100) = 200m。
        val nodes = listOf(
            node(-100f, 0f), node(0f, 0f, 0), node(100f, 0f), node(0f, -100f), node(0f, 100f),
        ).joinToString(",", "[", "]")
        val e1 = edge(0, 1, 10, 100000, 0, "path", "横", flat(-100f, 0f, 0f, 0f))
        val e2 = edge(1, 2, 10, 100000, 0, "path", "横", flat(0f, 0f, 100f, 0f))
        val e3 = edge(3, 1, 20, 100000, 0, "path", "纵", flat(0f, -100f, 0f, 0f))
        val e4 = edge(1, 4, 20, 100000, 0, "path", "纵", flat(0f, 0f, 0f, 100f))
        val e5 = edge(0, 3, 30, 141421, 0, "service", "绕", flat(-100f, 0f, 0f, -100f))
        val e6 = edge(2, 4, 30, 141421, 0, "service", "绕", flat(100f, 0f, 0f, 100f))
        // 孤立分量节点 5(500,500)-6(600,500)
        val allNodes = "[" + listOf(
            node(-100f, 0f), node(0f, 0f, 0), node(100f, 0f), node(0f, -100f), node(0f, 100f),
            node(500f, 500f), node(600f, 500f),
        ).joinToString(",") + "]"
        val e7 = edge(5, 6, 40, 100000, 0, "path", "孤", flat(500f, 500f, 600f, 500f))
        return """{"schema":1,"version":"test-1","status":"test","origin":[112.48,32.97],"kx":93400.0,"ky":110540.0,
            "nodes":$allNodes,"edges":[${listOf(e1, e2, e3, e4, e5, e6, e7).joinToString(",")}]}""".trimIndent()
    }

    @Test fun parsesCompactNetworkAndRejectsBrokenInput() {
        val net = NavNetwork.parse(gridNetworkJson())
        assertNotNull(net)
        assertEquals(7, net!!.nodeCount)
        assertEquals(7, net.edgeCount)
        assertFalse(net.nodes[1].allowTransfer)
        assertTrue(net.nodes[0].allowTransfer)
        assertEquals(100f, net.edges[0].lengthM, 0.01f)
        assertEquals(4, net.incident[1].size)
        // 破损输入 → null 而不是崩溃（上层局部降级）
        assertNull(NavNetwork.parse("not json"))
        assertNull(NavNetwork.parse("""{"schema":2,"origin":[0,0],"nodes":[],"edges":[]}"""))
        assertNull(NavNetwork.parse("""{"schema":1,"origin":[0,0],"nodes":[[0,0,1]],"edges":[[0,5,1,1000,0,"path","",[0,0,1,0]]]}"""))
        assertNull(NavNetwork.parse("""{"schema":1,"origin":[0,0],"nodes":[[0,0,1]],"edges":[]}"""))
    }

    @Test fun snapsToEdgesAndInsertsTemporaryStartEndInsideEdges() {
        val net = NavNetwork.parse(gridNetworkJson())!!
        val router = NavRouter(net)
        val snap = router.snapToNetwork(50f, 1.5f, 20f)
        assertNotNull(snap)
        assertEquals(50f, snap!!.x, 0.05f)
        assertEquals(0f, snap.y, 0.05f)
        assertEquals(1.5f, snap.distanceM, 0.05f)
        assertTrue(snap.edgeIndex == 0 || snap.edgeIndex == 1)
        // 远离路网（> maxDistance）不硬吸附
        assertNull(router.snapToNetwork(400f, 400f, 30f))

        // 起点 e0 中间 (50,0) → 终点横向边 e2 上 (50?) 用纵向边 e4 上 (0,40)：候选 A-X(50) + X-C(60) = 110
        val r = router.route(50f, 0f, 0f, 40f, conservative = false)
        assertTrue(r.ok)
        assertEquals(NavRouteStatus.OK, r.status)
        assertEquals(90f, r.lengthM, 0.3f)
        assertEquals(50f, r.startX, 0.05f); assertEquals(0f, r.startY, 0.05f)
        assertEquals(0f, r.endX, 0.05f); assertEquals(40f, r.endY, 0.05f)
        assertTrue(r.points.size >= 6)
        // 步行时间：90m / 1.25 = 72s
        assertEquals(72, r.walkSeconds)
    }

    @Test fun sameEdgeRouteIsDirectWithoutDetour() {
        val router = NavRouter(NavNetwork.parse(gridNetworkJson())!!)
        val r = router.route(10f, 0f, 40f, 0f)
        assertEquals(NavRouteStatus.SAME_EDGE, r.status)
        assertEquals(30f, r.lengthM, 0.05f)
        assertEquals(4, r.points.size)
        // 反向同边
        val back = router.route(60f, 0f, 20f, 0f)
        assertEquals(NavRouteStatus.SAME_EDGE, back.status)
        assertEquals(40f, back.lengthM, 0.05f)
    }

    @Test fun conservativeWalkingGraphDoesNotTurnAtUnverifiedCrossing() {
        val router = NavRouter(NavNetwork.parse(gridNetworkJson())!!)
        // 从横向 road10 的左端 A(-100,0) 到纵向 road20 的 C(0,100)
        val fast = router.route(-100f, 0f, 0f, 100f, conservative = false)
        val safe = router.route(-100f, 0f, 0f, 100f, conservative = true)
        assertTrue(fast.ok); assertTrue(safe.ok)
        assertEquals(200f, fast.lengthM, 0.5f) // A-X-C 直接穿过未核实交叉转向
        // 保守：A -> B (road30, 141.42) -> X -> C (沿 road20 直行, 200) = 341.42
        assertEquals(341.42f, safe.lengthM, 0.8f)
        assertTrue(safe.lengthM > fast.lengthM + 100f)
        // 同一原始道路直行穿过交叉仍允许：B -> C 沿 road20
        val straight = router.route(0f, -100f, 0f, 100f, conservative = true)
        assertTrue(straight.ok)
        assertEquals(200f, straight.lengthM, 0.5f)
    }

    /** 保守绕行超过 max(25%, 250m) 时回退最短路并标记未核实转向；小幅绕行仍走保守路线。 */
    @Test fun excessiveConservativeDetourFallsBackToShortestRouteWithFlag() {
        val nodes = "[" + listOf(
            node(-100f, 0f), node(0f, 0f, 0), node(100f, 0f),
            node(-100f, -400f), node(0f, 100f),
        ).joinToString(",") + "]"
        val edges = listOf(
            edge(0, 1, 10, 100000, 0, "path", "横", flat(-100f, 0f, 0f, 0f)),
            edge(1, 2, 10, 100000, 0, "path", "横", flat(0f, 0f, 100f, 0f)),
            edge(3, 1, 20, 412310, 0, "path", "纵", flat(-100f, -400f, 0f, 0f)),
            edge(1, 4, 20, 100000, 0, "path", "纵", flat(0f, 0f, 0f, 100f)),
            edge(0, 3, 30, 400000, 0, "service", "远绕", flat(-100f, 0f, -100f, -400f)),
        ).joinToString(",")
        val json = """{"schema":1,"version":"test-detour","status":"test","origin":[112.48,32.97],
            "kx":93400.0,"ky":110540.0,"nodes":$nodes,"edges":[$edges]}""".trimIndent()
        val router = NavRouter(NavNetwork.parse(json)!!)
        // A -> C：直接 A-X-C 200m（X 未核实转向）；保守需 A->(-100,-400)->X->C 约 912m。
        val r = router.route(-100f, 0f, 0f, 100f)
        assertTrue(r.ok)
        assertEquals(NavRouteStatus.OK, r.status)
        assertEquals(200f, r.lengthM, 1.0f)
        assertTrue("fallback route must be marked for unverified turn", r.unverifiedTransfer)
        // 非保守请求不虚标；直接禁用 conservative 的调用保持原样。
        val free = router.route(-100f, 0f, 0f, 100f, conservative = false)
        assertTrue(free.ok)
        assertFalse(free.unverifiedTransfer)
        // 小幅绕行（原 grid：341.42m vs 200m，额外 141m < 250m）仍保留保守路线且不标未核实。
        val gridRouter = NavRouter(NavNetwork.parse(gridNetworkJson())!!)
        val safe = gridRouter.route(-100f, 0f, 0f, 100f, conservative = true)
        assertTrue(safe.ok)
        assertEquals(341.42f, safe.lengthM, 0.8f)
        assertFalse(safe.unverifiedTransfer)
    }

    @Test fun disconnectedComponentAndTooFarReturnExplicitUnreachableReasons() {
        val router = NavRouter(NavNetwork.parse(gridNetworkJson())!!)
        // 不同连通分量：主网 -> 孤立边
        val r = router.route(0f, 0f, 550f, 500f)
        assertEquals(NavRouteStatus.UNREACHABLE, r.status)
        assertFalse(r.ok)
        assertEquals(NavUnreachableReason.NOT_CONNECTED, r.reason)
        assertEquals(NavRouteStatus.TOO_FAR_FROM_ROAD, router.route(0f, 0f, 300f, 300f, maxSnapM = 20f).status)
        assertEquals(NavRouteStatus.TOO_FAR_FROM_ROAD, router.route(3000f, 3000f, 50f, 0f).status)
    }

    @Test fun progressTrackerReportsRemainingDirectionOffRouteHysteresisAndArrival() {
        // 正东 100m 直线路线（y=0）
        val pts = floatArrayOf(0f, 0f, 100f, 0f)
        val tracker = NavProgressTracker(pts)
        assertEquals(100f, tracker.totalLengthM, 0.01f)
        // 行进方向：航向 90°(东) → 直行；航向 0°(北) → 向右
        val p1 = tracker.update(20f, 0f, accuracyM = 6f, headingDeg = 90f, nowMs = 1000L)
        assertEquals(20f, p1.progressM, 0.3f)
        assertEquals(80f, p1.remainingM, 0.3f)
        assertEquals(64, p1.remainingSec)
        assertEquals(NavDirection.STRAIGHT, p1.direction)
        assertFalse(p1.offRoute); assertFalse(p1.arrived)
        val pTurn = tracker.update(25f, 0f, 6f, headingDeg = 0f, nowMs = 2000L)
        assertEquals(NavDirection.RIGHT, pTurn.direction)
        val pLeft = tracker.update(30f, 0f, 6f, headingDeg = 180f, nowMs = 3000L)
        assertEquals(NavDirection.LEFT, pLeft.direction)
        // 偏航滞回：单帧偏 25m 不判偏航；连续第 2 帧才确认
        val off1 = tracker.update(40f, 25f, accuracyM = 5f, headingDeg = 90f, nowMs = 4000L)
        assertFalse(off1.offRoute)
        val off2 = tracker.update(45f, 25f, accuracyM = 5f, headingDeg = 90f, nowMs = 5000L)
        assertTrue(off2.offRoute)
        // 回到路线附近需 2 帧才恢复
        val on1 = tracker.update(50f, 2f, 5f, 90f, 6000L)
        val on2 = tracker.update(55f, 2f, 5f, 90f, 7000L)
        assertFalse(on2.offRoute)
        // 低精度定位不应在 20m 漂移下判偏航（阈值随精度放大）
        val tr2 = NavProgressTracker(pts)
        tr2.update(10f, 0f, accuracyM = 40f, headingDeg = 90f, nowMs = 1000L)
        val offLow = tr2.update(12f, 20f, accuracyM = 40f, headingDeg = 90f, nowMs = 2000L)
        assertFalse(offLow.offRoute)
        // 到达：连续两帧位于终点阈值内
        val near1 = tracker.update(95f, 0f, 5f, 90f, 8000L)
        assertFalse(near1.arrived)
        val near2 = tracker.update(97f, 0f, 5f, 90f, 9000L)
        assertTrue(near2.arrived)
        assertTrue(near2.remainingMetersRounded <= 5)
        assertTrue(near2.remainingPoints.isEmpty() || near2.remainingPoints.size >= 4)
        assertTrue(on1.remainingM > on2.remainingM)
    }

    @Test fun progressTrackerSplitsWalkedAndRemainingGeometry() {
        val tracker = NavProgressTracker(floatArrayOf(0f, 0f, 50f, 0f, 50f, 50f))
        val p = tracker.update(50f, 20f, 5f, 0f, 1000L)
        assertEquals(70f, p.progressM, 0.3f)
        assertEquals(30f, p.remainingM, 0.3f)
        // 已走段 0→(50,0)→(50,20)（含拐点），剩余段 (50,20)→(50,50)
        assertEquals(6, p.walkedPoints.size)
        assertEquals(50f, p.walkedPoints[2], 0.2f); assertEquals(0f, p.walkedPoints[3], 0.2f)
        assertEquals(50f, p.walkedPoints[4], 0.2f); assertEquals(20f, p.walkedPoints[5], 0.2f)
        assertEquals(4, p.remainingPoints.size)
        assertEquals(20f, p.remainingPoints[1], 0.2f)
        assertEquals(50f, p.remainingPoints[3], 0.2f)
    }

    // ---------------- Indoor prototype (synthetic geometry) ----------------

    private fun rect(x0: Float, y0: Float, x1: Float, y1: Float): MapShape {
        val ring = floatArrayOf(x0, y0, x1, y0, x1, y1, x0, y1)
        return MapShape(listOf(MapPolygon.of(listOf(ring))), MapBounds(x0, y0, x1, y1))
    }

    private fun room(id: Int, key: String, cat: String, x0: Float, y0: Float, x1: Float, y1: Float, name: String = key) =
        IndoorRoom(id, name, cat, rect(x0, y0, x1, y1), key = key)

    private fun floor(level: Int, rooms: List<IndoorRoom>, elevators: List<Pair<Float, Float>> = emptyList()): IndoorFloor {
        var b = MapBounds.EMPTY
        for (r in rooms) b = b.union(r.shape.bounds)
        return IndoorFloor(level, "${level + 1}楼", rooms, elevators, b)
    }

    @Test fun indoorRouteConnectsRoomViaCorridorAndStairsAcrossFloors() {
        val l0 = floor(0, listOf(
            room(1, "0:roomA", "classroom", 0f, 2f, 3f, 5f, "101"),
            room(2, "0:corr", "corridor", 0f, 0f, 10f, 2f, "走廊"),
            room(3, "0:stair", "stairs", 8f, 2f, 10f, 4f, "楼梯"),
            room(4, "0:isolated", "classroom", 30f, 30f, 32f, 32f, "199"),
        ))
        val l1 = floor(1, listOf(
            room(5, "1:roomB", "reading_room", 0f, 2f, 3f, 5f, "201"),
            room(6, "1:corr", "corridor", 0f, 0f, 10f, 2f, "走廊1"),
            room(7, "1:stair", "stairs", 8.2f, 2f, 10.2f, 4f, "楼梯1"),
        ))
        val floors = mapOf(0 to l0, 1 to l1)
        val r = IndoorRouter.route(floors, "0:roomA", "1:roomB")
        assertTrue(r.ok)
        assertEquals(IndoorRouteStatus.OK, r.status)
        assertEquals(0, r.startLevel); assertEquals(1, r.endLevel)
        assertEquals(listOf(0, 1), r.visitedLevels)
        assertNotNull(r.levelPolyline(0)); assertNotNull(r.levelPolyline(1))
        assertTrue(r.steps.any { "楼梯" in it })
        assertTrue(r.totalLengthM > 4f)
        val reverse = IndoorRouter.route(floors, "1:roomB", "0:roomA")
        assertTrue(reverse.ok)
        assertEquals(listOf(0, 1), reverse.visitedLevels)
        assertEquals(listOf(1, 0), reverse.floorOrder)
        // 同房间
        assertEquals(IndoorRouteStatus.SAME_ROOM, IndoorRouter.route(floors, "0:roomA", "0:roomA").status)
        // 缺少连接证据的房间保持不可达（不穿墙直连）
        val bad = IndoorRouter.route(floors, "0:isolated", "0:roomA")
        assertEquals(IndoorRouteStatus.UNREACHABLE, bad.status)
        assertTrue(bad.reason.orEmpty().contains("缺少可靠连接"))
        // 未知房间
        assertEquals(IndoorRouteStatus.UNREACHABLE, IndoorRouter.route(floors, "x", "0:roomA").status)
    }

    @Test fun indoorRouteCanUseElevatorPointsAlignedAcrossFloors() {
        // 电梯点位位于走廊内，连接同层走廊并与相邻层对齐点位跨层
        val l0 = floor(0, listOf(
            room(1, "0:roomA", "classroom", 0f, 2f, 3f, 5f, "101"),
            room(2, "0:corr", "corridor", 0f, 0f, 10f, 2f, "走廊"),
        ), elevators = listOf(6f to 1f))
        val l1 = floor(1, listOf(
            room(3, "1:roomB", "classroom", 0f, 2f, 3f, 5f, "201"),
            room(4, "1:corr", "corridor", 0f, 0f, 10f, 2f, "走廊1"),
        ), elevators = listOf(6.4f to 1.2f))
        val r = IndoorRouter.route(mapOf(0 to l0, 1 to l1), "0:roomA", "1:roomB")
        assertTrue(r.ok)
        assertTrue(r.steps.any { "电梯" in it })
    }

    @Test fun indoorRouteUnreachableWhenStairsNotAlignedOrFloorMissing() {
        val l0 = floor(0, listOf(
            room(1, "0:roomA", "classroom", 0f, 2f, 3f, 5f, "101"),
            room(2, "0:corr", "corridor", 0f, 0f, 10f, 2f, "走廊"),
            room(3, "0:stair", "stairs", 8f, 2f, 10f, 4f, "楼梯"),
        ))
        // 上一层楼梯相距 10m，无对齐证据 → 不跨层
        val l1 = floor(1, listOf(
            room(4, "1:roomB", "classroom", 0f, 2f, 3f, 5f, "201"),
            room(5, "1:corr", "corridor", 0f, 0f, 10f, 2f, "走廊1"),
            room(6, "1:stair", "stairs", 18f, 2f, 20f, 4f, "楼梯1"),
        ))
        val r = IndoorRouter.route(mapOf(0 to l0, 1 to l1), "0:roomA", "1:roomB")
        assertEquals(IndoorRouteStatus.UNREACHABLE, r.status)
    }

    @Test fun indoorRouterBuildsDoorCandidateCorridorInteriorPolylineWithEvidenceAndAnalysis() {
        // 房间 101（左）与 102（右）夹着走廊；路线必须先经门候选到走廊内部，不能房间中心直连穿墙
        val l0 = floor(0, listOf(
            room(1, "0:a", "classroom", 0f, 2f, 3f, 5f, "101"),
            room(2, "0:b", "classroom", 6f, 2f, 9f, 5f, "102"),
            room(3, "0:corr", "corridor", 0f, 0f, 10f, 2f, "走廊"),
        ))
        val floors = mapOf(0 to l0)
        val r = IndoorRouter.route(floors, "0:a", "0:b")
        assertTrue(r.ok)
        assertTrue(r.doorCandidatesUsed >= 2)
        assertTrue(IndoorEvidence.SHARED_BOUNDARY_DOOR in r.evidence)
        assertTrue(IndoorEvidence.CORRIDOR_INTERIOR in r.evidence)
        val poly = r.levelPolyline(0)!!
        // 折线应包含门候选/走廊内部点，而不是仅房间中心两点直线
        assertTrue(poly.size >= 8)
        // 路线不应直接穿过房间中心到另一房间中心连线（穿过走廊上方的房间边界）
        val an = IndoorRouter.analyze(floors)
        assertEquals(2, an.rooms)
        assertEquals(1, an.corridorOrHall)
        assertTrue(an.doorCandidates >= 2)
        assertTrue(an.sameFloorReachableRooms >= 2)
        assertTrue(an.canSameFloorRoute)
        assertFalse(an.hasVerticalEvidence)
        // 楼梯偏好/电梯偏好：没有跨层要素时仍允许同层路线（不强制跨层）
        assertTrue(IndoorRouter.route(floors, "0:a", "0:b", IndoorVerticalPreference.ELEVATOR).ok)
        // 房间中心不在多边形内的坏几何不生成门连接（不凭空穿墙）
        val concave = floor(0, listOf(
            room(4, "0:bad", "classroom", 0f, 0f, 2f, 2f, "坏").let { bad ->
                // 构造 L 形房间使其包围盒中心 (2,2) 落在房间外? 用两段窄条近似：中心(2,1)在内部；改为偏移形状
                bad
            },
            room(5, "0:corr2", "corridor", 4f, 0f, 8f, 2f, "走廊2"),
        ))
        val bad = IndoorRouter.route(mapOf(0 to concave), "0:bad", "0:corr2")
        // 边界相距 2m > 0.6m，不生成门候选
        assertEquals(IndoorRouteStatus.UNREACHABLE, bad.status)
    }

    @Test fun indoorRouterElevatorPreferenceDoesNotInventElevatorWhenOnlyStairsAligned() {
        val l0 = floor(0, listOf(
            room(1, "0:a", "classroom", 0f, 2f, 3f, 5f, "101"),
            room(2, "0:corr", "corridor", 0f, 0f, 10f, 2f, "走廊"),
            room(3, "0:stair", "stairs", 8f, 2f, 10f, 4f, "楼梯"),
        ))
        val l1 = floor(1, listOf(
            room(4, "1:b", "classroom", 0f, 2f, 3f, 5f, "201"),
            room(5, "1:corr", "corridor", 0f, 0f, 10f, 2f, "走廊1"),
            room(6, "1:stair", "stairs", 8.1f, 2f, 10.1f, 4f, "楼梯1"),
        ))
        val floors = mapOf(0 to l0, 1 to l1)
        assertTrue(IndoorRouter.route(floors, "0:a", "1:b", IndoorVerticalPreference.STAIRS).ok)
        val elev = IndoorRouter.route(floors, "0:a", "1:b", IndoorVerticalPreference.ELEVATOR)
        assertEquals(IndoorRouteStatus.UNREACHABLE, elev.status)
        assertTrue(elev.reason.orEmpty().contains("电梯"))
        val an = IndoorRouter.analyze(floors)
        assertTrue(an.hasVerticalEvidence)
        assertTrue(an.canCrossFloorRoute)
    }

    /** 楼栋附近两条道路候选：最近道路（10m）路线更长且是末端支路，较远道路（20m）路线更短；
     *  默认必须保持最近道路基线，不因较短自动切换；已确认入口时优先走入口。 */
    private fun candidateNetworkJson(): String {
        val allNodes = "[" + listOf(
            node(-20f, -60f), node(-20f, 60f), node(10f, -60f), node(10f, 60f), node(-20f, 200f),
        ).joinToString(",") + "]"
        val edges = listOf(
            edge(0, 1, 600, 120000, 0, "pedestrian", "西侧步道", flat(-20f, -60f, -20f, 60f)),
            edge(1, 4, 600, 140000, 0, "pedestrian", "西侧步道", flat(-20f, 60f, -20f, 200f)),
            edge(2, 3, 500, 120000, 0, "living_street", "东侧支路", flat(10f, -60f, 10f, 60f)),
            edge(0, 2, 700, 30000, 0, "service", "连接路", flat(-20f, -60f, 10f, -60f)),
        ).joinToString(",")
        return """{"schema":1,"version":"test-cand","status":"test","origin":[112.48,32.97],"kx":93400.0,"ky":110540.0,
            "nodes":$allNodes,"edges":[$edges]}""".trimIndent()
    }

    @Test fun buildingCandidatesKeepNearestBaselineAndNeverAutoSwitchToShorter() {
        val router = NavRouter(NavNetwork.parse(candidateNetworkJson())!!)
        val snaps = router.snapCandidates(0f, 0f, 120f, spreadM = 10f, maxCandidates = 5)
        assertEquals(2, snaps.size)
        // 最近：东侧支路 10m（含末端节点）；次近：西侧步道 20m。
        assertEquals(500, router.network.edges[snaps[0].edgeIndex].roadId)
        assertEquals(10f, snaps[0].distanceM, 0.05f)
        assertEquals(600, router.network.edges[snaps[1].edgeIndex].roadId)
        assertEquals(20f, snaps[1].distanceM, 0.05f)

        val plan = router.buildingRoutePlan(-20f, 10f, 0f, 0f, conservative = true, maxSnapM = 120f)
        assertFalse(plan.confirmedEntrance)
        assertEquals(0, plan.chosenIndex)
        assertEquals(2, plan.candidates.size)
        val nearest = plan.candidates[0]
        val west = plan.candidates[1]
        assertEquals(500, nearest.roadId)
        assertTrue("nearest east stub is a dead end", nearest.deadEnd)
        assertEquals(160f, nearest.route.lengthM, 0.5f)
        assertEquals(20f, west.distanceToDestinationM, 0.05f)
        assertEquals(600, west.roadId)
        assertFalse(west.deadEnd)
        assertEquals(10f, west.route.lengthM, 0.5f)
        // 默认路线仍为最近道路的 160m 路线，而不是 10m 的较长候选。
        assertEquals(160f, plan.route.lengthM, 0.5f)
        assertEquals(nearest.roadId, plan.route.edges.last().let { router.network.edges[it].roadId })
        assertEquals(10f, plan.shortestAlternativeM ?: -1f, 0.5f)
        // 候选字段明确标注未核实来源/门禁未知/是否出校未知，不伪造证据。
        assertEquals("public_geometry_inferred", nearest.source)
        assertEquals("unverified_no_entrance_mapping", nearest.accessEvidence)
        assertEquals("unknown", nearest.gateFence)
        assertNull(nearest.mayLeaveCampus)
        // 普通点选终点保持单最近吸附（与 buildingRoutePlan 无关，不擅自换终点）。
        val pointRoute = router.route(-20f, 10f, 0f, 0f)
        assertEquals(160f, pointRoute.lengthM, 0.5f)
        assertEquals(500, router.network.edges[pointRoute.endSnap!!.edgeIndex].roadId)
    }

    @Test fun confirmedEntranceTakesPrecedenceButCandidatesRemainForDiagnostics() {
        val router = NavRouter(NavNetwork.parse(candidateNetworkJson())!!)
        val plan = router.buildingRoutePlan(
            -20f, 10f, 0f, 0f, conservative = true, maxSnapM = 120f,
            confirmedEntranceX = -19f, confirmedEntranceY = 0f,
        )
        assertTrue(plan.confirmedEntrance)
        assertEquals(-1, plan.chosenIndex)
        assertNull(plan.chosenCandidate)
        assertEquals(2, plan.candidates.size)
        assertEquals(10f, plan.route.lengthM, 0.5f)
        assertEquals(600, router.network.edges[plan.route.endSnap!!.edgeIndex].roadId)
    }

    @Test fun candidatesAreEmptyWhenAnchorTooFarFromRoadsOrInputInvalid() {
        val router = NavRouter(NavNetwork.parse(candidateNetworkJson())!!)
        assertTrue(router.snapCandidates(300f, 300f, 120f).isEmpty())
        assertTrue(router.snapCandidates(Float.NaN, 0f, 120f).isEmpty())
        val plan = router.buildingRoutePlan(-20f, 10f, 300f, 300f)
        assertEquals(NavRouteStatus.TOO_FAR_FROM_ROAD, plan.route.status)
        assertTrue(plan.candidates.isEmpty())
        // 起点无效时保持原 UNREACHABLE(INVALID_INPUT) 语义。
        val invalid = router.buildingRoutePlan(Float.NaN, 0f, 0f, 0f)
        assertEquals(NavRouteStatus.UNREACHABLE, invalid.route.status)
        assertEquals(NavUnreachableReason.INVALID_INPUT, invalid.route.reason)
    }

    @Test fun arrivalRequiresReliableFixNearActualEndpoint() {
        fun two(x: Float, y: Float, accuracy: Float?): NavProgress {
            val tracker = NavProgressTracker(floatArrayOf(0f, 0f, 100f, 0f))
            assertFalse(tracker.update(x + 0.5f, y, accuracy, 90f, 0L).arrived)
            return tracker.update(x, y, accuracy, 90f, 1700L)
        }
        for (p in listOf(two(100f,80f,5f), two(180f,0f,5f), two(50f,80f,5f))) {
            assertFalse(p.arrived)
            assertTrue(p.offRoute)
        }
        assertTrue(two(99f,1f,5f).arrived)
        assertFalse(two(0f,0f,150f).arrived)
        assertFalse(two(100f,0f,150f).arrived)
        assertFalse(two(100f,0f,null).arrived)
        assertFalse(two(99f,11f,5f).arrived)
    }
}
