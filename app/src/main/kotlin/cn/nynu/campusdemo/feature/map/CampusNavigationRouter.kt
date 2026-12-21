package cn.nynu.campusdemo.feature.map

import java.util.PriorityQueue
import kotlin.math.hypot

/**
 * P4.1 离线路由：路网空间吸附（点到最近可通行边）、边内临时插入起终点、Dijkstra 最短路。
 *
 * - 坐标均为地面局部米制（不做屋顶抬升）。
 * - 几何候选图（conservative=false）：节点可任意转向；
 *   保守步行图（conservative=true）：[NavNode.allowTransfer]=false 的未核实内部交叉只允许沿同一原始道路直行。
 * - 不做直线穿越建筑/水体的捷径：路径只能由真实路网边组成。
 * - 路网未连通时返回 UNREACHABLE（不强行吸附、不虚构连接）。
 */
internal class NavRouter(val network: NavNetwork) {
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
     * 点位附近的多条道路候选：按路源（roadId）各取最近投影，返回距最近道路不超过
     * nearest + spreadM 的若干条（默认最多 5 条）。仅用于楼栋终点的候选对比与诊断，
     * 单点选点仍沿用 [snapToNetwork] 的最近边吸附。
     */
    fun snapCandidates(
        x: Float, y: Float, maxDistanceM: Float = 120f,
        spreadM: Float = 10f, maxCandidates: Int = 5,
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
        return chooseRoute(s, g, conservative)
    }

    /**
     * 单条起终点吸附对之间的路线选择：保守图默认禁转；仅当保守路线不可达，或比最短路
     * 多出 max(25%, 250m) 以上时，才回退到含未核实路口转向的最短路并标记提示。
     */
    private fun chooseRoute(s: NavSnap, g: NavSnap, conservative: Boolean): NavRoute {
        if (!conservative) return routeBetweenSnaps(s, g, false)
        val strict = routeBetweenSnaps(s, g, true)
        val relaxed = routeBetweenSnaps(s, g, false)
        if (!relaxed.ok) return strict
        val allowedM = maxOf(relaxed.lengthM * 1.25f, relaxed.lengthM + 250f)
        if (strict.ok && strict.lengthM <= allowedM) return strict
        return relaxed.withUnverifiedTransfer()
    }

    /**
     * 楼栋终点规划：保留多个附近道路候选（诊断/提示），已确认入口优先；
     * 未确认入口时默认仍按最近道路候选生成路线，不因其他候选更短而自动切换。
     * 候选只给出道路几何与路线长度，不推断入口可进楼、围挡或校界。
     */
    fun buildingRoutePlan(
        startX: Float, startY: Float, anchorX: Float, anchorY: Float,
        conservative: Boolean = true, maxSnapM: Float = 120f,
        confirmedEntranceX: Float? = null, confirmedEntranceY: Float? = null,
    ): NavBuildingRoutePlan {
        val snaps = if (anchorX.isFinite() && anchorY.isFinite()) {
            snapCandidates(anchorX, anchorY, maxSnapM)
        } else emptyList()
        val startSnap = if (startX.isFinite() && startY.isFinite()) snapToNetwork(startX, startY, maxSnapM) else null
        val candidates = if (startSnap == null) emptyList() else snaps.map { g ->
            val edge = network.edges[g.edgeIndex]
            val route = chooseRoute(startSnap, g, conservative)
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
        val nearest = snaps.first()
        val chosen = candidates.indexOfFirst {
            it.snap.edgeIndex == nearest.edgeIndex && it.snap.offsetM == nearest.offsetM
        }.coerceAtLeast(0)
        return NavBuildingRoutePlan(candidates[chosen].route, candidates, chosenIndex = chosen, confirmedEntrance = false)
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

        fun stateKey(node: Int, road: Int): Long = (node.toLong() shl 32) or (road.toLong() and 0xFFFFFFFFL)
        val dist = HashMap<Long, Float>(1024)
        val parentState = HashMap<Long, Long>()
        val parentEdge = HashMap<Long, Int>()
        val parentRootNode = HashMap<Long, Int>() // 根状态对应的起始节点（se 的 u 或 v）
        data class Item(val cost: Float, val node: Int, val road: Int, val key: Long)
        val pq = PriorityQueue<Item>(compareBy { it.cost })

        fun push(node: Int, road: Int, cost: Float, prev: Long?, edgeIdx: Int, rootNode: Int) {
            val key = stateKey(node, road)
            val old = dist[key]
            if (old != null && old <= cost + 1e-5f) return
            dist[key] = cost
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

        push(se.u, se.roadId, startCostU, null, -1, se.u)
        if (se.v != se.u) push(se.v, se.roadId, startCostV, null, -1, se.v)
        else {
            // 自环极短边（正常已在数据阶段隔离）；仍保证两端状态
            val key = stateKey(se.u, se.roadId)
            if (dist[key]!! > startCostV) {
                dist[key] = startCostV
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

        while (pq.isNotEmpty()) {
            val it = pq.poll()
            val cur = dist[it.key] ?: continue
            if (it.cost > cur + 1e-5f) continue
            if (it.cost >= bestCost) continue
            val node = network.nodes[it.node]
            // 终点边入口同样受保守图约束：未核实内部交叉不能从其它道路转入终点边（终点恰在节点上除外）
            val canEnterGoal = !conservative || node.allowTransfer || ge.roadId == it.road
            if (it.node == goalU && (goalViaU <= 0.05f || canEnterGoal)) {
                val total = it.cost + goalViaU
                if (total < bestCost) { bestCost = total; bestKey = it.key; bestGoalNode = goalU; bestGoalFromU = true }
            }
            if (it.node == goalV && (goalViaV <= 0.05f || canEnterGoal)) {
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
                if (conservative && !node.allowTransfer && e.roadId != it.road) continue
                val nextNode: Int
                val edgeCost: Float
                if (side == 0 && e.u == it.node) { nextNode = e.v; edgeCost = e.trueLengthM }
                else if (side == 1 && e.v == it.node) { nextNode = e.u; edgeCost = e.trueLengthM }
                else if (e.u == e.v && e.u == it.node) { nextNode = e.v; edgeCost = e.trueLengthM }
                else continue
                val ncost = it.cost + edgeCost
                if (ncost >= bestCost - 1e-5f) continue
                push(nextNode, e.roadId, ncost, it.key, eIdx, it.node)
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
