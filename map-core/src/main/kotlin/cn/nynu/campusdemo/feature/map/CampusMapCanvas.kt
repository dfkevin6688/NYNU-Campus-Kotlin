package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.hypot

/** 地图昼夜配色：浅色陆地为米白底，水面浅蓝、绿地低饱和、普通楼体灰蓝；选中对象用主色描边。 */
data class MapPalette(
    val land: Color,
    val water: Color,
    val green: Color,
    val sport: Color,
    val paving: Color,
    val road: Color,
    val roadEdge: Color,
    val building: Color,
    val buildingEdge: Color,
    val buildingSide: Color,
    val buildingShadow: Color,
    val selectFill: Color,
    val selectEdge: Color,
    val selectSide: Color,
    val label: Color,
    val labelMuted: Color,
    val roomFill: Color,
    val roomEdge: Color,
    val roomMuted: Color,
    val roomStair: Color,
    val roomSelect: Color,
    val roomSelectInk: Color,
    val badge: Color,
    /** P3 分类克制的空间配色（同色系低饱和，选中房间仍最高层级）。 */
    val roomClassroom: Color = Color(0xFFDCEBFA),
    val roomWisdom: Color = Color(0xFFD3EFEC),
    val roomLab: Color = Color(0xFFF6E8CF),
    val roomOffice: Color = Color(0xFFE4E3F4),
    val roomReading: Color = Color(0xFFDFF0E2),
    val roomPractice: Color = Color(0xFFF3E1E7),
    val roomPublic: Color = Color(0xFFEFE9DD),
    val roomWet: Color = Color(0xFFD8E2EA),
    val parking: Color = Color(0xFFDEE4E9),
)

fun mapPalette(dark: Boolean): MapPalette = if (dark) MapPalette(
    land = Color(0xFF101C28), water = Color(0xFF183650), green = Color(0xFF1A3025), sport = Color(0xFF2E2A1F),
    paving = Color(0xFF16232F), road = Color(0xFF2A4054), roadEdge = Color(0xFF152432),
    building = Color(0xFF263C51), buildingEdge = Color(0xFF3D5972),
    buildingSide = Color(0xFF1A2B3C), buildingShadow = Color(0x52000000),
    selectFill = Color(0xFF2D5074), selectEdge = Color(0xFF9ED1FF), selectSide = Color(0xFF203E5C),
    label = Color(0xFFE6F4FF), labelMuted = Color(0xFF9DB5CC),
    roomFill = Color(0xFF20384F), roomEdge = Color(0xFF3E5D78), roomMuted = Color(0xFF182A3B),
    roomStair = Color(0xFF2C4258), roomSelect = Color(0xFF9ED1FF), roomSelectInk = Color(0xFF10283F), badge = Color(0xFF2B4762),
    roomClassroom = Color(0xFF203A55), roomWisdom = Color(0xFF1E4550), roomLab = Color(0xFF3D3523),
    roomOffice = Color(0xFF2C2E47), roomReading = Color(0xFF1F3D30), roomPractice = Color(0xFF3E2A36),
    roomPublic = Color(0xFF33302A), roomWet = Color(0xFF283743), parking = Color(0xFF1B2B3A),
) else MapPalette(
    land = Color(0xFFF1F4F7), water = Color(0xFFC6DDF1), green = Color(0xFFD9E8D1), sport = Color(0xFFF1E3C7),
    paving = Color(0xFFE7EDF2), road = Color(0xFFFFFFFF), roadEdge = Color(0xFFD2DCE6),
    building = Color(0xFFD5E0EB), buildingEdge = Color(0xFFA6B9CC),
    buildingSide = Color(0xFFB3C5D8), buildingShadow = Color(0x1F1B3A55),
    selectFill = Color(0xFFC4DDF7), selectEdge = Color(0xFF0864AC), selectSide = Color(0xFF98C1EA),
    label = Color(0xFF1B3A55), labelMuted = Color(0xFF5D7893),
    roomFill = Color(0xFFE2EEFA), roomEdge = Color(0xFFB3C8DC), roomMuted = Color(0xFFD6DFE7),
    roomStair = Color(0xFFC5D3DF), roomSelect = Color(0xFF0864AC), roomSelectInk = Color.White, badge = Color(0xFFDCE9F7),
    roomClassroom = Color(0xFFDCEBFA), roomWisdom = Color(0xFFD3EFEC), roomLab = Color(0xFFF6E8CF),
    roomOffice = Color(0xFFE4E3F4), roomReading = Color(0xFFDFF0E2), roomPractice = Color(0xFFF3E1E7),
    roomPublic = Color(0xFFEFE9DD), roomWet = Color(0xFFD8E2EA), parking = Color(0xFFDEE4E9),
)

private fun MapShape.toPath(dx: Float = 0f, dy: Float = 0f): Path {
    val path = Path().apply { fillType = PathFillType.EvenOdd }
    for (poly in polygons) for (ring in poly.rings) {
        if (ring.size < 6) continue
        path.moveTo(ring[0] + dx, ring[1] + dy)
        var i = 2
        while (i < ring.size) {
            path.lineTo(ring[i] + dx, ring[i + 1] + dy)
            i += 2
        }
        path.close()
    }
    return path
}

/** 2.5D 楼体朝南（朝向镜头）的侧墙：按外环朝向判断每条边是否正面可见，再向上抬起 lift。 */
private fun MapShape.toWallPath(lift: Float): Path {
    val path = Path()
    for (poly in polygons) {
        val ring = poly.rings.firstOrNull() ?: continue
        val count = ring.size / 2
        if (count < 3) continue
        var area2 = 0f
        for (i in 0 until count) {
            val j = (i + 1) % count
            area2 += ring[i * 2] * ring[j * 2 + 1] - ring[j * 2] * ring[i * 2 + 1]
        }
        val ccw = area2 > 0f
        for (i in 0 until count) {
            val j = (i + 1) % count
            val x1 = ring[i * 2]; val y1 = ring[i * 2 + 1]
            val x2 = ring[j * 2]; val y2 = ring[j * 2 + 1]
            val dx = x2 - x1
            val outwardY = if (ccw) -dx else dx
            if (outwardY >= -1e-4f) continue
            path.moveTo(x1, y1)
            path.lineTo(x2, y2)
            path.lineTo(x2, y2 + lift)
            path.lineTo(x1, y1 + lift)
            path.close()
        }
    }
    return path
}

private fun combinedPath(shapes: List<MapShape>): Path {
    val path = Path().apply { fillType = PathFillType.EvenOdd }
    for (shape in shapes) for (poly in shape.polygons) for (ring in poly.rings) {
        if (ring.size < 6) continue
        path.moveTo(ring[0], ring[1])
        var i = 2
        while (i < ring.size) {
            path.lineTo(ring[i], ring[i + 1])
            i += 2
        }
        path.close()
    }
    return path
}

/** 室外矢量预转路径：只按同色图层合并，楼栋单独保留以便 2.5D 挤出、高亮与点选。 */
class OutdoorRenderCache(outdoor: OutdoorMap) {
    /** 专家公寓住宅片区（真实 GIS 名称/边界识别，仅供 LOD 与默认取景使用）。 */
    val expertApartment: MapLodRegion = expertApartmentRegion(outdoor)
    val pavingPath: Path = combinedPath(outdoor.paving)
    val parkingPath: Path = combinedPath(outdoor.parking)
    val greenPath: Path = combinedPath(outdoor.green)
    val sportPath: Path = combinedPath(outdoor.sport)
    val waterPath: Path = combinedPath(outdoor.water)
    val roadNormal: Path? = roadPath(outdoor.roads.filter { !it.wide })
    val roadWide: Path? = roadPath(outdoor.roads.filter { it.wide })
    val buildingPaths: List<Path> = outdoor.buildings.map { it.shape.toPath() }
    val buildingBounds: List<MapBounds> = outdoor.buildings.map { it.shape.bounds }
    private val buildingLifts: FloatArray = FloatArray(outdoor.buildings.size) {
        OutdoorExtrusion.lift(outdoor.buildings[it].height)
    }
    val roofPaths: List<Path> = outdoor.buildings.mapIndexed { i, b -> b.shape.toPath(0f, buildingLifts[i]) }
    val wallPaths: List<Path> = outdoor.buildings.mapIndexed { i, b -> b.shape.toWallPath(buildingLifts[i]) }
    val shadowPaths: List<Path> = outdoor.buildings.mapIndexed { i, b ->
        b.shape.toPath(buildingLifts[i] * 0.30f, -buildingLifts[i] * 0.28f)
    }
    /** 楼栋挤出后的裁剪框（含屋顶抬升与阴影外扩）。 */
    val extrudeBounds: List<MapBounds> = outdoor.buildings.mapIndexed { i, b ->
        val lift = buildingLifts[i]
        val b0 = b.shape.bounds
        MapBounds(b0.minX, b0.minY - lift * 0.35f, b0.maxX + lift * 0.36f, b0.maxY + lift)
    }
    /** 画家算法：由北向南画（y 大的先画），靠南的楼覆盖靠北的楼。 */
    val buildingOrder: IntArray = outdoor.buildings.indices.sortedByDescending { outdoor.buildings[it].shape.bounds.centerY }.toIntArray()
    val labels: List<MapLabel> = outdoor.labels.sortedWith(compareBy({ it.rank }, { -it.area }))

    private fun roadPath(roads: List<MapRoad>): Path? {
        if (roads.isEmpty()) return null
        val path = Path()
        for (r in roads) {
            val p = r.points
            if (p.size < 4) continue
            path.moveTo(p[0], p[1])
            var i = 2
            while (i + 1 < p.size) {
                path.lineTo(p[i], p[i + 1])
                i += 2
            }
        }
        return path
    }
}

class IndoorRenderCache(val floor: IndoorFloor) {
    val paths: List<Path> = floor.rooms.map { it.shape.toPath() }
}

/** 文字测量缓存：按 文本+颜色+字号 缓存，避免手势期间每帧重新排版。 */
class MapLabelPainter(private val measurer: TextMeasurer) {
    private val cache = HashMap<String, TextLayoutResult>()
    /** 建筑标签布局缓存（按文字测量结果、世界锚点、避让布局复用，同比例尺平移不重排）。 */
    internal val labelPlanner = MapLabelLayoutPlanner()

    fun layout(text: String, color: Color, sizeSp: Float, bold: Boolean): TextLayoutResult {
        val key = "$text|${color.value}|$sizeSp|$bold"
        return cache.getOrPut(key) {
            measurer.measure(
                text = AnnotatedString(text),
                style = TextStyle(
                    color = color, fontSize = sizeSp.sp,
                    fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
                ),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
