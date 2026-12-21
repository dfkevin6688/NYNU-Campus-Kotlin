package cn.nynu.campusdemo.feature.map

/**
 * P3.5 为未来导航预留的数据结构与接口（本轮不展示导航按钮、不算路、不虚构路线）。
 *
 * 与另一个 AI 维护的道路拓扑加工解耦：
 *  - 这里只定义路线的起点/终点、室外道路节点引用、室内房间连接点、建筑入口映射、跨楼层节点与路线绘制图层；
 *  - 原始室外 entrance=emergency 仅作为“紧急疏散出口候选”，verified=false，不得当作日常开放入口或导航终点；
 *  - 道路拓扑数据由外部（另一份数据目录）后续注入，本文件不创建/修改道路拓扑数据。
 */
data class RouteEndpoint(
    val id: String,
    val x: Float,
    val y: Float,
    /** 室内层号（0 起，负数为地下层）；室外为 null。 */
    val level: Int? = null,
    val buildingId: Int? = null,
    /** 室内房间联合键（与 IndoorRoom.key / roomIndex 第 4 列一致）。 */
    val roomKey: String? = null,
    val kind: EndpointKind = EndpointKind.OUTDOOR_GROUND,
) {
    enum class EndpointKind { OUTDOOR_GROUND, INDOOR_ROOM, BUILDING_ENTRANCE, CROSS_FLOOR_NODE }
}

/** 室外道路节点引用（由未来路网数据提供 id/坐标；本轮只定义映射结构）。 */
data class OutdoorRoadNode(
    val id: String,
    val x: Float,
    val y: Float,
    val roadName: String = "",
    val kind: String = "path",
)

data class IndoorRoomConnector(
    val buildingId: Int,
    val roomKey: String,
    val level: Int,
    val x: Float,
    val y: Float,
    /** entrance | stairs | elevator | corridor */
    val kind: String,
    val roomName: String = "",
)

enum class EntranceKind { EMERGENCY_CANDIDATE, CONFIRMED_PUBLIC }
enum class EntranceVerification { UNVERIFIED, FIELD_CONFIRMED }

/** 建筑入口映射：紧急疏散出口默认未核实、不参与日常导航端点选择。 */
data class BuildingEntranceRef(
    val id: String,
    val buildingId: Int,
    val x: Float,
    val y: Float,
    val level: Int = 0,
    val kind: EntranceKind = EntranceKind.EMERGENCY_CANDIDATE,
    val verification: EntranceVerification = EntranceVerification.UNVERIFIED,
) {
    val usableAsDailyEndpoint: Boolean
        get() = kind == EntranceKind.CONFIRMED_PUBLIC && verification == EntranceVerification.FIELD_CONFIRMED
}

data class CrossFloorLink(
    val buildingId: Int,
    val fromLevel: Int,
    val toLevel: Int,
    val x: Float,
    val y: Float,
    /** stairs | elevator | escalator */
    val kind: String,
    val roomKey: String = "",
)

/** 路线绘制图层（占位；无路线数据时为空且不显示）。 */
data class RoutePolyline(
    val id: String,
    val points: List<Pair<Float, Float>>,
    val indoor: Boolean,
    val level: Int? = null,
)

data class RouteOverlayLayer(
    val polylines: List<RoutePolyline> = emptyList(),
    val visible: Boolean = false,
) {
    val hasDrawableRoute: Boolean get() = visible && polylines.isNotEmpty()

    companion object {
        val EMPTY = RouteOverlayLayer()
    }
}

/**
 * 室内外空间切换接口占位：
 *  - outdoorPoint → 同楼栋最近入口（仅已核实公共入口才可作为日常导航端点）；
 *  - indoorRoom → 房间中心地面投影（用于未来的室外衔接/显示，不穿透屋顶标高）。
 */
object IndoorOutdoorBridge {
    fun indoorEndpoint(building: MapBuildingInfo, room: IndoorRoom, level: Int): RouteEndpoint =
        RouteEndpoint(
            id = "room:${building.id}:${room.key.ifBlank { room.id.toString() }}",
            x = room.centerX, y = room.centerY, level = level, buildingId = building.id,
            roomKey = room.key.takeIf { it.isNotBlank() },
            kind = RouteEndpoint.EndpointKind.INDOOR_ROOM,
        )

    fun nearestEntrance(
        buildingId: Int, x: Float, y: Float, entrances: List<BuildingEntranceRef>,
        dailyOnly: Boolean = true,
    ): BuildingEntranceRef? {
        val candidates = entrances.filter { it.buildingId == buildingId && (!dailyOnly || it.usableAsDailyEndpoint) }
        if (candidates.isEmpty()) return null
        return candidates.minByOrNull { (it.x - x) * (it.x - x) + (it.y - y) * (it.y - y) }
    }

    fun connectorsForFloor(buildingId: Int, floor: IndoorFloor): List<IndoorRoomConnector> =
        floor.rooms.mapNotNull { room ->
            val kind = when (room.category) {
                "stairs" -> "stairs"
                "elevator" -> "elevator"
                "entrance" -> "entrance"
                "corridor" -> "corridor"
                else -> null
            } ?: return@mapNotNull null
            IndoorRoomConnector(
                buildingId = buildingId, roomKey = room.key.ifBlank { room.id.toString() },
                level = floor.level, x = room.centerX, y = room.centerY, kind = kind,
                roomName = room.name.ifBlank { room.rawName },
            )
        }

    fun crossFloorLinks(buildingId: Int, floors: Map<Int, IndoorFloor>): List<CrossFloorLink> {
        val out = ArrayList<CrossFloorLink>()
        val levels = floors.keys.sorted()
        for (room in floors.values.flatMap { it.rooms }) {
            val kind = when (room.category) {
                "stairs" -> "stairs"
                "elevator" -> "elevator"
                "escalator" -> "escalator"
                else -> null
            } ?: continue
            // 只表达“该房间存在于这些楼层”的已知垂直交通点，不推断真实可达性
            levels.filter { it != roomLevelOf(floors, room) }.forEach { other ->
                val from = roomLevelOf(floors, room)
                out.add(CrossFloorLink(buildingId, from, other, room.centerX, room.centerY, kind, room.key))
            }
        }
        return out
    }

    private fun roomLevelOf(floors: Map<Int, IndoorFloor>, room: IndoorRoom): Int =
        floors.entries.firstOrNull { (_, f) -> f.rooms.any { it === room } }?.key ?: 0
}

/** 从已加载数据构建导航预留索引（只读占位，不驱动任何界面/路线）。 */
data class NavigationReservationIndex(
    val emergencyEntrances: List<BuildingEntranceRef> = emptyList(),
    val roadNodes: List<OutdoorRoadNode> = emptyList(),
    val overlay: RouteOverlayLayer = RouteOverlayLayer.EMPTY,
) {
    companion object {
        fun from(outdoor: OutdoorMap?): NavigationReservationIndex {
            val exits = outdoor?.emergencyExits.orEmpty().map { e ->
                BuildingEntranceRef(
                    id = "emergency:${e.id}", buildingId = e.buildingId, x = e.x, y = e.y,
                    kind = EntranceKind.EMERGENCY_CANDIDATE, verification = EntranceVerification.UNVERIFIED,
                )
            }
            return NavigationReservationIndex(emergencyEntrances = exits)
        }
    }
}
