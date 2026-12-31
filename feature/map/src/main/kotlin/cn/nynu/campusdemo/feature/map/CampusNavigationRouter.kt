package cn.nynu.campusdemo.feature.map

import java.util.PriorityQueue
import kotlin.math.hypot

/**
 * P4.1 离线路由：路网空间吸附（点到最近可通行边）、边内临时插入起终点、Dijkstra 最短路。
 *
 * - 坐标均为地面局部米制（不做屋顶抬升）。
 * - 几何候选图（conservative=false）：节点可任意转向；
 *   保守步行图（conservative=true）：[NavNode.allowTransfer]=false 的未核实内部交叉只允许沿同一原始道路直行。
 * - 未核实交叉的几何证据充分（同层道路交叉）时，放宽图可参与选路，但只在保守路线多走超过
 *   max(约 30 米, 约 15%) 且有实质里程收益时回退，并保留 [NavRoute.unverifiedTransfer] 提示；
 *   桥梁边与非桥梁边在未核实节点始终隔离（上下层不可互转）。
 * - 楼栋终点在「距最近道路 +10 米、最多 5 条」的候选内择优：最近道路不可达时尝试可达候选；
 *   最近道路可达时按「路网里程 + 额外吸附距离」比较，只有明确更短才切换；已确认入口优先。
 * - 起终点最近吸附点不可达时，在同一近邻边界内尝试可达吸附点对；仍不可达返回 UNREACHABLE，
 *   不把远超邻域的远点硬吸到路网、不虚构连接。
 * - 不做直线穿越建筑/水体的捷径：路径只能由真实路网边组成。
 */
class NavRouter(val network: NavNetwork) {
    class EdgeBox(val minX: Float, val minY: Float, val maxX: Float, val maxY: Float)
    private val boxes: Array<EdgeBox> = Array(network.edgeCount) { i ->
        val pts = network.edges[i].points
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var k = 0
        while (k + 1 < pts.size) {
            minX = minOf(minX, pts[k]); maxX = maxOf(maxX, pts[k])
            minY = minOf(minY, pts[k + 1]); maxY = maxOf(maxY, pts[k + 1])
            k += 2
        }
        EdgeBox(minX, minY, maxX, maxY)
    }

    private val nodeDegree: IntArray = IntArray(network.nodeCount) { network.incident[it].size }

    /**
     * 点位附近的多条同层道路候选：先按 [requiredBridge] 过滤边（null 不限层），再按路源（roadId）
     * 取最近投影，返回距同层最近道路不超过 nearest + spreadM 的若干条（默认最多 5 条）。
     * 过滤先于路号去重与条数截断，异层边不占名额；普通点位最近点可达时仍优先最近。
     */
    fun snapCandidates(
        x: Float, y: Float, maxDistanceM: Float = 120f,
        spreadM: Float = 10f, maxCandidates: Int = 5,
        requiredBridge: Boolean? = null,
    ): List<NavSnap> {
        if (!x.isFinite() || !y.isFinite() || maxCandidates <= 0) return emptyList()
        val perRoad = HashMap<Int, NavSnap>()
        for (i in 0 until network.edgeCount) {
            val b = boxes[i]
            if (x < b.minX - maxDistanceM || x > b.maxX + maxDistanceM ||
                y < b.minY - maxDistanceM || y > b.maxY + maxDistanceM
            ) continue
            val e = network.edges[i]
            if (e.trueLengthM <= 0f) continue
            if (requiredBridge != null && e.bridge != requiredBridge) continue
            val pts = e.points
            val n = pts.size / 2
            var bestOnEdge: NavSnap? = null
            var bestD = maxDistanceM
            for (k in 0 until n - 1) {
                val ax = pts[k * 2]; val ay = pts[k * 2 + 1]
                val bx = pts[k * 2 + 2]; val by = pts[k * 2 + 3]
                val vx = bx - ax; val vy = by - ay
                val l2 = vx * vx + vy * vy
                val t = if (l2 <= 1e-12f) 0f else (((x - ax) * vx + (y - ay) * vy) / l2).coerceIn(0f, 1f)
                val px = ax + vx * t; val py = ay + vy * t
                val d = hypot(x - px, y - py)
                if (d <= bestD) {
                    bestD = d
                    val off = e.cum[k] + (e.cum[k + 1] - e.cum[k]) * t
                    bestOnEdge = NavSnap(i, off, px, py, d)
                }
            }
            val snap = bestOnEdge ?: continue
            val prev = perRoad[e.roadId]
            if (prev == null || snap.distanceM < prev.distanceM) perRoad[e.roadId] = snap
        }
        val sorted = perRoad.values.sortedWith(
            compareBy<NavSnap> { it.distanceM }
                .thenBy { network.edges[it.edgeIndex].roadId }
                .thenBy { it.edgeIndex }
                .thenBy { it.offsetM },
        )
        val nearest = sorted.firstOrNull() ?: return emptyList()
        return sorted.filter { it.distanceM <= nearest.distanceM + spreadM }.take(maxCandidates)
    }

    /** 最近可通行道路查询；超过 [maxDistanceM] 返回 null（不把远处点硬吸到路网）。 */
    fun snapToNetwork(x: Float, y: Float, maxDistanceM: Float = 60f): NavSnap? {
        if (!x.isFinite() || !y.isFinite()) return null
        var best: NavSnap? = null
        var bestD = maxDistanceM
        for (i in 0 until network.edgeCount) {
            val b = boxes[i]
            if (x < b.minX - maxDistanceM || x > b.maxX + maxDistanceM ||
                y < b.minY - maxDistanceM || y > b.maxY + maxDistanceM
            ) continue
            val e = network.edges[i]
            if (e.trueLengthM <= 0f) continue
            val pts = e.points
            val n = pts.size / 2
            for (k in 0 until n - 1) {
                val ax = pts[k * 2]; val ay = pts[k * 2 + 1]
                val bx = pts[k * 2 + 2]; val by = pts[k * 2 + 3]
                val vx = bx - ax; val vy = by - ay
                val l2 = vx * vx + vy * vy
                val t = if (l2 <= 1e-12f) 0f else (((x - ax) * vx + (y - ay) * vy) / l2).coerceIn(0f, 1f)
                val px = ax + vx * t; val py = ay + vy * t
                val d = hypot(x - px, y - py)
                if (d <= bestD) {
                    bestD = d
                    val off = e.cum[k] + (e.cum[k + 1] - e.cum[k]) * t
                    best = NavSnap(i, off, px, py, d)
                }
            }
        }
        return best
    }

    /**
     * 起终点规划。优先最近一对吸附点；若其不可达，则在各自「最近 +10 米、最多 5 条」且与
     * 最近吸附点同层（桥面/地面）的近邻边界内寻找可达吸附点对（如起点最近道路落在孤立支路上），
     * 按「路线长度 + 额外吸附距离」取最优；不得换层吸附绕过桥面/地面隔离；
     * 仍不可达或超过 maxSnapM 时保留明确的不可达原因。
     */
    fun route(
        startX: Float, startY: Float, endX: Float, endY: Float,
        conservative: Boolean = true, maxSnapM: Float = 120f,
    ): NavRoute {
        if (!startX.isFinite() || !startY.isFinite() || !endX.isFinite() || !endY.isFinite()) {
            return NavRoute(NavRouteStatus.UNREACHABLE, reason = NavUnreachableReason.INVALID_INPUT)
        }
        val s = snapToNetwork(startX, startY, maxSnapM)
        val g = snapToNetwork(endX, endY, maxSnapM)
        if (s == null || g == null) {
            return NavRoute(
                NavRouteStatus.TOO_FAR_FROM_ROAD, reason = NavUnreachableReason.TOO_FAR,
                startSnap = s, endSnap = g,
            )
        }
        val direct = chooseRoute(s, g, conservative)
        if (direct.ok) return direct
        // 备选吸附只用于同层道路上最近点不可达（如孤立支路）；不得把桥面起点换吸到地面或把
        // 地面终点换吸到桥面，否则会绕过未核实节点的桥面/地面隔离。
        val startCands = snapCandidates(startX, startY, maxSnapM, requiredBridge = network.edges[s.edgeIndex].bridge)
        val endCands = snapCandidates(endX, endY, maxSnapM, requiredBridge = network.edges[g.edgeIndex].bridge)
        if (startCands.size <= 1 && endCands.size <= 1) return direct
        var best: NavRoute? = null
        var bestScore = Float.MAX_VALUE
        for (a in startCands) {
            for (b in endCands) {
                if (sameSnap(a, s) && sameSnap(b, g)) continue
                val r = chooseRoute(a, b, conservative)
                if (!r.ok) continue
                val score = r.lengthM + (a.distanceM - s.distanceM).coerceAtLeast(0f) +
                    (b.distanceM - g.distanceM).coerceAtLeast(0f)
                if (score < bestScore) {
                    bestScore = score
                    best = r
                }
            }
        }
        return best ?: direct
    }

    private fun sameSnap(a: NavSnap, b: NavSnap): Boolean =
        a.edgeIndex == b.edgeIndex && a.offsetM == b.offsetM

    /**
     * 单条起终点吸附对之间的路线选择：保守图默认禁转；当保守路线不可达，或比放宽最短路
     * 多走超过 max(约 30 米, 约 15%) 时，才回退到含未核实路口转向的最短路并标记提示。
     * 阈值由合成用例与东区图书馆同区域固定对照确定（原 max(25%, 250m) 过宽，会让
     * 有实质里程收益的同层交叉绕行长期不被采用）。
     */
    private fun chooseRoute(s: NavSnap, g: NavSnap, conservative: Boolean): NavRoute {
        if (!conservative) return routeBetweenSnaps(s, g, false)
        val strict = routeBetweenSnaps(s, g, true)
        val relaxed = routeBetweenSnaps(s, g, false)
        if (!relaxed.ok) return strict
        val allowedM = relaxed.lengthM + maxOf(NAV_ROUTE_GAIN_MIN_M, relaxed.lengthM * NAV_ROUTE_GAIN_RATIO)
        if (strict.ok && strict.lengthM <= allowedM) return strict
        return relaxed.withUnverifiedTransfer()
    }

    /**
     * 楼栋终点规划：保留多个附近且与最近道路同层的道路候选（诊断/提示），已确认入口优先。
     * 未确认入口时在候选范围内择优：最近道路不可达时尝试可达候选；最近可达时按
     * 「路网里程 + 额外吸附距离」比较，只有明确更短（超过 max(约 30 米, 约 10%)）才切换。
     * 候选只给出道路几何与路线长度，不推断入口可进楼、围挡或校界；不把楼栋中心到
     * 道路的直线当作可步行路线，只把额外吸附距离作为候选比较的代价项。
     */
    fun buildingRoutePlan(
        startX: Float, startY: Float, anchorX: Float, anchorY: Float,
        conservative: Boolean = true, maxSnapM: Float = 120f,
        confirmedEntranceX: Float? = null, confirmedEntranceY: Float? = null,
    ): NavBuildingRoutePlan {
        val anchorSnap = if (anchorX.isFinite() && anchorY.isFinite()) snapToNetwork(anchorX, anchorY, maxSnapM) else null
        // 楼栋候选与最近道路同层：先按目标层过滤边，再做路号去重、近邻半径与最多 5 条限制。
        val snaps = if (anchorSnap != null) {
            snapCandidates(anchorX, anchorY, maxSnapM, requiredBridge = network.edges[anchorSnap.edgeIndex].bridge)
        } else emptyList()
        val startSnap = if (startX.isFinite() && startY.isFinite()) snapToNetwork(startX, startY, maxSnapM) else null
        // 起点备选吸附同样先按最近吸附边所在层过滤；异层边不占名额，也不合并同路号的同层投影。
        val startCands = if (startSnap != null) {
            snapCandidates(startX, startY, maxSnapM, requiredBridge = network.edges[startSnap.edgeIndex].bridge)
        } else emptyList()
        val candidates = if (startSnap == null || startCands.isEmpty()) emptyList() else snaps.map { g ->
            val edge = network.edges[g.edgeIndex]
            val route = routeToCandidate(startCands, g, conservative)
            NavRoadCandidate(
                snap = g, roadId = edge.roadId, roadName = edge.name, highway = edge.highway,
                distanceToDestinationM = g.distanceM, route = route,
                deadEnd = (edge.u in nodeDegree.indices && nodeDegree[edge.u] == 1) ||
                    (edge.v in nodeDegree.indices && nodeDegree[edge.v] == 1),
            )
        }
        if (confirmedEntranceX != null && confirmedEntranceY != null) {
            val route = route(startX, startY, confirmedEntranceX, confirmedEntranceY, conservative, maxSnapM)
            return NavBuildingRoutePlan(route, candidates, chosenIndex = -1, confirmedEntrance = true)
        }
        if (candidates.isEmpty()) {
            val fallback = route(startX, startY, anchorX, anchorY, conservative, maxSnapM)
            return NavBuildingRoutePlan(fallback, emptyList(), chosenIndex = -1, confirmedEntrance = false)
        }
        val chosen = chooseBuildingCandidate(candidates)
        return NavBuildingRoutePlan(candidates[chosen].route, candidates, chosenIndex = chosen, confirmedEntrance = false)
    }

    /**
     * 固定终点候选的路线：优先最近起点吸附点；若其不可达，在同一近邻边界内尝试
     * 其他可达起点吸附点（例如起点最近道路吸附到孤立支路），取「路线 + 额外吸附」最优。
     */
    private fun routeToCandidate(startCands: List<NavSnap>, g: NavSnap, conservative: Boolean): NavRoute {
        val nearest = startCands.firstOrNull()
            ?: return NavRoute(NavRouteStatus.UNREACHABLE, reason = NavUnreachableReason.INVALID_INPUT, endSnap = g)
        val direct = chooseRoute(nearest, g, conservative)
        if (direct.ok || startCands.size == 1) return direct
        var best: NavRoute? = null
        var bestScore = Float.MAX_VALUE
        for (i in 1 until startCands.size) {
            val alt = startCands[i]
            val r = chooseRoute(alt, g, conservative)
            if (!r.ok) continue
            val score = r.lengthM + (alt.distanceM - nearest.distanceM).coerceAtLeast(0f)
            if (score < bestScore) {
                bestScore = score
                best = r
            }
        }
        return best ?: direct
    }

    /**
     * 候选择优（[candidates] 已按到楼栋锚点距离排序，第 0 条为最近道路）：
     * - 最近候选不可达：在可达候选中取「路线长度 + 额外吸附距离」最小者；全部不可达时保留最近候选的不可达结果；
     * - 最近候选可达：仅当另一可达候选的「路线长度 + 额外吸附距离」比最近候选少
     *   max(约 30 米, 约 10%) 以上时才切换，避免为微小收益来回改道。
     */
    private fun chooseBuildingCandidate(candidates: List<NavRoadCandidate>): Int {
        if (candidates.isEmpty()) return -1
        val nearest = candidates[0]
        val baseDistance = nearest.distanceToDestinationM
        if (!nearest.route.ok) {
            var best = -1
            var bestScore = Float.MAX_VALUE
            for (i in 1 until candidates.size) {
                val c = candidates[i]
                if (!c.route.ok) continue
                val score = c.route.lengthM + (c.distanceToDestinationM - baseDistance).coerceAtLeast(0f)
                if (score < bestScore) {
                    bestScore = score
                    best = i
                }
            }
            return if (best >= 0) best else 0
        }
        val baseScore = nearest.route.lengthM
        val minGain = maxOf(NAV_ROUTE_GAIN_MIN_M, baseScore * NAV_CANDIDATE_GAIN_RATIO)
        var best = 0
        var bestScore = baseScore
        for (i in 1 until candidates.size) {
            val c = candidates[i]
            if (!c.route.ok) continue
            val extraSnap = (c.distanceToDestinationM - baseDistance).coerceAtLeast(0f)
            val score = c.route.lengthM + extraSnap
            if (baseScore - score > minGain && score < bestScore) {
                bestScore = score
                best = i
            }
        }
        return best
    }

    private companion object {
        /** 未核实路口回退的最小里程收益：放宽最短路比保守路线少走超过 max(30m, 15%) 才采用并标记提示。 */
        const val NAV_ROUTE_GAIN_MIN_M = 30f
        const val NAV_ROUTE_GAIN_RATIO = 0.15f
        /** 楼栋候选切换的最小里程收益：比最近候选少走超过 max(30m, 10%)（含额外吸附距离）才切换。 */
        const val NAV_CANDIDATE_GAIN_RATIO = 0.10f
    }
    private fun NavRoute.withUnverifiedTransfer(): NavRoute = NavRoute(
        status = status, points = points, lengthM = lengthM, edges = edges,
        startSnap = startSnap, endSnap = endSnap, reason = reason,
        startSnapM = startSnapM, endSnapM = endSnapM,
        startX = startX, startY = startY, endX = endX, endY = endY,
        unverifiedTransfer = true,
    )
    fun routeBetweenSnaps(s: NavSnap, g: NavSnap, conservative: Boolean = true): NavRoute {
        if (s.edgeIndex == g.edgeIndex) {
            val e = network.edges[s.edgeIndex]
            val pts = ArrayList<Float>()
            e.subPolyline(s.offsetM, g.offsetM, pts)
            val len = kotlin.math.abs(g.offsetM - s.offsetM)
            val arr = pts.toFloatArray()
            return NavRoute(
                NavRouteStatus.SAME_EDGE, arr, len, listOf(s.edgeIndex), s, g,
                startX = arr.firstOrNull() ?: s.x, startY = arr.getOrNull(1) ?: s.y,
                endX = arr.dropLast(1).lastOrNull() ?: g.x, endY = arr.lastOrNull() ?: g.y,
            )
        }
        val se = network.edges[s.edgeIndex]
        val ge = network.edges[g.edgeIndex]
        val startCostU = s.offsetM
        val startCostV = se.trueLengthM - s.offsetM

        // 状态同时标识「节点、roadId、到达边桥梁属性」：同一 roadId 可含短地面边与长桥梁边，
        // 未核实节点的后继通行取决于到达边是否为桥梁；只按 (节点, roadId) 去重会让较便宜的地面
        // 到达覆盖桥梁到达，丢掉可行的桥面续行路径。
        fun stateKey(node: Int, road: Int, viaBridge: Boolean): Long =
            (node.toLong() shl 33) or ((if (viaBridge) 1L else 0L) shl 32) or (road.toLong() and 0xFFFFFFFFL)
        val dist = HashMap<Long, Float>(1024)
        val parentState = HashMap<Long, Long>()
        val parentEdge = HashMap<Long, Int>()
        val parentRootNode = HashMap<Long, Int>() // 根状态对应的起始节点（se 的 u 或 v）
        /** 到达该状态所用边的桥梁属性：用于在未核实节点隔离桥梁与地面/上下层。 */
        val arrivalBridge = HashMap<Long, Boolean>(1024)
        data class Item(val cost: Float, val node: Int, val road: Int, val key: Long)
        val pq = PriorityQueue<Item>(compareBy { it.cost })

        fun push(node: Int, road: Int, cost: Float, prev: Long?, edgeIdx: Int, rootNode: Int, viaBridge: Boolean) {
            val key = stateKey(node, road, viaBridge)
            val old = dist[key]
            if (old != null && old <= cost + 1e-5f) return
            dist[key] = cost
            arrivalBridge[key] = viaBridge
            if (prev == null) {
                parentState.remove(key)
                parentEdge.remove(key)
                parentRootNode[key] = rootNode
            } else {
                parentState[key] = prev
                parentEdge[key] = edgeIdx
            }
            pq.add(Item(cost, node, road, key))
        }

        push(se.u, se.roadId, startCostU, null, -1, se.u, se.bridge)
        if (se.v != se.u) push(se.v, se.roadId, startCostV, null, -1, se.v, se.bridge)
        else {
            // 自环极短边（正常已在数据阶段隔离）；仍保证两端状态
            val key = stateKey(se.u, se.roadId, se.bridge)
            if (dist[key]!! > startCostV) {
                dist[key] = startCostV
                arrivalBridge[key] = se.bridge
                parentRootNode[key] = se.v
                pq.add(Item(startCostV, se.u, se.roadId, key))
            }
        }

        var bestCost = Float.MAX_VALUE
        var bestKey = 0L
        var bestGoalNode = -1
        var bestGoalFromU = false
        val goalU = ge.u; val goalV = ge.v
        val goalViaU = g.offsetM // 从 ge.u 沿边到终点投影点
        val goalViaV = ge.trueLengthM - g.offsetM // 从 ge.v 沿边到终点投影点

        while (true) {
            val it = pq.poll() ?: break
            val cur = dist[it.key] ?: continue
            if (it.cost > cur + 1e-5f) continue
            if (it.cost >= bestCost) continue
            val node = network.nodes[it.node]
            val fromBridge = arrivalBridge[it.key] ?: false
            // 终点边入口同样受约束：未核实内部交叉不能从其它道路转入终点边；
            // 桥梁与地面/上下层在未核实节点始终隔离（放宽图也不互转）。
            val layerCompatible = node.allowTransfer || ge.bridge == fromBridge
            val canEnterGoal = when {
                conservative -> node.allowTransfer || (ge.roadId == it.road && ge.bridge == fromBridge)
                else -> layerCompatible
            }
            // 终点恰在节点上（零偏移）时不需要“沿终点边再走一段”，同层仍可直接到达；
            // 但也不能跳过桥面/地面兼容判断，否则桥面起点会“到达”同一节点的地面终点。
            val canReachGoalU = if (goalViaU <= 0.05f) layerCompatible else canEnterGoal
            val canReachGoalV = if (goalViaV <= 0.05f) layerCompatible else canEnterGoal
            if (it.node == goalU && canReachGoalU) {
                val total = it.cost + goalViaU
                if (total < bestCost) { bestCost = total; bestKey = it.key; bestGoalNode = goalU; bestGoalFromU = true }
            }
            if (it.node == goalV && canReachGoalV) {
                val total = it.cost + goalViaV
                if (total < bestCost) { bestCost = total; bestKey = it.key; bestGoalNode = goalV; bestGoalFromU = false }
            }
            val inc = network.incident[it.node]
            for (code in inc) {
                val eIdx = code ushr 1
                val side = code and 1
                val e = network.edges[eIdx]
                // 不立即原路回到起点所在边（绕圈无意义，且避免重复计费歧义）
                if (eIdx == s.edgeIndex) continue
                if (!node.allowTransfer) {
                    // 未核实节点：桥梁/地面（上下层）不互转；保守模式还要求同一原始道路直行。
                    if (e.bridge != fromBridge) continue
                    if (conservative && e.roadId != it.road) continue
                }
                val nextNode: Int
                val edgeCost: Float
                if (side == 0 && e.u == it.node) { nextNode = e.v; edgeCost = e.trueLengthM }
                else if (side == 1 && e.v == it.node) { nextNode = e.u; edgeCost = e.trueLengthM }
                else if (e.u == e.v && e.u == it.node) { nextNode = e.v; edgeCost = e.trueLengthM }
                else continue
                val ncost = it.cost + edgeCost
                if (ncost >= bestCost - 1e-5f) continue
                push(nextNode, e.roadId, ncost, it.key, eIdx, it.node, e.bridge)
            }
        }

        if (bestGoalNode < 0) {
            return NavRoute(NavRouteStatus.UNREACHABLE, reason = NavUnreachableReason.NOT_CONNECTED, startSnap = s, endSnap = g)
        }

        // 回溯边序列（从起点边出口节点到终点边入口节点）
        val chain = ArrayList<Int>()
        val nodesSeq = ArrayList<Int>()
        var curKey = bestKey
        var curNode = bestGoalNode
        nodesSeq.add(curNode)
        while (true) {
            val pe = parentEdge[curKey] ?: break
            chain.add(pe)
            val prev = parentState[curKey] ?: break
            val peEdge = network.edges[pe]
            curNode = if (peEdge.u == curNode && peEdge.v == curNode) curNode else if (peEdge.v == curNode) peEdge.u else peEdge.v
            nodesSeq.add(curNode)
            curKey = prev
        }
        chain.reverse(); nodesSeq.reverse()
        val rootNode = nodesSeq.first()
        val geom = ArrayList<Float>(128)
        // 起点部分：投影点 → 起点边出口节点
        val startPart = ArrayList<Float>()
        if (rootNode == se.u) se.subPolyline(s.offsetM, 0f, startPart)
        else se.subPolyline(s.offsetM, se.trueLengthM, startPart)
        geom.addAll(startPart)
        // 中间完整边（按行进方向）
        for (i in chain.indices) {
            val e = network.edges[chain[i]]
            val from = nodesSeq[i]
            val part = ArrayList<Float>()
            if (from == e.u) e.subPolyline(0f, e.trueLengthM, part) else e.subPolyline(e.trueLengthM, 0f, part)
            appendDedup(geom, part)
        }
        // 终点部分：终点边入口节点（bestGoalNode）→ 终点投影点
        val endPart = ArrayList<Float>()
        if (bestGoalFromU) ge.subPolyline(0f, g.offsetM, endPart)
        else ge.subPolyline(ge.trueLengthM, g.offsetM, endPart)
        appendDedup(geom, endPart)
        val arr = geom.toFloatArray()
        val edgeList = ArrayList<Int>(chain.size + 2)
        edgeList.add(s.edgeIndex)
        edgeList.addAll(chain)
        edgeList.add(g.edgeIndex)
        return NavRoute(
            NavRouteStatus.OK, arr, bestCost, edgeList, s, g,
            startX = arr.firstOrNull() ?: s.x, startY = arr.getOrNull(1) ?: s.y,
            endX = arr.dropLast(1).lastOrNull() ?: g.x, endY = arr.lastOrNull() ?: g.y,
        )
    }

    private fun appendDedup(dst: ArrayList<Float>, part: ArrayList<Float>) {
        var i = 0
        while (i + 1 < part.size) {
            val x = part[i]; val y = part[i + 1]
            val n = dst.size
            if (n < 2 || hypot(x - dst[n - 2], y - dst[n - 1]) > 1e-5f) {
                dst.add(x); dst.add(y)
            }
            i += 2
        }
    }
}
