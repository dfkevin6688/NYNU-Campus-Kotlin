package cn.nynu.campusdemo.feature.map

import java.util.PriorityQueue
import kotlin.math.hypot

/**
 * P4.6 室内通行图与路由（Debug 原型，不宣称真实室内定位/无障碍能力）。
 *
 * 证据与限制：
 *  - 走廊/大厅/房间/楼梯：室内多边形；门候选 = 房间与同层走廊/大厅边界最近点（推断，非真实门坐标）。
 *    door_sn 仅作房号/标识，不当作门坐标。
 *  - 同层路线只沿走廊/大厅内部网格路径点行走，房间仅经门候选接入走廊；房间中心必须位于自身多边形内，
 *    且房间中心→门候选线段必须位于房间内；禁止房间中心直连穿越无关房间、墙体或天井。
 *  - 楼梯跨层：相邻楼层楼梯间中心对齐 ≤2.5m 且楼翼兼容（空或同名）。
 *  - 电梯跨层：相邻楼层电梯点位 ≤5m 才能跨层，且电梯点位须能接入同层走廊/大厅网格。
 *  - 缺少证据的连接不生成；不可达返回明确原因，不伪造入口/竖井。
 */
enum class IndoorRouteStatus { OK, SAME_ROOM, UNREACHABLE }

enum class IndoorVerticalPreference(val label: String) { ANY("自动"), STAIRS("优先楼梯"), ELEVATOR("优先电梯") }

enum class IndoorEvidence(val label: String) {
    SHARED_BOUNDARY_DOOR("房间-走廊边界门候选"),
    CORRIDOR_INTERIOR("走廊内网格步行"),
    STAIRS_ALIGNED("相邻层楼梯间对齐"),
    ELEVATOR_ALIGNED("相邻层电梯点位对齐"),
    SAME_ROOM("同一房间"),
}

data class IndoorRoute(
    val status: IndoorRouteStatus,
    val reason: String? = null,
    val totalLengthM: Float = 0f,
    val segments: Map<Int, FloatArray> = emptyMap(),
    val steps: List<String> = emptyList(),
    val startLevel: Int? = null,
    val endLevel: Int? = null,
    val visitedLevels: List<Int> = emptyList(),
    val startLabel: String = "",
    val endLabel: String = "",
    val doorCandidatesUsed: Int = 0,
    val evidence: Set<IndoorEvidence> = emptySet(),
    /** Floor picker order follows the route from the start room to the end room. */
    val floorOrder: List<Int> = visitedLevels,
) {
    val ok: Boolean get() = status == IndoorRouteStatus.OK || status == IndoorRouteStatus.SAME_ROOM
    fun levelPolyline(level: Int): FloatArray? = segments[level]?.takeIf { it.size >= 4 }
}

/** 自动化可导航程度分析（22 组数据的运行时复核，不写回原始数据）。 */
data class IndoorNavigability(
    val rooms: Int = 0,
    val corridorOrHall: Int = 0,
    val doorCandidates: Int = 0,
    val corridorWaypoints: Int = 0,
    val stairsRooms: Int = 0,
    val elevatorPoints: Int = 0,
    val sameFloorReachableRooms: Int = 0,
    val crossFloorReachableRooms: Int = 0,
    val levelsReachable: Int = 0,
    val note: String = "",
) {
    val canLocateRooms: Boolean get() = rooms > 0
    val canSameFloorRoute: Boolean get() = sameFloorReachableRooms >= 2
    val canCrossFloorRoute: Boolean get() = crossFloorReachableRooms >= 2 && levelsReachable >= 2
    val hasVerticalEvidence: Boolean get() = stairsRooms > 0 || elevatorPoints > 0
}

object IndoorRouter {
    /** P4.6 室内路线 UI 开放范围：先两栋原型，逐步扩展至数据较完整的教学/图书馆楼栋。 */
    val ROUTE_UI_BUILDINGS: Set<Int> = setOf(5571, 5573, 5564, 5569, 5565, 5546, 10087, 5544)
    private const val BOUNDARY_DOOR_M = 0.6f
    private const val CORRIDOR_TOL_M = 0.18f
    private const val GRID_STEP_M = 1.25f
    private const val WP_LINK_M = 2.45f
    private const val DOOR_LINK_M = 2.6f
    private const val STAIRS_MATCH_M = 2.5f
    private const val ELEVATOR_MATCH_M = 5.0f
    private const val ELEVATOR_HUB_M = 2.6f
    private const val VERTICAL_COST_M = 4.2f
    private const val MAX_WAYPOINTS_PER_FLOOR = 900

    private enum class Kind { ROOM, DOOR, CORRIDOR, STAIRS, ELEVATOR }
    private enum class EdgeType { DOOR_ACCESS, CORRIDOR_MOVE, STAIRS_VERTICAL, ELEVATOR_VERTICAL }
    private class GNode(
        val level: Int, val x: Float, val y: Float, val kind: Kind,
        val roomKey: String = "", val label: String = "", val wing: String = "", val category: String = "",
    )
    private class GEdge(val to: Int, val cost: Float, val type: EdgeType, val evidence: IndoorEvidence)
    private class BuiltGraph(
        val nodes: List<GNode>, val adj: List<List<GEdge>>, val roomNode: Map<String, Int>,
        val doorCount: Int, val wpCount: Int, val stairsCount: Int, val elevatorCount: Int,
        val hubCount: Int, val roomsWithDoor: Set<Int>,
    )

    private fun isHub(cat: String) = cat == "corridor" || cat == "hall"

    private fun ringSegments(shape: MapShape): FloatArray {
        val out = ArrayList<Float>(64)
        for (poly in shape.polygons) {
            val ring = poly.rings.firstOrNull() ?: continue
            val n = ring.size / 2
            if (n < 2) continue
            for (i in 0 until n) {
                val j = (i + 1) % n
                out.add(ring[i * 2]); out.add(ring[i * 2 + 1])
                out.add(ring[j * 2]); out.add(ring[j * 2 + 1])
            }
        }
        return out.toFloatArray()
    }

    private fun shapeContains(shape: MapShape, x: Float, y: Float): Boolean {
        for (p in shape.polygons) if (p.contains(x, y)) return true
        return false
    }

    private fun ptSeg(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val vx = bx - ax; val vy = by - ay
        val l2 = vx * vx + vy * vy
        if (l2 <= 1e-10f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * vx + (py - ay) * vy) / l2).coerceIn(0f, 1f)
        return hypot(px - (ax + vx * t), py - (ay + vy * t))
    }

    private fun projT(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val vx = bx - ax; val vy = by - ay
        val l2 = vx * vx + vy * vy
        if (l2 <= 1e-10f) return 0f
        return (((px - ax) * vx + (py - ay) * vy) / l2).coerceIn(0f, 1f)
    }

    /** 两形状边界最近点：返回 [dist, aX,aY, bX,bY]。 */
    private fun closestBoundary(a: FloatArray, b: FloatArray, limit: Float): FloatArray? {
        var best = limit + 1f
        var ax0 = 0f; var ay0 = 0f; var bx0 = 0f; var by0 = 0f
        var i = 0
        while (i + 3 < a.size) {
            val ax = a[i]; val ay = a[i + 1]; val ax2 = a[i + 2]; val ay2 = a[i + 3]
            var j = 0
            while (j + 3 < b.size) {
                val cx = b[j]; val cy = b[j + 1]; val cx2 = b[j + 2]; val cy2 = b[j + 3]
                val d1 = ptSeg(ax, ay, cx, cy, cx2, cy2)
                if (d1 < best) {
                    val t = projT(ax, ay, cx, cy, cx2, cy2)
                    best = d1; ax0 = ax; ay0 = ay; bx0 = cx + (cx2 - cx) * t; by0 = cy + (cy2 - cy) * t
                }
                val d2 = ptSeg(ax2, ay2, cx, cy, cx2, cy2)
                if (d2 < best) {
                    val t = projT(ax2, ay2, cx, cy, cx2, cy2)
                    best = d2; ax0 = ax2; ay0 = ay2; bx0 = cx + (cx2 - cx) * t; by0 = cy + (cy2 - cy) * t
                }
                val d3 = ptSeg(cx, cy, ax, ay, ax2, ay2)
                if (d3 < best) {
                    val t = projT(cx, cy, ax, ay, ax2, ay2)
                    best = d3; ax0 = cx; ay0 = cy; bx0 = ax + (ax2 - ax) * t; by0 = ay + (ay2 - ay) * t
                }
                val d4 = ptSeg(cx2, cy2, ax, ay, ax2, ay2)
                if (d4 < best) {
                    val t = projT(cx2, cy2, ax, ay, ax2, ay2)
                    best = d4; ax0 = cx2; ay0 = cy2; bx0 = ax + (ax2 - ax) * t; by0 = ay + (ay2 - ay) * t
                }
                j += 4
            }
            i += 4
        }
        return if (best <= limit) floatArrayOf(best, ax0, ay0, bx0, by0) else null
    }

    /** 线段是否全程位于可走区域内部或边界容差内（用于走廊/大厅网格与门接入校验）。 */
    private fun segmentInside(shapes: List<MapShape>, ax: Float, ay: Float, bx: Float, by: Float, tol: Float, skipEnds: Float = 0.08f): Boolean {
        val len = hypot(bx - ax, by - ay)
        if (len < 1e-4f) return true
        val steps = maxOf(3, kotlin.math.ceil(len / 0.35f).toInt())
        val shapeSegs = shapes.map { ringSegments(it) }
        for (k in 0..steps) {
            val t = k.toFloat() / steps
            if (t < skipEnds || t > 1f - skipEnds) continue
            val x = ax + (bx - ax) * t; val y = ay + (by - ay) * t
            var ok = false
            for (si in shapes.indices) {
                if (shapeContains(shapes[si], x, y)) { ok = true; break }
                if (tol > 0f) {
                    val segs = shapeSegs[si]
                    var i = 0
                    while (i + 3 < segs.size) {
                        if (ptSeg(x, y, segs[i], segs[i + 1], segs[i + 2], segs[i + 3]) <= tol) { ok = true; break }
                        i += 4
                    }
                    if (ok) break
                }
            }
            if (!ok) return false
        }
        return true
    }

    private fun wingCompatible(a: String, b: String): Boolean {
        val aa = a.trim(); val bb = b.trim()
        return aa.isEmpty() || bb.isEmpty() || aa == bb
    }

    private fun roomKeyOf(level: Int, room: IndoorRoom): String = room.key.ifBlank { "$level#${room.id}" }

    private fun buildGraph(floors: Map<Int, IndoorFloor>): BuiltGraph {
        val nodes = ArrayList<GNode>()
        val adj = ArrayList<ArrayList<GEdge>>()
        val roomNode = HashMap<String, Int>()
        val roomsWithDoor = HashSet<Int>()
        var doorCount = 0; var wpCount = 0; var stairsCount = 0; var elevatorCount = 0; var hubCount = 0
        fun addNode(n: GNode): Int { nodes.add(n); adj.add(ArrayList()); return nodes.size - 1 }
        fun addEdge(a: Int, b: Int, cost: Float, type: EdgeType, ev: IndoorEvidence) {
            adj[a].add(GEdge(b, cost, type, ev)); adj[b].add(GEdge(a, cost, type, ev))
        }
        val levels = floors.keys.sorted()
        val floorHubShapes = HashMap<Int, List<MapShape>>()
        val floorRoomNodes = HashMap<Int, ArrayList<Pair<Int, IndoorRoom>>>()
        // 1) 房间/楼梯/电梯房间节点与走廊图形
        for (level in levels) {
            val floor = floors[level] ?: continue
            val hubs = ArrayList<MapShape>()
            val roomList = ArrayList<Pair<Int, IndoorRoom>>()
            for (room in floor.rooms) {
                val cat = room.category
                if (cat == "wallst" || cat == "balcony" || cat == "fjothers") continue
                if (isHub(cat)) { hubs.add(room.shape); hubCount++; continue }
                val key = roomKeyOf(level, room)
                if (roomNode.containsKey(key)) continue
                val kind = when (cat) { "stairs" -> Kind.STAIRS; "elevator" -> Kind.ELEVATOR; else -> Kind.ROOM }
                val idx = addNode(GNode(level, room.centerX, room.centerY, kind, key, room.name.ifBlank { room.rawName }, room.wing, cat))
                roomNode[key] = idx
                roomList.add(idx to room)
                if (kind == Kind.STAIRS) stairsCount++
                if (kind == Kind.ELEVATOR) elevatorCount++
            }
            floorHubShapes[level] = hubs
            floorRoomNodes[level] = roomList
        }
        // 2) 每层：走廊网格、门候选、电梯点位
        for (level in levels) {
            val floor = floors[level] ?: continue
            val hubs = floorHubShapes[level].orEmpty()
            val rooms = floorRoomNodes[level].orEmpty()
            if (hubs.isEmpty()) continue
            val corridorNodes = ArrayList<Int>()
            // 2.1 走廊/大厅内部网格路径点
            var wpThisFloor = 0
            for (shape in hubs) {
                val b = shape.bounds
                if (!b.isValid) continue
                var y = b.minY + GRID_STEP_M * 0.5f
                while (y < b.maxY && wpThisFloor < MAX_WAYPOINTS_PER_FLOOR) {
                    var x = b.minX + GRID_STEP_M * 0.5f
                    while (x < b.maxX && wpThisFloor < MAX_WAYPOINTS_PER_FLOOR) {
                        if (shapeContains(shape, x, y)) {
                            // 邻近已有路径点去重（相邻多边形/重叠边界）
                            val dup = corridorNodes.any { idx -> hypot(nodes[idx].x - x, nodes[idx].y - y) < GRID_STEP_M * 0.45f }
                            if (!dup) {
                                val idx = addNode(GNode(level, x, y, Kind.CORRIDOR))
                                corridorNodes.add(idx); wpCount++; wpThisFloor++
                                // 连接已存在且距离可达的邻近路径点（校验线段在走廊/大厅区域内）
                                for (j in corridorNodes.indices) {
                                    val other = corridorNodes[j]
                                    if (other == idx) continue
                                    val d = hypot(nodes[other].x - x, nodes[other].y - y)
                                    if (d <= WP_LINK_M && segmentInside(hubs, x, y, nodes[other].x, nodes[other].y, CORRIDOR_TOL_M, skipEnds = 0.08f)) {
                                        addEdge(idx, other, d, EdgeType.CORRIDOR_MOVE, IndoorEvidence.CORRIDOR_INTERIOR)
                                    }
                                }
                            }
                        }
                        x += GRID_STEP_M
                    }
                    y += GRID_STEP_M
                }
            }
            // 2.2 门候选：房间 ↔ 走廊/大厅边界最近点 → 走廊网格
            for ((roomIdx, room) in rooms) {
                val roomSegs = ringSegments(room.shape)
                val cx = room.centerX; val cy = room.centerY
                // 检查房间中心是否实际位于自身多边形内部（凹形/坏几何不生成通路）
                val centerInside = shapeContains(room.shape, cx, cy)
                var best: FloatArray? = null
                for (hub in hubs) {
                    val hit = closestBoundary(roomSegs, ringSegments(hub), BOUNDARY_DOOR_M)
                    if (hit != null && (best == null || hit[0] < best[0])) best = hit
                }
                if (!centerInside || best == null) continue
                val dx = (best[1] + best[3]) / 2f; val dy = (best[2] + best[4]) / 2f
                // 房间中心 → 门候选必须全程在房间内（不允许斜穿墙/越界）
                if (!segmentInside(listOf(room.shape), cx, cy, dx, dy, 0f, skipEnds = 0.04f)) continue
                val doorIdx = addNode(GNode(level, dx, dy, Kind.DOOR, room.key, "门候选"))
                doorCount++
                val roomToDoor = hypot(dx - cx, dy - cy)
                addEdge(roomIdx, doorIdx, roomToDoor, EdgeType.DOOR_ACCESS, IndoorEvidence.SHARED_BOUNDARY_DOOR)
                // 门候选 → 附近走廊网格（最多 4 条可见连接，线段需在走廊/大厅区域内）
                val cand = corridorNodes.map { it to hypot(nodes[it].x - dx, nodes[it].y - dy) }
                    .filter { it.second <= DOOR_LINK_M }.sortedBy { it.second }
                var linked = 0
                for ((wpIdx, dist) in cand) {
                    if (linked >= 4) break
                    if (segmentInside(hubs, dx, dy, nodes[wpIdx].x, nodes[wpIdx].y, CORRIDOR_TOL_M, skipEnds = 0.06f)) {
                        addEdge(doorIdx, wpIdx, dist, EdgeType.DOOR_ACCESS, IndoorEvidence.SHARED_BOUNDARY_DOOR)
                        linked++
                    }
                }
                if (linked > 0) roomsWithDoor.add(roomIdx)
            }
            // 2.3 电梯点位（原始 highway=elevator 点）：去重并接入同层最近走廊网格
            val seenPoints = ArrayList<Pair<Float, Float>>()
            for (p in floor.elevators) {
                if (seenPoints.any { hypot(it.first - p.first, it.second - p.second) < 0.5f }) continue
                seenPoints.add(p)
                val near = corridorNodes.map { it to hypot(nodes[it].x - p.first, nodes[it].y - p.second) }
                    .filter { it.second <= ELEVATOR_HUB_M }.sortedBy { it.second }
                val visible = near.firstOrNull { segmentInside(hubs, p.first, p.second, nodes[it.first].x, nodes[it.first].y, CORRIDOR_TOL_M, skipEnds = 0.06f) }
                val eIdx = addNode(GNode(level, p.first, p.second, Kind.ELEVATOR, "E:$level", "电梯"))
                elevatorCount++
                if (visible != null) addEdge(eIdx, visible.first, visible.second, EdgeType.DOOR_ACCESS, IndoorEvidence.ELEVATOR_ALIGNED)
            }
        }
        // 3) 跨层：仅相邻楼层；楼梯间/电梯点对齐且楼翼兼容
        for (k in 0 until levels.size - 1) {
            val la = levels[k]; val lb = levels[k + 1]
            val stairsA = nodes.indices.filter { nodes[it].level == la && nodes[it].kind == Kind.STAIRS }
            val stairsB = nodes.indices.filter { nodes[it].level == lb && nodes[it].kind == Kind.STAIRS }
            for (a in stairsA) {
                val b = stairsB.filter { wingCompatible(nodes[a].wing, nodes[it].wing) }
                    .minByOrNull { hypot(nodes[it].x - nodes[a].x, nodes[it].y - nodes[a].y) } ?: continue
                if (hypot(nodes[b].x - nodes[a].x, nodes[b].y - nodes[a].y) <= STAIRS_MATCH_M) {
                    addEdge(a, b, VERTICAL_COST_M, EdgeType.STAIRS_VERTICAL, IndoorEvidence.STAIRS_ALIGNED)
                }
            }
            val elevA = nodes.indices.filter { nodes[it].level == la && nodes[it].kind == Kind.ELEVATOR }
            val elevB = nodes.indices.filter { nodes[it].level == lb && nodes[it].kind == Kind.ELEVATOR }
            for (a in elevA) {
                val b = elevB.minByOrNull { hypot(nodes[it].x - nodes[a].x, nodes[it].y - nodes[a].y) } ?: continue
                if (hypot(nodes[b].x - nodes[a].x, nodes[b].y - nodes[a].y) <= ELEVATOR_MATCH_M) {
                    addEdge(a, b, VERTICAL_COST_M, EdgeType.ELEVATOR_VERTICAL, IndoorEvidence.ELEVATOR_ALIGNED)
                }
            }
        }
        return BuiltGraph(nodes, adj, roomNode, doorCount, wpCount, stairsCount, elevatorCount, hubCount, roomsWithDoor)
    }

    private data class SearchResult(
        val found: Boolean, val cost: Float = Float.MAX_VALUE, val path: List<Int> = emptyList(),
        val edges: List<EdgeType> = emptyList(), val evidence: Set<IndoorEvidence> = emptySet(),
    )

    private fun search(g: BuiltGraph, start: Int, end: Int, pref: IndoorVerticalPreference): SearchResult {
        val n = g.nodes.size
        val dist = FloatArray(n) { Float.MAX_VALUE }
        val prev = IntArray(n) { -1 }
        val prevType = arrayOfNulls<EdgeType>(n)
        val pq = PriorityQueue<Int>(compareBy { dist[it] })
        dist[start] = 0f; pq.add(start)
        while (pq.isNotEmpty()) {
            val u = pq.poll()
            if (u == end) break
            for (e in g.adj[u]) {
                if (pref == IndoorVerticalPreference.ELEVATOR && e.type == EdgeType.STAIRS_VERTICAL) continue
                if (pref == IndoorVerticalPreference.STAIRS && e.type == EdgeType.ELEVATOR_VERTICAL) continue
                val nd = dist[u] + e.cost
                if (nd < dist[e.to]) {
                    dist[e.to] = nd; prev[e.to] = u; prevType[e.to] = e.type; pq.add(e.to)
                }
            }
        }
        if (dist[end] >= Float.MAX_VALUE) return SearchResult(false)
        val path = ArrayList<Int>(); val types = ArrayList<EdgeType>()
        var cur = end
        while (cur != -1) {
            path.add(cur)
            val pe = prevType[cur]
            if (prev[cur] != -1 && pe != null) types.add(pe)
            cur = prev[cur]
        }
        path.reverse(); types.reverse()
        val ev = HashSet<IndoorEvidence>()
        for (i in 1 until path.size) {
            val a = path[i - 1]; val b = path[i]
            g.adj[a].firstOrNull { it.to == b }?.let { ev.add(it.evidence) }
        }
        return SearchResult(true, dist[end], path, types, ev)
    }

    fun route(
        floors: Map<Int, IndoorFloor>, fromKey: String, toKey: String,
        preference: IndoorVerticalPreference = IndoorVerticalPreference.ANY,
    ): IndoorRoute {
        if (floors.isEmpty()) return IndoorRoute(IndoorRouteStatus.UNREACHABLE, "暂无室内平面数据")
        val g = buildGraph(floors)
        val sIdx = g.roomNode[fromKey] ?: return IndoorRoute(IndoorRouteStatus.UNREACHABLE, "未找到起点房间")
        val eIdx = g.roomNode[toKey] ?: return IndoorRoute(IndoorRouteStatus.UNREACHABLE, "未找到终点房间")
        val sN = g.nodes[sIdx]; val eN = g.nodes[eIdx]
        if (sIdx == eIdx) {
            return IndoorRoute(
                IndoorRouteStatus.SAME_ROOM, null, 0f, emptyMap(), listOf("已在 ${sN.label}"),
                sN.level, eN.level, listOf(sN.level), sN.label, eN.label, 0, setOf(IndoorEvidence.SAME_ROOM),
            )
        }
        if (g.hubCount == 0) {
            return IndoorRoute(IndoorRouteStatus.UNREACHABLE, "缺少走廊/大厅面，无法确认同层通路",
                startLevel = sN.level, endLevel = eN.level, startLabel = sN.label, endLabel = eN.label)
        }
        val res = search(g, sIdx, eIdx, preference)
        if (!res.found) {
            val prefNote = when (preference) {
                IndoorVerticalPreference.ELEVATOR -> "未确认可用电梯停靠连接（或缺少同层走廊通路）"
                IndoorVerticalPreference.STAIRS -> "缺少可靠楼梯/走廊连接（或缺少同层走廊通路）"
                else -> "缺少可靠连接证据（走廊/门候选/楼梯/电梯）"
            }
            return IndoorRoute(
                IndoorRouteStatus.UNREACHABLE, prefNote, startLevel = sN.level, endLevel = eN.level,
                startLabel = sN.label, endLabel = eN.label,
            )
        }
        // 分楼层折线：同层沿 房间中心→门候选→走廊网格→...→终点门候选→房间中心；跨层不画直线
        val perLevel = LinkedHashMap<Int, ArrayList<Float>>()
        val steps = ArrayList<String>()
        steps.add("从 ${sN.label} 出发")
        var doorsUsed = 0
        for (i in res.path.indices) {
            val node = g.nodes[res.path[i]]
            if (i == 0) {
                addPoint(perLevel, node)
                continue
            }
            val prev = g.nodes[res.path[i - 1]]
            val type = res.edges[i - 1]
            when (type) {
                EdgeType.STAIRS_VERTICAL -> steps.add("经楼梯从 ${floorName(prev.level)} 到 ${floorName(node.level)}")
                EdgeType.ELEVATOR_VERTICAL -> steps.add("乘电梯从 ${floorName(prev.level)} 到 ${floorName(node.level)}")
                else -> Unit
            }
            if (node.kind == Kind.DOOR) doorsUsed++
            addPoint(perLevel, node)
        }
        steps.add("到达 ${eN.label}（${floorName(eN.level)}）")
        if (preference == IndoorVerticalPreference.ELEVATOR && res.edges.none { it == EdgeType.ELEVATOR_VERTICAL }) {
            steps.add("提示：未使用电梯（当前无跨层或电梯偏好未命中）")
        }
        val segs = LinkedHashMap<Int, FloatArray>()
        for ((lv, list) in perLevel) if (list.size >= 4) segs[lv] = list.toFloatArray()
        val floorOrder = perLevel.keys.toList()
        return IndoorRoute(
            IndoorRouteStatus.OK, null, res.cost, segs, steps.distinct(),
            sN.level, eN.level, floorOrder.sorted(),
            sN.label, eN.label, doorsUsed, res.evidence, floorOrder,
        )
    }

    private fun addPoint(perLevel: LinkedHashMap<Int, ArrayList<Float>>, node: GNode) {
        val arr = perLevel.getOrPut(node.level) { ArrayList() }
        if (arr.isEmpty() || hypot(node.x - arr[arr.size - 2], node.y - arr[arr.size - 1]) > 0.05f) {
            arr.add(node.x); arr.add(node.y)
        }
    }

    private fun floorName(level: Int): String = if (level < 0) "地下${-level}层" else "${level + 1}楼"

    /** 自动化分析：定位/同层/跨层/仅平面展示/需补数据。 */
    fun analyze(floors: Map<Int, IndoorFloor>): IndoorNavigability {
        if (floors.isEmpty()) return IndoorNavigability(note = "无室内数据")
        val g = buildGraph(floors)
        val n = g.nodes.size
        var sameFloor = 0; var crossFloor = 0; val crossLevels = HashSet<Int>()
        // 同层连通：仅沿非跨层边求连通分量，含门候选/走廊且含房间的分量才计入同层可达房间
        val seenSame = BooleanArray(n)
        for (s in 0 until n) {
            if (seenSame[s]) continue
            val q = ArrayDeque<Int>(); q.add(s); seenSame[s] = true
            var cnt = 0; var hasConnector = false
            while (q.isNotEmpty()) {
                val u = q.removeFirst()
                if (g.nodes[u].kind == Kind.ROOM) cnt++
                if (g.nodes[u].kind == Kind.DOOR || g.nodes[u].kind == Kind.CORRIDOR) hasConnector = true
                for (e in g.adj[u]) {
                    val vertical = e.type == EdgeType.STAIRS_VERTICAL || e.type == EdgeType.ELEVATOR_VERTICAL
                    if (!vertical && !seenSame[e.to]) { seenSame[e.to] = true; q.add(e.to) }
                }
            }
            if (hasConnector) sameFloor += cnt
        }
        // 跨层连通：全图 BFS 含垂直边
        val seen = BooleanArray(n)
        for (s in 0 until n) {
            if (seen[s]) continue
            val q = ArrayDeque<Int>(); q.add(s); seen[s] = true
            val comp = ArrayList<Int>()
            while (q.isNotEmpty()) {
                val u = q.removeFirst(); comp.add(u)
                for (e in g.adj[u]) if (!seen[e.to]) { seen[e.to] = true; q.add(e.to) }
            }
            val levels = comp.map { g.nodes[it].level }.distinct()
            if (levels.size >= 2) {
                crossFloor += comp.count { g.nodes[it].kind == Kind.ROOM }
                crossLevels.addAll(levels)
            }
        }
        val rooms = g.nodes.count { it.kind == Kind.ROOM }
        val note = when {
            rooms == 0 -> "无可定位房间"
            g.hubCount == 0 -> "仅能展示平面/定位房间，缺少走廊面无法确认同层通路"
            !g.nodes.any { it.kind == Kind.STAIRS || it.kind == Kind.ELEVATOR } -> "可同层原型，缺少楼梯/电梯要素"
            crossFloor < 2 -> "仅同层路线有证据，跨层连接不足"
            else -> "同层/候选跨层原型可用（需现场核验）"
        }
        return IndoorNavigability(
            rooms = rooms, corridorOrHall = g.hubCount, doorCandidates = g.doorCount,
            corridorWaypoints = g.wpCount, stairsRooms = g.stairsCount, elevatorPoints = g.elevatorCount,
            sameFloorReachableRooms = sameFloor, crossFloorReachableRooms = crossFloor,
            levelsReachable = crossLevels.size, note = note,
        )
    }

    /** 供 UI 选择房号：教室/实验室/阅览/办公/自习等有名称房间。 */
    fun selectableRooms(floors: Map<Int, IndoorFloor>): List<IndoorRoom> {
        val cats = setOf(
            "classroom", "wisdom_classroom", "multi_media_Classroom", "laboratory", "reading_room",
            "office", "staff_room", "study", "conference", "reference", "stack", "activity", "duty",
            "management", "scientific", "business",
        )
        return floors.toSortedMap().values.flatMap { f ->
            f.rooms.filter { r -> r.key.isNotBlank() && r.name.isNotBlank() && r.category in cats }
        }
    }
}
