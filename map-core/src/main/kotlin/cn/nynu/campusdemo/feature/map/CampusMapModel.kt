package cn.nynu.campusdemo.feature.map

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/** 校园地图离线数据模型（坐标单位：米，原点见 manifest.origin；x 向东、y 向北）。 */

data class MapBounds(val minX: Float, val minY: Float, val maxX: Float, val maxY: Float) {
    val width: Float get() = maxX - minX
    val height: Float get() = maxY - minY
    val centerX: Float get() = (minX + maxX) / 2f
    val centerY: Float get() = (minY + maxY) / 2f
    val isEmpty: Boolean get() = maxX < minX || maxY < minY
    val isValid: Boolean get() = minX.isFinite() && minY.isFinite() && maxX.isFinite() && maxY.isFinite() && !isEmpty

    fun union(other: MapBounds): MapBounds =
        if (isEmpty) other else if (other.isEmpty) this
        else MapBounds(min(minX, other.minX), min(minY, other.minY), max(maxX, other.maxX), max(maxY, other.maxY))

    fun expand(dx: Float, dy: Float = dx): MapBounds = MapBounds(minX - dx, minY - dy, maxX + dx, maxY + dy)

    fun intersects(other: MapBounds): Boolean =
        !(other.minX > maxX || other.maxX < minX || other.minY > maxY || other.maxY < minY)

    companion object {
        val EMPTY = MapBounds(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY)
    }
}

class MapPolygon(val rings: List<FloatArray>, val bounds: MapBounds) {
    fun contains(x: Float, y: Float): Boolean {
        if (x < bounds.minX || x > bounds.maxX || y < bounds.minY || y > bounds.maxY) return false
        if (!ringContains(rings[0], x, y)) return false
        for (i in 1 until rings.size) if (ringContains(rings[i], x, y)) return false
        return true
    }

    companion object {
        fun ringContains(ring: FloatArray, x: Float, y: Float): Boolean {
            var inside = false
            val n = ring.size / 2
            var j = n - 1
            for (i in 0 until n) {
                val xi = ring[i * 2]; val yi = ring[i * 2 + 1]
                val xj = ring[j * 2]; val yj = ring[j * 2 + 1]
                if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
                j = i
            }
            return inside
        }

        fun of(rings: List<FloatArray>): MapPolygon {
            var minX = Float.POSITIVE_INFINITY; var minY = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY
            for (ring in rings) {
                for (i in 0 until ring.size step 2) {
                    val x = ring[i]; val y = ring[i + 1]
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
            return MapPolygon(rings, MapBounds(minX, minY, maxX, maxY))
        }
    }
}

class MapShape(val polygons: List<MapPolygon>, val bounds: MapBounds) {
    fun contains(x: Float, y: Float): Boolean {
        if (!bounds.isValid) return false
        for (poly in polygons) if (poly.contains(x, y)) return true
        return false
    }

    /** 面积（平方米）；带孔多边形扣减孔洞。 */
    val areaM2: Float by lazy {
        var total = 0f
        for (poly in polygons) {
            for ((index, ring) in poly.rings.withIndex()) {
                var sum = 0.0
                var n = ring.size / 2
                for (i in 0 until n) {
                    val j = (i + 1) % n
                    sum += ring[i * 2].toDouble() * ring[j * 2 + 1] - ring[j * 2].toDouble() * ring[i * 2 + 1]
                }
                val a = kotlin.math.abs(sum).toFloat() / 2f
                total += if (index == 0) a else -a
            }
        }
        total.coerceAtLeast(0f)
    }
}

class OutdoorBuilding(
    val id: Int,
    val pkg: Int,
    val rawName: String,
    val name: String,
    val zone: String,
    val category: String,
    val shape: MapShape,
    val height: Float,
    /** 原始 building:levels（未经现场核实，仅作高度/层数参考，不当作官方总层数）。 */
    val levels: Int? = null,
) {
    val hasIndoor: Boolean get() = pkg != 0

    /** 2.5D 挤出后的顶面/墙面是否命中（y 为指北的世界坐标）。 */
    fun containsExtruded(x: Float, y: Float): Boolean {
        if (shape.contains(x, y)) return true
        val lift = OutdoorExtrusion.lift(height)
        return shape.contains(x, y - lift) || shape.contains(x, y - lift * 0.5f)
    }
}

/** 2.5D 楼体挤出参数：固定俯视比例，不做真实透视（各楼高度来自采集数据，缺省值在数据侧补齐）。 */
object OutdoorExtrusion {
    const val HEIGHT_FACTOR = 0.62f

    fun lift(height: Float): Float {
        val h = if (height.isFinite()) height else 12f
        return h.coerceIn(3f, 120f) * HEIGHT_FACTOR
    }
}

class MapLabel(
    val name: String, val x: Float, val y: Float, val kind: String, val rank: Int, val area: Int, val buildingId: Int,
)

class MapRoad(val wide: Boolean, val points: FloatArray)

/** 原始 GeoJSON 中 entrance=emergency 的候选出口：仅保留空间归属，不等同于日常开放入口。 */
data class EmergencyExit(
    val id: Int,
    val x: Float,
    val y: Float,
    /** 包含该点或 25m 内最近的户外楼栋 id；0 表示未建立可靠归属。 */
    val buildingId: Int = 0,
    val distanceM: Float = 0f,
)

class OutdoorMap(
    val buildings: List<OutdoorBuilding>,
    val water: List<MapShape>,
    val green: List<MapShape>,
    val sport: List<MapShape>,
    val paving: List<MapShape>,
    val roads: List<MapRoad>,
    val labels: List<MapLabel>,
    val bounds: MapBounds,
    /** P3.6：原始 amenity=parking 区域（仅供 2.5D 示意层显示空间位置）。 */
    val parking: List<MapShape> = emptyList(),
    val emergencyExits: List<EmergencyExit> = emptyList(),
) {
    val buildingById: Map<Int, OutdoorBuilding> = buildings.associateBy { it.id }
    val buildingByPkg: Map<Int, OutdoorBuilding> = buildings.filter { it.pkg != 0 }.associateBy { it.pkg }

    /** 底部“分类入口”：按楼栋类别归类；没有内容的分类不返回。 */
    fun category(category: String): List<OutdoorBuilding> = when (category) {
        "teaching" -> buildings.filter { it.category == "teaching" || it.name.contains("教学楼") }
        "library" -> buildings.filter { it.category == "library" || it.name.contains("图书馆") }
        "canteen" -> buildings.filter { it.category == "canteen" || it.name.contains("餐厅") || it.name.contains("食堂") }
        "gate" -> buildings.filter { it.category == "part_entrance" || it.name.endsWith("门") }
        else -> emptyList()
    }
}

data class MapFloorInfo(val level: Int, val label: String)

data class MapBuildingInfo(
    val id: Int,
    val name: String,
    val aliases: List<String>,
    val zone: String,
    val indoorFile: String,
    val floors: List<MapFloorInfo>,
    val centerX: Float,
    val centerY: Float,
    /** P3：楼翼（按原始 buildname 过滤）；空=整包。 */
    val wings: List<String> = emptyList(),
    /** P3：共用同一室内包的建筑组（包含自身）；空=独立。 */
    val indoorGroup: List<Int> = emptyList(),
    /** full | office_public | dorm_public */
    val indoorScope: String = "full",
    val indoorNote: String = "",
) {
    val searchKeys: List<String> get() = listOf(name) + aliases
    val isSharedIndoor: Boolean get() = indoorGroup.size > 1
}

data class MapZoneInfo(val id: String, val name: String, val bounds: MapBounds)

data class RoomIndexEntry(
    /** 搜索别名（房号、原始房间名等）。 */
    val name: String,
    val buildingId: Int,
    val level: Int,
    /** P3 房间联合键（建筑包:楼层:序号），用于精确打开同一房间，兼容旧行时为空。 */
    val key: String = "",
    /** 展示名（通常为房号）；旧行默认取 name。 */
    val label: String = "",
    /** 房间全名（副标题/选中说明）；可为空。 */
    val alt: String = "",
)

class CampusMapManifest(
    val schema: Int,
    val version: String,
    val demo: Boolean,
    val source: String = "",
    val builtAt: String = "",
    val originLon: Double = 0.0,
    val originLat: Double = 0.0,
    val zones: List<MapZoneInfo>,
    val buildings: List<MapBuildingInfo>,
    val roomIndex: List<RoomIndexEntry>,
    val checksums: Map<String, String>,
) {
    val buildingById: Map<Int, MapBuildingInfo> = buildings.associateBy { it.id }
    fun zoneName(id: String): String = zones.firstOrNull { it.id == id }?.name.orEmpty()
    fun zone(id: String): MapZoneInfo? = zones.firstOrNull { it.id == id }
}

class IndoorRoom(
    val id: Int,
    val name: String,
    val category: String,
    val shape: MapShape,
    /** P3 稳定联合键（来自生成数据；旧数据/测试构造时为空）。 */
    val key: String = "",
    /** 原始楼翼 buildname（用于楼翼筛选/说明）。 */
    val wing: String = "",
    /** 原始 name（当展示名 n 取房号时保留完整房间名称）。 */
    val rawName: String = "",
    val doorSn: String = "",
    val department: String = "",
) {
    val centerX: Float get() = shape.bounds.centerX
    val centerY: Float get() = shape.bounds.centerY
    val isClassroom: Boolean get() = category in classroomCategories
    val isStairs: Boolean get() = category == "stairs" || category == "elevator"
    val isBathroom: Boolean get() = category == "bathroom"
    val isCorridor: Boolean get() = category == "corridor"
    val areaM2: Float get() = shape.areaM2
    val fullName: String get() = rawName.ifBlank { name }

    companion object {
        val classroomCategories = setOf(
            "classroom", "laboratory", "reading_room", "wisdom_classroom", "multi_media_Classroom",
            "study", "office", "staff_room", "conference", "activity", "duty", "hall", "reference", "management",
            "practice", "scientific", "auditorium", "lounge", "exhibition", "museum", "business",
        )
    }
}

class IndoorFloor(
    val level: Int,
    val label: String,
    val rooms: List<IndoorRoom>,
    val elevators: List<Pair<Float, Float>>,
    val bounds: MapBounds,
) {
    val classrooms: List<IndoorRoom> = rooms.filter { it.isClassroom && it.name.isNotBlank() }
}

class CampusMapBundle(
    val manifest: CampusMapManifest,
    val outdoor: OutdoorMap,
    val resolver: PlaceResolver,
    val points: List<PublicPoint> = emptyList(),
    val roofs: List<RoofAnchor> = emptyList(),
    /** 方案 D：规划方白名单批准的密集区修正屋面轮廓（几何命中用；锚点仍只显示）。 */
    val correctedRoofs: List<RoofAnchor> = emptyList(),
    /** P1：楼栋别名与官方简介（可选文件，缺失时为空）。 */
    val extras: Map<Int, BuildingExtra> = emptyMap(),
    /** P2.5：官方在线全景/航拍场景索引（可选文件，合成样例没有；缺失时界面不显示入口）。 */
    val panoramas: PanoramaCatalog = PanoramaCatalog(),
)

/** 室内/室外 JSON 解析；坏记录跳过并计数，绝不让单条坏数据拖垮整包。 */
