package cn.nynu.campusdemo.feature.map

import kotlinx.coroutines.flow.update
import android.Manifest
import android.content.pm.ApplicationInfo
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector3D
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 24-unit 线性图标（与 Glyph 同一套画法）

@Composable
internal fun CategoryChips(
    state: CampusMapUiState, vm: CampusMapViewModel, onMore: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val outdoor = state.outdoor ?: return
    val defaultIds = listOf("teaching", "library", "canteen")
    val available = remember(outdoor) {
        defaultIds.mapNotNull { id -> categoryOrder.firstOrNull { it.first == id } }
            .filter { (id, _) -> outdoor.category(id).isNotEmpty() }
    }
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { traversalIndex = 20f },
        shape = RoundedCornerShape(22.dp),
        color = colors.surface, contentColor = colors.onSurface,
        shadowElevation = 5.dp,
    ) {
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            for ((id, meta) in available) {
                MapShortcut(meta.first, meta.second, state.category == id) { vm.selectCategory(id) }
            }
            MapShortcut("更多", Glyph.more, false, onMore)
        }
    }
}

@Composable
private fun RowScope.MapShortcut(title: String, icon: String, active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.weight(1f).clip(RoundedCornerShape(18.dp))
            .background(if (active) colors.primaryContainer else Color.Transparent)
            .selectable(active, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Mark(icon, 21.dp, if (active) colors.onPrimaryContainer else colors.primary)
        Text(
            title, style = MaterialTheme.typography.labelMedium,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            color = if (active) colors.onPrimaryContainer else colors.onSurface,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun IndoorPanel(
    state: CampusMapUiState, vm: CampusMapViewModel, manifest: CampusMapManifest,
    onOpenIndoorRoute: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val floor = state.floor
    val info = state.selectedInfo
    val buildingName = info?.name ?: state.selectedBuilding?.name.orEmpty()
    val zone = manifest.zoneName(info?.zone ?: state.selectedBuilding?.zone.orEmpty())
    val selectedRoom = floor?.rooms?.firstOrNull { it.id == state.selectedRoomId && state.selectedRoomId != 0 }
    val roomName = selectedRoom?.name?.takeIf { it.isNotBlank() }
    val floorLabel = floor?.label.orEmpty()
    val title = roomName ?: listOf(buildingName, floorLabel).filter { it.isNotBlank() }.joinToString(" · ")
    val roomKind = selectedRoom?.let { roomCategoryLabel(it.category) }
    val wingLabel = selectedRoom?.wing?.takeIf { it.isNotBlank() && !buildingName.contains(it) }
    val areaLabel = selectedRoom?.areaM2?.takeIf { it >= 1f }?.let { "约 %.0f㎡".format(java.util.Locale.US, it) }
    val subtitle = listOf(
        zone.takeIf { roomName != null && !buildingName.startsWith(it) }.orEmpty(),
        if (roomName != null) buildingName else "", wingLabel.orEmpty(), if (roomName != null) floorLabel else "", roomKind.orEmpty(), areaLabel.orEmpty())
        .filter { it.isNotBlank() }.joinToString(" · ")
    val facilities = remember(floor) {
        if (floor == null) "" else buildList {
            val elevators = floor.rooms.count { it.category == "elevator" && !it.name.contains("机房") }
                .let { n -> if (n > 0) n else floor.elevators.size }
            val stairs = floor.rooms.count { it.category == "stairs" }
            val baths = floor.rooms.count { it.category == "bathroom" }
            if (elevators > 0) add("电梯 $elevators")
            if (stairs > 0) add("楼梯 $stairs")
            if (baths > 0) add("卫生间/盥洗 $baths")
        }.joinToString(" · ")
    }

    if (state.indoorRoute != null) {
        IndoorRoutePanel(state, vm)
        return
    }
    if (state.sameFloorOpen && floor != null) {
        SameFloorPanel(floor, state.selectedRoomId, vm)
        return
    }
    MapBottomPanel {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title.ifBlank { "楼层" }, Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                TextButton(
                    onClick = vm::backToBuilding,
                    modifier = Modifier.heightIn(min = 44.dp).semantics { contentDescription = "看楼栋位置" },
                    contentPadding = PaddingValues(horizontal = 4.dp),
                ) {
                    Mark(Glyph.pin, 16.dp)
                    Spacer(Modifier.width(4.dp))
                    Text("看楼栋")
                }
            }
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (selectedRoom != null && selectedRoom.fullName.isNotBlank() && selectedRoom.fullName != title) {
                ExpandableText(selectedRoom.fullName, "房间全名")
            }
        }
        // 多楼翼楼栋（如 实验大楼/综合楼）：楼翼筛选；共享数据/宿舍公共区域的说明
        val wings = info?.wings.orEmpty()
        if (wings.size > 1) {
            LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "w-all") {
                    val active = state.selectedWing == null
                    Surface(
                        onClick = { vm.selectWing(null) },
                        modifier = Modifier.heightIn(min = 40.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = if (active) colors.primaryContainer else colors.surfaceVariant,
                        contentColor = if (active) colors.primary else colors.onSurface,
                    ) { Text("全部楼翼", Modifier.padding(horizontal = 12.dp, vertical = 7.dp), style = MaterialTheme.typography.labelMedium, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal) }
                }
                items(wings, key = { "w-$it" }) { wing ->
                    val active = state.selectedWing == wing
                    Surface(
                        onClick = { vm.selectWing(wing) },
                        modifier = Modifier.heightIn(min = 40.dp).semantics { contentDescription = "楼翼：$wing" + if (active) "，已选中" else "" },
                        shape = RoundedCornerShape(12.dp),
                        color = if (active) colors.primaryContainer else colors.surfaceVariant,
                        contentColor = if (active) colors.primary else colors.onSurface,
                    ) { Text(wing, Modifier.padding(horizontal = 12.dp, vertical = 7.dp), style = MaterialTheme.typography.labelMedium, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal) }
                }
            }
        }
        info?.indoorNote?.takeIf { it.isNotBlank() }?.let { note ->
            Text(note, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (facilities.isNotBlank()) {
            Text(
                "本层设施：$facilities", style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        state.indoorError?.let { message ->
            Text(message, style = MaterialTheme.typography.bodyMedium, color = colors.error)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            MapActionButton(
                if (floor?.classrooms?.isNotEmpty() == true) "同层教室" else "本层房间",
                Glyph.grid, { vm.setSameFloorOpen(true) }, Modifier.weight(1f),
            )
            if (state.navPrototypeEnabled && info != null && info.id in IndoorRouter.ROUTE_UI_BUILDINGS) {
                MapActionButton("室内路线", mapRouteIcon, onOpenIndoorRoute,
                    Modifier.weight(1f).semantics { contentDescription = "室内路线（原型）" }, primary = false)
            }
        }
        val quickRoom = state.roomName
        val quickLevel = state.roomLevel
        if (quickRoom != null && quickLevel != null &&
            (state.floorLevel != quickLevel || state.selectedRoomId == 0)
        ) {
            TextButton(
                onClick = vm::returnToRoom,
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
            ) {
                Text("回到 $quickRoom")
            }
        }
    }
}

@Composable
private fun SameFloorPanel(floor: IndoorFloor, selectedRoomId: Int, vm: CampusMapViewModel) {
    val colors = MaterialTheme.colorScheme
    val hasClassrooms = floor.classrooms.isNotEmpty()
    val rooms = remember(floor) {
        if (hasClassrooms) floor.classrooms else floor.rooms.filter {
            it.name.isNotBlank() && it.category !in setOf("corridor", "balcony", "wallst", "fjothers")
        }
    }
    val kinds = remember(rooms) {
        rooms.map { it.category }.filter { it.isNotBlank() }.distinct().sortedBy { roomCategoryLabel(it) ?: it }
    }
    var filterKind by rememberSaveable(floor.level) { mutableStateOf<String?>(null) }
    val visible = remember(rooms, filterKind) { rooms.filter { filterKind == null || it.category == filterKind } }
    val listState = rememberLazyListState()
    LaunchedEffect(floor.level, filterKind) {
        listState.scrollToItem(visible.indexOfFirst { it.id == selectedRoomId }.coerceAtLeast(0))
    }
    val title = if (hasClassrooms) "同层教室" else "本层房间"
    MapBottomPanel {
        MapPanelHeading(title, { vm.setSameFloorOpen(false) }, "${floor.label} · ${visible.size} 间", "关闭房间列表")
        if (kinds.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "all") { FilterChip(filterKind == null, { filterKind = null }, label = { Text("全部") }) }
                items(kinds, key = { it }) { kind ->
                    FilterChip(filterKind == kind, { filterKind = kind }, label = { Text(roomCategoryLabel(kind) ?: kind) })
                }
            }
        }
        if (visible.isEmpty()) {
            Text("本层暂无收录的房间", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        } else {
            LazyColumn(state = listState, modifier = Modifier.heightIn(max = 196.dp)) {
                items(visible, key = { it.key.ifBlank { "r-${it.id}" } }) { room ->
                    val subtitle = listOf(roomCategoryLabel(room.category).orEmpty(), room.fullName.takeIf { it != room.name }.orEmpty())
                        .filter { it.isNotBlank() }.joinToString(" · ")
                    MapPlaceRow(room.name, subtitle, Glyph.grid, selected = room.id == selectedRoomId, onClick = {
                        vm.selectRoom(room.id)
                        vm.setSameFloorOpen(false)
                    })
                }
            }
        }
    }
}

internal fun roomCategoryLabel(category: String): String? = when (category) {
    "classroom" -> "教室"
    "laboratory" -> "实验室"
    "scientific" -> "科研"
    "reading_room" -> "阅览室"
    "stack" -> "书库"
    "museum" -> "展馆"
    "office" -> "办公室"
    "staff_room" -> "教研"
    "study" -> "自习"
    "conference" -> "会议"
    "activity" -> "活动"
    "hall" -> "大厅"
    "auditorium" -> "报告厅"
    "lounge" -> "休息室"
    "duty" -> "值班"
    "reference" -> "参考"
    "wisdom_classroom" -> "智慧教室"
    "multi_media_Classroom" -> "多媒体"
    "management" -> "管理"
    "practice" -> "练习室"
    "exhibition" -> "展览"
    "business" -> "服务"
    "bathroom" -> "卫生间"
    "stairs" -> "楼梯"
    "elevator" -> "电梯"
    "corridor" -> "走廊"
    "balcony" -> "阳台"
    "bedroom" -> "寝室"
    "storeroom" -> "储藏"
    "distribution_room" -> "配电/设备"
    "waterhouse" -> "开水/水房"
    "watering_place" -> "饮水点"
    "cleaning" -> "保洁"
    "entrance" -> "出入口"
    "fjothers" -> "其他"
    "wallst" -> "墙面"
    else -> null
}

/** 画在画布里的比例尺：取 1/2/5×10^n 米的整齐长度。 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawScaleBar(
    cam: MapCamera, painter: MapLabelPainter, palette: MapPalette, left: Float, bottomY: Float,
) {
    if (cam.scale <= 0f) return
    val targetPx = 64.dp.toPx()
    val rawMeters = targetPx / cam.scale
    var magnitude = 1f
    while (magnitude * 10f <= rawMeters && magnitude < 100000f) magnitude *= 10f
    val nice = when {
        rawMeters >= magnitude * 5f -> magnitude * 5f
        rawMeters >= magnitude * 2f -> magnitude * 2f
        else -> magnitude
    }
    val barPx = nice * cam.scale
    if (barPx < 8f) return
    val label = if (nice >= 1000f) "${(nice / 1000f).let { if (it == it.toInt().toFloat()) it.toInt().toString() else it.toString() }} 公里" else "${nice.toInt()} 米"
    val layout = painter.layout(label, palette.labelMuted, 10f, bold = false)
    val y = bottomY
    val line = palette.labelMuted
    drawLine(line, Offset(left, y), Offset(left + barPx, y), strokeWidth = 2.dp.toPx())
    drawLine(line, Offset(left, y - 4.dp.toPx()), Offset(left, y), strokeWidth = 2.dp.toPx())
    drawLine(line, Offset(left + barPx, y - 4.dp.toPx()), Offset(left + barPx, y), strokeWidth = 2.dp.toPx())
    drawText(layout, topLeft = Offset(left, y - layout.size.height - 3.dp.toPx()))
}

/** 读屏等价入口：不依赖画布点选/多指，按西/中/东分组、区内按名称列全部楼栋；选中后关闭并定位。 */

internal fun CampusMapViewModel.setSameFloorOpen(open: Boolean) {
    _state.update { it.copy(sameFloorOpen = open && it.indoor) }
}

