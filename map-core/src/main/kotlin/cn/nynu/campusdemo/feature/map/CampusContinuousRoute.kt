package cn.nynu.campusdemo.feature.map

import org.json.JSONObject

/**
 * P4.7 室内外连续导航数据模型与分段路线。
 *
 * 入口白名单独立于 outdoor.emergencyExits：只有现场核验且标记为 CONFIRMED_DAILY 的入口才可作为日常导航端点；
 * 原始 80 个 entrance=emergency 全部保持 EMERGENCY_CANDIDATE/UNVERIFIED，不自动转成普通入口。
 * 资料不足时允许局部路线（仅室外到楼栋附近 / 仅室内预览），并给出明确说明。
 */
enum class MapEntranceKind(val label: String) {
    CONFIRMED_DAILY("已确认日常入口"),
    CONFIRMED_ACCESSIBLE("已确认无障碍入口"),
    EMERGENCY_CANDIDATE("紧急出口候选（未确认日常开放）"),
    TEMPORARILY_CLOSED("临时关闭"),
    UNCONFIRMED("未确认入口"),
}

enum class MapEntranceVerification { FIELD_CONFIRMED, UNVERIFIED }

data class MapBuildingEntrance(
    val id: String,
    val buildingId: Int,
    val name: String,
    val x: Float,
    val y: Float,
    val level: Int = 0,
    val indoorNodeKey: String = "",
    val outdoorRoadNodeRef: String = "",
    val kind: MapEntranceKind = MapEntranceKind.UNCONFIRMED,
    val openStatus: String = "unverified",
    val source: String = "",
    val verification: MapEntranceVerification = MapEntranceVerification.UNVERIFIED,
) {
    val usableAsDailyEndpoint: Boolean
        get() = verification == MapEntranceVerification.FIELD_CONFIRMED && openStatus == "open" &&
            (kind == MapEntranceKind.CONFIRMED_DAILY || kind == MapEntranceKind.CONFIRMED_ACCESSIBLE)
}

class EntranceRegistry(val confirmed: List<MapBuildingEntrance>, val emergencyCandidates: List<MapBuildingEntrance>) {
    fun dailyEntrancesFor(buildingId: Int): List<MapBuildingEntrance> =
        confirmed.filter { it.buildingId == buildingId && it.usableAsDailyEndpoint }
    companion object { val EMPTY = EntranceRegistry(emptyList(), emptyList()) }
}

object EntranceParser {
    fun parse(text: String): EntranceRegistry {
        val root = JSONObject(text)
        fun list(key: String): List<MapBuildingEntrance> {
            val arr = root.optJSONArray(key) ?: return emptyList()
            val out = ArrayList<MapBuildingEntrance>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val x = o.optDouble("x", Double.NaN).toFloat()
                val y = o.optDouble("y", Double.NaN).toFloat()
                if (!x.isFinite() || !y.isFinite()) continue
                val kind = runCatching { MapEntranceKind.valueOf(o.optString("kind")) }
                    .getOrDefault(MapEntranceKind.UNCONFIRMED)
                val ver = runCatching { MapEntranceVerification.valueOf(o.optString("verification")) }
                    .getOrDefault(MapEntranceVerification.UNVERIFIED)
                out.add(MapBuildingEntrance(
                    id = o.optString("id"), buildingId = o.optInt("buildingId", 0),
                    name = o.optString("name"), x = x, y = y, level = o.optInt("level", 0),
                    indoorNodeKey = o.optString("indoorNodeKey"),
                    outdoorRoadNodeRef = o.optString("outdoorRoadNodeRef"),
                    kind = kind, openStatus = o.optString("openStatus", "unverified"),
                    source = o.optString("source"), verification = ver,
                ))
            }
            return out
        }
        return EntranceRegistry(list("confirmed"), list("emergencyCandidates"))
    }
}

enum class ContinuousSegmentKind(val label: String) {
    OUTDOOR_WALK("室外步行"),
    ENTRANCE_TRANSITION("建筑入口过渡"),
    INDOOR_SAME_FLOOR("室内同层"),
    INDOOR_STAIRS("楼梯跨层"),
    INDOOR_ELEVATOR("电梯跨层"),
    ROOM_FINAL("进入目标房间"),
}

data class ContinuousSegment(
    val kind: ContinuousSegmentKind,
    val lengthM: Float = 0f,
    val verified: Boolean = false,
    val note: String = "",
)

enum class ContinuousRouteStatus {
    COMPLETE,           // 室外 + 已确认入口 + 室内全部衔接（仅当入口现场确认且室内可达）
    OUTDOOR_ONLY,       // 仅室外到附近道路（入口未确认）
    INDOOR_PREVIEW,     // 室外到附近道路 + 室内段已独立预览（未自动衔接入口）
    UNREACHABLE,
}

data class ContinuousRoute(
    val status: ContinuousRouteStatus,
    val segments: List<ContinuousSegment>,
    val notices: List<String>,
) {
    val complete: Boolean get() = status == ContinuousRouteStatus.COMPLETE
}

object ContinuousRoutePlanner {
    fun build(
        outdoorRoute: NavRoute?,
        entrance: MapBuildingEntrance?,
        indoorRoute: IndoorRoute? = null,
        targetRoomLabel: String = "",
    ): ContinuousRoute {
        if (outdoorRoute == null || !outdoorRoute.ok) {
            return ContinuousRoute(
                ContinuousRouteStatus.UNREACHABLE, emptyList(),
                listOf(NavUnreachableReason.NOT_CONNECTED.label),
            )
        }
        val segs = ArrayList<ContinuousSegment>()
        val notices = ArrayList<String>()
        segs.add(ContinuousSegment(ContinuousSegmentKind.OUTDOOR_WALK, outdoorRoute.lengthM, verified = false,
            note = "室外保守步行路网（未现场核验）"))
        val entranceConfirmed = entrance?.usableAsDailyEndpoint == true
        val indoorOk = indoorRoute?.ok == true
        if (!entranceConfirmed) {
            segs.add(ContinuousSegment(ContinuousSegmentKind.ENTRANCE_TRANSITION, verified = false,
                note = "建筑入口尚未核实，路线止于附近可通行公共道路"))
            notices.add("建筑入口尚未核实，路线仅到附近可通行公共道路；未自动进入建筑。")
            if (targetRoomLabel.isNotBlank()) {
                notices.add("已找到目标教室：$targetRoomLabel；入口确认前暂无法确认室内通行衔接。")
            }
            if (indoorOk) {
                segs.add(ContinuousSegment(ContinuousSegmentKind.INDOOR_SAME_FLOOR, indoorRoute!!.totalLengthM,
                    verified = false, note = "室内路线为独立原型预览，未与室外自动连接"))
                notices.add("室内路线为独立原型预览，需用户手动确认进入建筑与楼层。")
                return ContinuousRoute(ContinuousRouteStatus.INDOOR_PREVIEW, segs, notices)
            }
            return ContinuousRoute(ContinuousRouteStatus.OUTDOOR_ONLY, segs, notices)
        }
        segs.add(ContinuousSegment(ContinuousSegmentKind.ENTRANCE_TRANSITION, verified = true,
            note = "${entrance!!.name}（${entrance.kind.label}）"))
        if (!indoorOk) {
            notices.add("已确认入口，但暂无法确认室内通行路线（缺少走廊/楼梯/电梯连接证据）。")
            return ContinuousRoute(ContinuousRouteStatus.OUTDOOR_ONLY, segs, notices)
        }
        val ir = indoorRoute!!
        val hasElevator = ir.evidence.contains(IndoorEvidence.ELEVATOR_ALIGNED) || ir.steps.any { "电梯" in it }
        val hasStairs = ir.steps.any { "楼梯" in it }
        segs.add(ContinuousSegment(
            if (hasElevator) ContinuousSegmentKind.INDOOR_ELEVATOR else ContinuousSegmentKind.INDOOR_SAME_FLOOR,
            ir.totalLengthM, verified = false, note = "室内通行图（几何推断）",
        ))
        if (hasStairs && hasElevator) Unit
        segs.add(ContinuousSegment(ContinuousSegmentKind.ROOM_FINAL, verified = false,
            note = if (targetRoomLabel.isNotBlank()) targetRoomLabel else ir.endLabel))
        notices.add("室内外衔接仍为原型：入口已确认，但室内通行图及室内定位未现场核验。")
        return ContinuousRoute(ContinuousRouteStatus.COMPLETE, segs, notices)
    }
}
