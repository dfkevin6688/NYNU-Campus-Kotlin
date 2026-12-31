package cn.nynu.campusdemo.feature.map

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot

/**
 * P4.1 离线步行路网数据模型（v2）。
 *
 * 来源：本机生成目录 campus-map/navigation-v2.json（公开 GeoJSON 复建，未现场核验）。
 * 坐标：与 App 地图一致的校园局部米制（东 x、北 y），不使用屋顶抬升。
 * 数据异常/缺失时解析返回 null，上层禁用导航原型并保留基础地图功能。
 */
const val NAV_WALK_SPEED_MPS = 1.25f
const val NAV_EDGE_FLAG_BRIDGE = 1
const val NAV_EDGE_FLAG_ONEWAY_RAW = 2

data class NavNode(
    val x: Float,
    val y: Float,
    /** 保守步行图：未经核实的内部交叉为 false（只沿同一条原始道路直行，不换路转向）。 */
    val allowTransfer: Boolean,
)

class NavEdge(
    val index: Int,
    val u: Int,
    val v: Int,
    val roadId: Int,
    val lengthM: Float,
    val bridge: Boolean,
    val onewayRaw: Boolean,
    val highway: String,
    val name: String,
    /** 扁平坐标 [x0,y0,x1,y1,...]，局部米制（保留原始折线几何与方向）。 */
    val points: FloatArray,
) {
    val cum: FloatArray = FloatArray(points.size / 2)

    init {
        var acc = 0f
        for (i in 1 until points.size / 2) {
            val dx = points[i * 2] - points[(i - 1) * 2]
            val dy = points[i * 2 + 1] - points[(i - 1) * 2 + 1]
            acc += hypot(dx, dy)
            cum[i] = acc
        }
    }

    val trueLengthM: Float get() = if (cum.isEmpty()) 0f else cum[cum.size - 1]

    fun pointAt(offsetM: Float): FloatArray {
        val n = points.size / 2
        if (n == 0) return floatArrayOf(0f, 0f)
        if (offsetM <= 0f) return floatArrayOf(points[0], points[1])
        if (offsetM >= trueLengthM) return floatArrayOf(points[(n - 1) * 2], points[(n - 1) * 2 + 1])
        var lo = 0; var hi = n - 1
        while (lo + 1 < hi) {
            val mid = (lo + hi) / 2
            if (cum[mid] <= offsetM) lo = mid else hi = mid
        }
        val seg = cum[hi] - cum[lo]
        val t = if (seg <= 1e-6f) 0f else (offsetM - cum[lo]) / seg
        return floatArrayOf(
            points[lo * 2] + (points[hi * 2] - points[lo * 2]) * t,
            points[lo * 2 + 1] + (points[hi * 2 + 1] - points[lo * 2 + 1]) * t,
        )
    }

    /** 子折线（s0→s1；s1<s0 时自动反向），扁平坐标。 */
    fun subPolyline(s0: Float, s1: Float, out: ArrayList<Float> = ArrayList()) {
        val a = s0.coerceIn(0f, trueLengthM)
        val b = s1.coerceIn(0f, trueLengthM)
        val forward = b >= a
        val lo = if (forward) a else b
        val hi = if (forward) b else a
        val n = points.size / 2
        val tmp = ArrayList<Float>(16)
        val p0 = pointAt(lo)
        tmp.add(p0[0]); tmp.add(p0[1])
        for (i in 0 until n) {
            val c = cum[i]
            if (c > lo + 1e-4f && c < hi - 1e-4f) {
                if (tmp.isEmpty() || hypot(points[i * 2] - tmp[tmp.size - 2], points[i * 2 + 1] - tmp[tmp.size - 1]) > 1e-5f) {
                    tmp.add(points[i * 2]); tmp.add(points[i * 2 + 1])
                }
            }
        }
        val p1 = pointAt(hi)
        if (tmp.isEmpty() || hypot(p1[0] - tmp[tmp.size - 2], p1[1] - tmp[tmp.size - 1]) > 1e-5f) {
            tmp.add(p1[0]); tmp.add(p1[1])
        }
        if (forward) {
            out.addAll(tmp)
        } else {
            var i = tmp.size - 2
            while (i >= 0) {
                out.add(tmp[i]); out.add(tmp[i + 1]); i -= 2
            }
        }
    }
}

class NavNetwork(
    val version: String,
    val status: String,
    val originLon: Double,
    val originLat: Double,
    val kx: Float,
    val ky: Float,
    val nodes: Array<NavNode>,
    val edges: List<NavEdge>,
    /** 每节点入射边：edgeIndex * 2 + side（0=u 端，1=v 端）。 */
    val incident: Array<IntArray>,
) {
    val nodeCount: Int get() = nodes.size
    val edgeCount: Int get() = edges.size

    companion object {
        /** 无效/损坏返回 null；不抛异常给界面。 */
        fun parse(text: String): NavNetwork? = runCatching { parseOrThrow(text) }.getOrNull()

        private fun parseOrThrow(text: String): NavNetwork {
            val root = JSONObject(text)
            require(root.optInt("schema", 0) == 1) { "unsupported navigation schema" }
            val origin = root.getJSONArray("origin")
            val kx = root.optDouble("kx", 111320.0).toFloat()
            val ky = root.optDouble("ky", 110540.0).toFloat()
            require(kx.isFinite() && ky.isFinite() && kx > 0f && ky > 0f) { "bad projection" }
            val nodesArr = root.getJSONArray("nodes")
            val nodes = Array(nodesArr.length()) { i ->
                val a = nodesArr.getJSONArray(i)
                require(a.length() >= 3) { "bad node" }
                val x = a.getDouble(0).toFloat()
                val y = a.getDouble(1).toFloat()
                require(x.isFinite() && y.isFinite()) { "bad node coord" }
                NavNode(x, y, a.optInt(2, 1) != 0)
            }
            val edgesArr = root.getJSONArray("edges")
            require(edgesArr.length() > 0) { "empty edges" }
            val edges = ArrayList<NavEdge>(edgesArr.length())
            val incLists = Array(nodes.size) { ArrayList<Int>() }
            for (i in 0 until edgesArr.length()) {
                val a = edgesArr.getJSONArray(i)
                val u = a.getInt(0); val v = a.getInt(1)
                require(u in nodes.indices && v in nodes.indices) { "edge node out of range" }
                val roadId = a.getInt(2)
                val lengthM = a.getInt(3) / 1000f
                val flags = a.optInt(4, 0)
                val highway = a.optString(5)
                val name = a.optString(6)
                val ptsArr: JSONArray = a.getJSONArray(7)
                require(ptsArr.length() >= 4 && ptsArr.length() % 2 == 0) { "bad edge geometry" }
                val pts = FloatArray(ptsArr.length()) { k ->
                    val f = ptsArr.getDouble(k).toFloat()
                    require(f.isFinite()) { "bad edge coord" }
                    f
                }
                require(lengthM.isFinite() && lengthM >= 0f) { "bad edge length" }
                val e = NavEdge(
                    index = i, u = u, v = v, roadId = roadId, lengthM = lengthM,
                    bridge = flags and NAV_EDGE_FLAG_BRIDGE != 0,
                    onewayRaw = flags and NAV_EDGE_FLAG_ONEWAY_RAW != 0,
                    highway = highway, name = name, points = pts,
                )
                edges.add(e)
                incLists[u].add(i * 2); incLists[v].add(i * 2 + 1)
            }
            require(edges.any { it.trueLengthM > 0f }) { "no usable geometry" }
            return NavNetwork(
                version = root.optString("version"),
                status = root.optString("status"),
                originLon = origin.getDouble(0), originLat = origin.getDouble(1),
                kx = kx, ky = ky, nodes = nodes, edges = edges,
                incident = Array(nodes.size) { incLists[it].toIntArray() },
            )
        }
    }
}

/** 点位到路网的吸附结果（最近可通行边上的投影点）。 */
data class NavSnap(
    val edgeIndex: Int,
    val offsetM: Float,
    val x: Float,
    val y: Float,
    val distanceM: Float,
)

enum class NavRouteStatus { OK, SAME_EDGE, UNREACHABLE, TOO_FAR_FROM_ROAD, NETWORK_UNAVAILABLE }

enum class NavUnreachableReason(val label: String) {
    NOT_CONNECTED("这些位置之间暂无已连通的步行路线"),
    TOO_FAR("距离可通行道路过远，请选择道路附近的位置"),
    NO_NETWORK("当前离线路网数据不可用，仍可浏览地图与搜索"),
    INVALID_INPUT("起点或终点无效"),
}

class NavRoute(
    val status: NavRouteStatus,
    val points: FloatArray = FloatArray(0),
    val lengthM: Float = 0f,
    val edges: List<Int> = emptyList(),
    val startSnap: NavSnap? = null,
    val endSnap: NavSnap? = null,
    val reason: NavUnreachableReason? = null,
    /** 起点/终点距道路投影距离（米）— 用于提示入口未核实/仅到附近道路。 */
    val startSnapM: Float = startSnap?.distanceM ?: 0f,
    val endSnapM: Float = endSnap?.distanceM ?: 0f,
    val startX: Float = points.firstOrNullOrZero(0),
    val startY: Float = points.firstOrNullOrZero(1),
    val endX: Float = points.lastOrNullOrZero(0),
    val endY: Float = points.lastOrNullOrZero(1),
    /** 真实最短路线包含未核实内部交叉的转向（保守路线绕行过大时回退）。 */
    val unverifiedTransfer: Boolean = false,
) {
    val ok: Boolean get() = status == NavRouteStatus.OK || status == NavRouteStatus.SAME_EDGE
    val walkSeconds: Int get() = if (lengthM <= 0f) 0 else kotlin.math.ceil(lengthM / NAV_WALK_SPEED_MPS).toInt()
    val walkMinutesApprox: Int get() = if (walkSeconds <= 0) 0 else ((walkSeconds + 59) / 60).coerceAtLeast(1)
    /** 路线几何签名，用于 UI 触发相机适配。 */
    val signature: Int get() = 31 * points.size + points.firstOrNull()?.toBits().hashCode() + points.lastOrNull()?.toBits().hashCode() * 17 + lengthM.toBits()
}

private fun FloatArray.firstOrNullOrZero(index: Int): Float =
    if (size > index) this[index].takeIf { it.isFinite() } ?: 0f else 0f

private fun FloatArray.lastOrNullOrZero(index: Int): Float {
    val i = size - 2 + index
    return if (size >= 2 && i >= 0 && i < size) this[i].takeIf { it.isFinite() } ?: 0f else 0f
}

fun FloatArray.routeBounds(): MapBounds? {
    if (size < 4) return null
    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
    var i = 0
    while (i + 1 < size) {
        minX = minOf(minX, this[i]); maxX = maxOf(maxX, this[i])
        minY = minOf(minY, this[i + 1]); maxY = maxOf(maxY, this[i + 1])
        i += 2
    }
    if (!minX.isFinite() || !maxX.isFinite() || maxX <= minX || maxY <= minY) return null
    return MapBounds(minX, minY, maxX, maxY)
}


/**
 * 楼栋终点的附近道路候选（诊断与终点点位选择用）。
 * 不把最近道路当作可进楼入口；未核实字段保持 unknown/null，不凭图面朝向推断校界。
 */
data class NavRoadCandidate(
    val snap: NavSnap,
    val roadId: Int,
    val roadName: String,
    val highway: String,
    /** 楼栋锚点到该道路投影点的直线距离（米）。 */
    val distanceToDestinationM: Float,
    /** 从当前起点沿该候选道路规划出的路线（仍受保守禁转/绕行回退规则约束）。 */
    val route: NavRoute,
    /** 该候选所在边是否含度为 1 的末端节点（断头路/末端支路）。 */
    val deadEnd: Boolean,
    /** 道路可通行证据来源（当前均为公开几何推断、未经现场核验）。 */
    val source: String = "public_geometry_inferred",
    val accessEvidence: String = "unverified_no_entrance_mapping",
    /** 围挡/门禁状态：无现场数据时保持 unknown。 */
    val gateFence: String = "unknown",
    /** 是否可能出校：无校界真值时为 null（未知），不得凭图面南北位置推断。 */
    val mayLeaveCampus: Boolean? = null,
) {
    val reachableLengthM: Float? get() = if (route.ok) route.lengthM else null
}

/**
 * 楼栋终点规划结果：
 * - 已现场确认的日常入口优先，此时 [confirmedEntrance]=true 且 [chosenIndex]=-1；
 * - 未确认入口时在 [candidates]（距最近道路 +10 米内、最多 5 条）中择优，[chosenIndex] 指向
 *   实际选中的候选：最近道路不可达时尝试可达候选；最近道路可达时结合路网里程与额外吸附距离，
 *   仅在有明确里程收益（超过 max(约 30 米, 约 10%)）时切换。
 */
data class NavBuildingRoutePlan(
    val route: NavRoute,
    val candidates: List<NavRoadCandidate>,
    val chosenIndex: Int,
    val confirmedEntrance: Boolean,
) {
    val chosenCandidate: NavRoadCandidate? get() = candidates.getOrNull(chosenIndex)
    /** 未选中的候选中最短路线（诊断/提示）。 */
    val shortestAlternativeM: Float?
        get() = candidates.filterIndexed { index, _ -> index != chosenIndex }
            .mapNotNull { it.reachableLengthM }.minOrNull()
}
