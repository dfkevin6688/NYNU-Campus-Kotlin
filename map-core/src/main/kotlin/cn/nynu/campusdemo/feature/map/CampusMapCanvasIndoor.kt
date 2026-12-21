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

/** 室内房间分类 → 低饱和底色（教室/智慧教室/实验室/办公/阅览/练习/公共/卫浴/交通分开，克制不鲜艳）。 */
fun roomFillColor(room: IndoorRoom, palette: MapPalette): Color = when {
    room.category == "corridor" -> palette.paving
    room.category == "classroom" -> palette.roomClassroom
    room.category == "wisdom_classroom" || room.category == "multi_media_Classroom" -> palette.roomWisdom
    room.category == "laboratory" || room.category == "scientific" -> palette.roomLab
    room.category == "reading_room" || room.category == "reference" || room.category == "study" ||
        room.category == "stack" || room.category == "museum" -> palette.roomReading
    room.category == "practice" -> palette.roomPractice
    room.category == "office" || room.category == "staff_room" || room.category == "conference" ||
        room.category == "management" || room.category == "duty" -> palette.roomOffice
    room.category == "stairs" || room.category == "elevator" || room.category == "escalator" -> palette.roomStair
    room.category == "bathroom" || room.category == "waterhouse" || room.category == "watering_place" ||
        room.category == "cleaning" -> palette.roomWet
    room.category in setOf("hall", "activity", "auditorium", "lounge", "business", "exhibition", "dining") -> palette.roomPublic
    else -> palette.roomFill
}


fun DrawScope.drawIndoorScene(
    cache: IndoorRenderCache,
    floor: IndoorFloor,
    selectedRoomId: Int,
    cam: MapCamera,
    palette: MapPalette,
    painter: MapLabelPainter,
) {
    val w = size.width
    val h = size.height
    drawRect(palette.land)
    val dp = 1.dp.toPx()
    val hair = dp / cam.scale
    val visible = MapCameraMath.visibleBounds(cam, w, h)
    withTransform({
        translate(w / 2f, h / 2f)
        scale(cam.scale, -cam.scale, pivot = Offset.Zero)
        translate(-cam.cx, -cam.cy)
    }) {
        // 先走廊，再普通房间，再卫生间/楼梯/电梯（不同底色区分），选中房间最后画
        for (pass in 0..3) {
            for (i in floor.rooms.indices) {
                val room = floor.rooms[i]
                if (!room.shape.bounds.intersects(visible)) continue
                val selected = room.id == selectedRoomId && selectedRoomId != 0
                val passOf = when {
                    selected -> 3
                    room.isCorridor -> 0
                    room.isStairs || room.isBathroom -> 2
                    else -> 1
                }
                if (passOf != pass) continue
                val path = cache.paths[i]
                val fill = if (selected) palette.roomSelect else roomFillColor(room, palette)
                drawPath(path, fill)
                drawPath(
                    path, if (selected) palette.roomSelect else palette.roomEdge,
                    style = Stroke(if (selected) 2.2f * hair else 0.9f * hair, join = StrokeJoin.Round),
                )
            }
        }
    }
    val placed = ArrayList<Rect>(48)
    val selectedRoom = floor.rooms.firstOrNull { selectedRoomId != 0 && it.id == selectedRoomId }
    var selectedLayout: List<TextLayoutResult> = emptyList()
    var selectedRect: Rect? = null
    if (selectedRoom != null && selectedRoom.name.isNotBlank() && selectedRoom.shape.bounds.intersects(visible)) {
        val bounds = selectedRoom.shape.bounds
        val maxWidth = bounds.width * cam.scale
        val maxHeight = bounds.height * cam.scale
        val label = selectedRoom.name
        val layout = painter.layout(label, palette.roomSelectInk, 12f, bold = true)
        val lines = if (layout.size.width > maxWidth && '/' in label) {
            label.split('/', limit = 2).map { painter.layout(it, palette.roomSelectInk, 12f, bold = true) }
        } else listOf(layout)
        val width = lines.maxOf { it.size.width }
        val height = lines.sumOf { it.size.height }
        if (width <= maxWidth && height <= maxHeight) {
            val sx = MapCameraMath.screenX(selectedRoom.centerX, cam, w)
            val sy = MapCameraMath.screenY(selectedRoom.centerY, cam, h)
            val rect = Rect(sx - width / 2f, sy - height / 2f, sx + width / 2f, sy + height / 2f)
            selectedLayout = lines
            selectedRect = rect
            placed.add(rect.inflate(2f * dp))
        }
    }
    val padH = 4.dp.toPx()
    val padV = 1.5f.dp.toPx()
    val badgeCorner = CornerRadius(4.dp.toPx(), 4.dp.toPx())
    // 电梯位置（可靠数据）：优先使用房间分类 elevator；若楼层另有 elevators 点且不在已有电梯间附近，再补充标记
    data class ElevatorBadge(val x: Float, val y: Float, val selected: Boolean)
    val elevatorCenters = ArrayList<Pair<Float, Float>>()
    for (room in floor.rooms) {
        if (room.category != "elevator" || room.name.contains("机房")) continue
        if (!room.shape.bounds.intersects(visible)) continue
        elevatorCenters.add(room.centerX to room.centerY)
    }
    for ((ex, ey) in floor.elevators) {
        if (elevatorCenters.none { (x, y) -> kotlin.math.hypot(x - ex, y - ey) < 4f }) elevatorCenters.add(ex to ey)
    }
    val badgeLayout = painter.layout("电梯", palette.label, 8.5f, bold = true)
    val badgeW = badgeLayout.size.width + padH * 2
    val badgeH = badgeLayout.size.height + padV * 2
    for ((ex, ey) in elevatorCenters) {
        val sx = MapCameraMath.screenX(ex, cam, w)
        val sy = MapCameraMath.screenY(ey, cam, h)
        if (sx < -20f || sx > w + 20f || sy < -20f || sy > h + 20f) continue
        val rect = Rect(sx - badgeW / 2f, sy - badgeH / 2f, sx + badgeW / 2f, sy + badgeH / 2f)
        if (placed.any { it.overlaps(rect) }) continue
        drawRoundRect(color = palette.badge, topLeft = rect.topLeft, size = Size(rect.width, rect.height), cornerRadius = badgeCorner)
        drawRoundRect(
            color = palette.roomEdge, topLeft = rect.topLeft, size = Size(rect.width, rect.height),
            cornerRadius = badgeCorner, style = Stroke(1f * dp),
        )
        drawText(badgeLayout, topLeft = Offset(rect.left + padH, rect.top + padV))
        placed.add(rect.inflate(1f * dp))
    }
    // 房间名：普通房间优先于走廊/卫生间/楼梯；选中房间先预留碰撞区域、最后绘制
    val minLabelPx = 21f * dp
    val order = floor.rooms.indices.filter { floor.rooms[it].id != selectedRoomId || selectedRoomId == 0 }.sortedWith(
        compareBy(
            { val r = floor.rooms[it]; if (r.isCorridor || r.isStairs || r.isBathroom) 1 else 0 },
            { -floor.rooms[it].shape.bounds.width * floor.rooms[it].shape.bounds.height },
            { floor.rooms[it].id },
        ),
    )
    for (i in order) {
        val room = floor.rooms[i]
        if (room.name.isEmpty()) continue
        val b = room.shape.bounds
        if (!b.intersects(visible)) continue
        val pxWidth = b.width * cam.scale
        if (pxWidth < minLabelPx) continue
        val sx = MapCameraMath.screenX(room.centerX, cam, w)
        val sy = MapCameraMath.screenY(room.centerY, cam, h)
        val ink = when {
            room.isCorridor || room.isStairs || room.isBathroom -> palette.labelMuted
            room.category == "elevator" -> palette.label
            else -> palette.label
        }
        // 复合房名按斜杠拆为两行。放不下的文字随放大显示，点选仍可查看全名。
        val layout = painter.layout(room.name, ink, 10.5f, bold = false)
        val lines = if (layout.size.width > pxWidth && '/' in room.name) {
            room.name.split('/', limit = 2).map { painter.layout(it, ink, 10.5f, bold = false) }
        } else listOf(layout)
        val labelWidth = lines.maxOf { it.size.width }
        val labelHeight = lines.sumOf { it.size.height }
        if (labelWidth > pxWidth + 2f * dp || labelHeight > b.height * cam.scale) continue
        val rect = Rect(
            sx - labelWidth / 2f, sy - labelHeight / 2f,
            sx + labelWidth / 2f, sy + labelHeight / 2f,
        )
        if (placed.any { it.overlaps(rect.inflate(2f * dp)) }) continue
        placed.add(rect)
        var y = rect.top
        for (line in lines) {
            drawText(line, topLeft = Offset(sx - line.size.width / 2f, y))
            y += line.size.height
        }
    }
    selectedRect?.let { rect ->
        var y = rect.top
        for (line in selectedLayout) {
            drawText(line, topLeft = Offset(rect.center.x - line.size.width / 2f, y))
            y += line.size.height
        }
    }
}
