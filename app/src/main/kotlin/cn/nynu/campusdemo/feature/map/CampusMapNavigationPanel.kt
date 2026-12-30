package cn.nynu.campusdemo.feature.map

import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.Glyph
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.rememberLazyListState

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * P4.2/P4.3/P4.12/P4.13 步行路线与动态导航面板（Debug 原型）：
 * - 预览：突出目的地、距离、预计时间、开始导航；入口未核实时明确仅到附近道路；
 * - 导航中：突出当前方向、下一步动作、下一段距离、剩余距离/时间、退出导航、回到当前位置；
 * - 入口已现场确认且室内路线可达时显示“逐段确认”阶段（进入建筑→楼层→房间均由用户手动确认，绝不自动猜测）；
 * - 技术参数（已走/到路线距离/吸附偏差）折叠到“调试”区域，不干扰主要信息。
 */
private val NavOkGreen = Color(0xFF1B8F5A)

@Composable
internal fun NavigationPanel(
    state: CampusMapUiState,
    vm: CampusMapViewModel,
    locationActive: Boolean,
    onCollapse: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val route = state.navRoute
    val progress = state.navProgress
    val plan = state.navStaged
    val stage = state.navStage
    var showDebug by remember { mutableStateOf(false) }
    var promptDismissed by remember(stage) { mutableStateOf(false) }
    MapBottomPanel(Modifier.semantics { traversalIndex = 15f }) {
        if (state.navNavigating) {
            val canGuide = locationActive && !state.indoor
            val headingText = when {
                state.navArrived -> "已到达目的地附近"
                !canGuide && !state.indoor -> "等待定位"
                canGuide && progress != null -> progress.direction.label
                else -> "步行导航"
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (canGuide && progress != null && !state.navArrived) {
                    Box(Modifier.size(48.dp).background(colors.primaryContainer, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center) {
                        Mark(navDirectionIcon(progress.direction), 24.dp, colors.onPrimaryContainer)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(headingText, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    if (progress != null && !state.navArrived && !state.indoor) {
                        val remaining = "${progress.remainingMetersRounded} 米 · 约 ${navEtaText(progress.remainingSec)}"
                        Text(if (canGuide) "剩余 $remaining" else "上次更新 · $remaining",
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                }
            }
            if (canGuide && progress != null && !state.navArrived) {
                Text(nextActionText(progress), style = MaterialTheme.typography.bodyMedium)
            }
            if (!canGuide && !state.indoor && !state.navArrived) {
                Text("定位恢复后继续更新方向和距离", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (plan != null && stage != StagedNavStage.IDLE) {
                StagedNavigationBlock(state, vm, plan, stage, promptDismissed) { promptDismissed = true }
            }
            state.navNotice?.takeIf { !state.navArrived }?.let { message ->
                Text(message, style = MaterialTheme.typography.bodySmall, color = colors.primary)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MapActionButton("退出导航", mapCloseIcon, vm::endLiveNavigation)
                TextButton(onClick = vm::recenterNavigation, enabled = canGuide, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("回到当前位置")
                }
            }
        } else {
            MapPanelHeading("步行路线", onCollapse, "试验 · 未实测", closeLabel = "收起路线面板")
            RouteEndpoints(state, vm, locationActive)
            if (state.navStartX == null && state.navEndX == null && state.navPick == null) {
                Text("可在地图上选点，也可从搜索结果点「到这里」。",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (state.navPick != null) {
                val label = if (state.navPick == NavPickTarget.START) "起点" else "终点"
                Text("在地图上点选${label}附近的可通行道路", style = MaterialTheme.typography.bodySmall, color = colors.primary)
            }
            if (route?.ok == true) {
                Text("约 ${ceil(route.lengthM).toInt()} 米 · 步行约 ${route.walkMinutesApprox} 分钟",
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.primary)
            } else if (route != null) {
                Text(route.reason?.label ?: "暂无可用路线", style = MaterialTheme.typography.bodyMedium, color = colors.error)
            }
            if (route?.ok == true && route.unverifiedTransfer) {
                Text("路线经过未核实路口，请留意实际通行",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (state.navEndX != null && state.navEndConfirmedEntrance) {
                Text("已确认入口 · 路线规划至该入口",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            } else if (state.navEndX != null && state.navEndUnverified) {
                Text("入口未核实 · 仅规划至附近可通行道路",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            } else if (plan?.ready == true) {
                Text("入口已确认 · 进入建筑、楼层和房间时需逐段确认",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (!state.navEndConfirmedEntrance && state.navEndCandidates.size > 1) {
                val chosenLen = state.navEndCandidates.firstOrNull { it.selected }?.routeLengthM
                val shortestAlt = state.navEndCandidates.filter { !it.selected }
                    .mapNotNull { it.routeLengthM }.minOrNull()
                when {
                    chosenLen != null && shortestAlt != null &&
                        shortestAlt < chosenLen - maxOf(150f, chosenLen * 0.2f) ->
                        Text("附近另有更短道路候选（约 ${ceil(shortestAlt).toInt()} 米），但入口未核实，未自动切换",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    state.navEndCandidates.any { !it.selected && it.routeLengthM != null } ->
                        Text("附近有 ${state.navEndCandidates.size} 条道路候选，入口均未核实，仅规划至最近道路",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    else -> Unit
                }
            }
            state.navTargetRoomLabel.takeIf { it.isNotBlank() && it != state.navEndLabel }?.let {
                Text("目标教室 $it", style = MaterialTheme.typography.bodySmall)
            }
            state.navStageNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.primary) }
            state.navNotice?.takeIf { it != route?.reason?.label }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (route?.ok == true || state.navStartX != null || state.navEndX != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (route?.ok == true) {
                        MapActionButton("开始导航", mapHeadUpIcon, vm::startLiveNavigation, Modifier.weight(1f), enabled = locationActive)
                    } else Spacer(Modifier.weight(1f))
                    TextButton(onClick = vm::clearNavRoute, modifier = Modifier.heightIn(min = 48.dp)) { Text("清除") }
                }
            }
            if (route?.ok == true && !locationActive) {
                Text("开始导航需要有效的实时定位", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
        if (route != null) {
            TextButton(
                onClick = { showDebug = !showDebug }, modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 4.dp),
            ) {
                Mark(if (showDebug) Glyph.chevronUp else Glyph.chevronDown, 15.dp)
                Spacer(Modifier.width(6.dp))
                Text(if (showDebug) "收起调试" else "路线调试", style = MaterialTheme.typography.labelMedium)
            }
            if (showDebug) {
                Text("离线步行路网 · 起点吸附 ${route.startSnapM.toInt()} 米 · 终点吸附 ${route.endSnapM.toInt()} 米",
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                state.navEndCandidates.forEach { candidate ->
                    Text(
                        "候选道路 ${candidate.roadId} · 距楼 ${candidate.distanceM.roundToInt()} 米 · " +
                            (candidate.routeLengthM?.let { "路线约 ${ceil(it).toInt()} 米" } ?: "不可达") +
                            (if (candidate.deadEnd) " · 末端支路" else "") +
                            (if (candidate.selected) " · 当前" else ""),
                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                    )
                }
                if (progress != null) {
                    Text("已走约 ${progress.progressM.toInt()} 米 · 到路线 ${progress.distanceToRouteM.toInt()} 米" +
                        if (progress.offRoute) " · 已偏航" else "",
                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
                state.navContinuous?.notices?.lastOrNull()?.takeIf { it.isNotBlank() && it != state.navNotice }?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun RouteEndpoints(state: CampusMapUiState, vm: CampusMapViewModel, locationActive: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val startAction: (@Composable () -> Unit)? = if (locationActive && state.navStartLabel != "当前位置") {
                {
                    TextButton(
                        onClick = vm::useCurrentLocationAsNavStart, modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) { Text("当前位置", style = MaterialTheme.typography.labelMedium) }
                }
            } else null
            RouteEndpointRow("起点", state.navStartLabel, true, state.navPick == NavPickTarget.START,
                { vm.setNavPick(if (state.navPick == NavPickTarget.START) null else NavPickTarget.START) }, startAction)
            HorizontalDivider(color = colors.outlineVariant)
            RouteEndpointRow("终点", state.navEndLabel, false, state.navPick == NavPickTarget.END,
                { vm.setNavPick(if (state.navPick == NavPickTarget.END) null else NavPickTarget.END) })
        }
        IconButton(
            onClick = vm::swapNavEndpoints, enabled = state.navStartX != null && state.navEndX != null,
            modifier = Modifier.size(48.dp).semantics { contentDescription = "交换起终点" },
        ) { Mark("M8 20V4M4 8L8 4L12 8M16 4V20M12 16L16 20L20 16", 21.dp) }
    }
}

/** P4.12 逐段确认块：进入建筑/到达楼层/到达房间均等待用户确认，不自动推断。 */
@Composable
private fun StagedNavigationBlock(
    state: CampusMapUiState, vm: CampusMapViewModel, plan: StagedNavPlan, stage: StagedNavStage,
    promptDismissed: Boolean, onDismissPrompt: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val order = listOf(StagedNavStage.OUTDOOR, StagedNavStage.INDOOR_VERTICAL, StagedNavStage.INDOOR_ROOM, StagedNavStage.DONE)
    val index = (order.indexOf(stage).takeIf { it >= 0 } ?: 0) + 1
    Surface(shape = RoundedCornerShape(14.dp), color = colors.primaryContainer.copy(alpha = .55f)) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                "逐段确认 $index/4 · ${stage.label}",
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = colors.primary,
            )
            when (stage) {
                StagedNavStage.OUTDOOR -> {
                    Text(
                        "前往${plan.buildingName}的${plan.entrance?.name?.takeIf { it.isNotBlank() } ?: "建筑入口"}（${plan.entranceFloorLabel}，入口已现场确认）。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (state.navStagePrompt && !promptDismissed) {
                        Surface(shape = RoundedCornerShape(12.dp), color = colors.surface) {
                            Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("是否已进入${plan.buildingName}？", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text(
                                    "距入口约 ${state.navPromptDistanceM?.toInt()?.coerceAtLeast(0) ?: 0} 米。应用不会自动判断你已进楼，需要你手动确认。",
                                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Button(
                                        onClick = vm::confirmEnteredBuilding,
                                        modifier = Modifier.heightIn(min = 44.dp), shape = RoundedCornerShape(12.dp),
                                    ) { Text("已进入建筑") }
                                    TextButton(onClick = onDismissPrompt, modifier = Modifier.heightIn(min = 44.dp)) { Text("还没进入") }
                                }
                            }
                        }
                    } else if (state.navPromptDistanceM != null) {
                        Text(
                            "距入口约 ${requireNotNull(state.navPromptDistanceM).toInt().coerceAtLeast(0)} 米；走近后会询问“是否已进入”，不会自动切换。",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            "接近入口后会询问“是否已进入${plan.buildingName}”，由你确认后才进入室内引导。",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        )
                    }
                }
                StagedNavStage.INDOOR_VERTICAL -> {
                    Text(
                        "已确认进入${plan.buildingName}：入口在${plan.entranceFloorLabel}，请前往${plan.verticalHint}。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    plan.indoorRoute?.steps?.takeIf { it.isNotEmpty() }?.let { steps ->
                        Text(steps.joinToString(" → "), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                    Button(
                        onClick = vm::confirmReachedFloor,
                        modifier = Modifier.heightIn(min = 44.dp), shape = RoundedCornerShape(12.dp),
                    ) { Text("已到达${plan.targetFloorLabel}") }
                    Text("确认已到达目标楼层后，才显示该层室内路线；也可在下方楼层条手动切换查看。", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
                StagedNavStage.INDOOR_ROOM -> {
                    Text(
                        "已确认到达${plan.targetFloorLabel}：沿本层室内路线前往${plan.roomLabel}。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    plan.indoorRoute?.steps?.takeIf { it.isNotEmpty() }?.let { steps ->
                        Text(steps.joinToString(" → "), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                    Button(
                        onClick = vm::confirmArrivedRoom,
                        modifier = Modifier.heightIn(min = 44.dp), shape = RoundedCornerShape(12.dp),
                    ) { Text("已到达${plan.roomLabel}") }
                }
                StagedNavStage.DONE -> {
                    Text("已确认到达${plan.roomLabel}。可点下方“退出导航”结束本次导航。", style = MaterialTheme.typography.bodySmall)
                }
                StagedNavStage.IDLE -> Unit
            }
            state.navStageNotice?.let { n ->
                Text(
                    n, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                    modifier = Modifier.clickable { vm.dismissStagedNotice() },
                )
            }
        }
    }
}

private fun navEtaText(sec: Int): String = if (sec >= 60) "${(sec + 59) / 60} 分钟" else "$sec 秒"

private fun nextLegMeters(p: NavProgress): Int {
    val pts = p.remainingPoints
    if (pts.size < 4) return 0
    return ceil(kotlin.math.hypot(pts[2] - pts[0], pts[3] - pts[1])).toInt()
}

private fun nextActionText(p: NavProgress): String {
    val leg = nextLegMeters(p)
    return when (p.direction) {
        NavDirection.STRAIGHT -> if (leg > 0) "下一步：沿蓝色路线直行（下一段约 $leg 米）" else "下一步：沿蓝色路线直行"
        NavDirection.LEFT -> "下一步：前方${if (leg > 0) "约 $leg 米处" else ""}向左转"
        NavDirection.RIGHT -> "下一步：前方${if (leg > 0) "约 $leg 米处" else ""}向右转"
        NavDirection.TURN_BACK -> "方向提示：可能需要掉头，请核对地图朝向"
        NavDirection.UNKNOWN -> "下一步：沿蓝色路线前行（朝向待传感器稳定）"
    }
}

private fun navDirectionIcon(direction: NavDirection): String = when (direction) {
    NavDirection.LEFT -> "M18 20V13Q18 8 13 8H4M9 3L4 8L9 13"
    NavDirection.RIGHT -> "M6 20V13Q6 8 11 8H20M15 3L20 8L15 13"
    NavDirection.TURN_BACK -> "M18 20V9A6 6 0 0 0 6 9V17M2 13L6 17L10 13"
    else -> "M12 21V4M6 10L12 4L18 10"
}

@Composable
private fun RouteEndpointRow(
    label: String, value: String, start: Boolean, active: Boolean, onPick: () -> Unit,
    action: (@Composable () -> Unit)? = null,
    emptyLabel: String = "在地图选点",
) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onPick)
                .semantics { contentDescription = "$label，${value.ifBlank { "未选择" }}，$emptyLabel" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Mark(
                if (start) "M5 12A7 7 0 1 0 19 12A7 7 0 1 0 5 12ZM12 10V14M10 12H14" else Glyph.pin,
                19.dp, if (start) NavOkGreen else colors.error,
            )
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Text(
                    if (active) "正在地图选点" else value.ifBlank { emptyLabel },
                    style = MaterialTheme.typography.bodyMedium, color = if (active) colors.primary else colors.onSurface,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Mark(if (value.isBlank()) Glyph.arrow else mapFitIcon, 16.dp, colors.onSurfaceVariant)
        }
        action?.invoke()
    }
}

/** P4 室内路线原型结果条：分楼层切换查看路线，显示文字步骤与不可达原因。 */
@Composable
internal fun IndoorRoutePanel(state: CampusMapUiState, vm: CampusMapViewModel) {
    val route = state.indoorRoute ?: return
    val colors = MaterialTheme.colorScheme
    val floors = state.floors.orEmpty()
    val currentIndex = route.floorOrder.indexOf(state.floorLevel)
    val nextLevel = if (currentIndex < 0) route.floorOrder.firstOrNull() else route.floorOrder.getOrNull(currentIndex + 1)
    var showEvidence by remember(route) { mutableStateOf(false) }
    val levelScroll = rememberLazyListState()
    LaunchedEffect(currentIndex) {
        if (currentIndex >= 0) levelScroll.scrollToItem(currentIndex)
    }
    MapBottomPanel {
        MapPanelHeading("室内路线（原型）", vm::clearIndoorRoute, "几何推断 · 未实测", "清除室内路线")
        Text("${route.startLabel.ifBlank { "起点" }} → ${route.endLabel.ifBlank { "终点" }}",
            style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (route.ok) {
            Text("约 ${ceil(route.totalLengthM).toInt()} 米 · ${state.indoorPreference.label}",
                style = MaterialTheme.typography.bodyMedium, color = colors.primary)
            if (route.floorOrder.size > 1) {
                LazyRow(state = levelScroll, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(route.floorOrder, key = { it }) { level ->
                        val label = floors[level]?.label ?: if (level < 0) "地下${-level}层" else "${level + 1}楼"
                        FilterChip(
                            selected = state.floorLevel == level,
                            onClick = { vm.focusIndoorRouteLevel(level) },
                            label = { Text(if (route.levelPolyline(level) != null) label else "$label · 换层") },
                        )
                    }
                }
                nextLevel?.let { level ->
                    val label = floors[level]?.label.orEmpty()
                    if (label.isNotBlank()) {
                        MapActionButton("下一层 · $label", mapLayersIcon, vm::nextIndoorRouteLevel, primary = false)
                    }
                }
            }
            Text(route.steps.joinToString(" → "), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            TextButton(onClick = { showEvidence = !showEvidence }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (showEvidence) "收起路线依据" else "查看路线依据")
            }
            if (showEvidence) {
                Text("门候选由房间和走廊边界推断。楼梯或电梯缺乏对齐证据时不可达。室内路线没有实时定位。",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (route.evidence.isNotEmpty()) {
                    Text(route.evidence.joinToString("、") { it.label }, style = MaterialTheme.typography.bodySmall)
                }
            }
        } else {
            Text(route.reason ?: "暂无可达路线", style = MaterialTheme.typography.bodyMedium, color = colors.error)
        }
    }
}

private enum class IndoorEndpoint { START, END }

@Composable
internal fun IndoorRouteDialog(
    floors: Map<Int, IndoorFloor>,
    currentLevel: Int?,
    currentRoomId: Int,
    currentPreference: IndoorVerticalPreference,
    onConfirm: (String, String, IndoorVerticalPreference) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val rooms = remember(floors) { IndoorRouter.selectableRooms(floors) }
    val floorByRoom = remember(floors) {
        buildMap {
            floors.values.forEach { floor -> floor.rooms.forEach { room -> put(room.key, floor) } }
        }
    }
    val levels = remember(rooms, floorByRoom) {
        rooms.mapNotNull { floorByRoom[it.key] }.distinctBy { it.level }.sortedBy { it.level }
    }
    val room = rooms.firstOrNull { it.id == currentRoomId && floorByRoom[it.key]?.level == currentLevel }
    var fromKey by rememberSaveable { mutableStateOf(room?.key.orEmpty()) }
    var toKey by rememberSaveable { mutableStateOf("") }
    var preference by rememberSaveable { mutableStateOf(currentPreference) }
    var picking by rememberSaveable { mutableStateOf<IndoorEndpoint?>(null) }
    val endpoint = picking
    val roomByKey = remember(rooms) { rooms.associateBy { it.key } }
    fun label(key: String): String {
        val place = roomByKey[key] ?: return ""
        return listOf(floorByRoom[key]?.label.orEmpty(), place.name).filter { it.isNotBlank() }.joinToString(" · ")
    }

    if (endpoint == null) {
        MapListDialog("室内路线（原型）", "关闭室内路线", onDismiss) {
            RouteEndpointRow("起点", label(fromKey), true, false, { picking = IndoorEndpoint.START }, emptyLabel = "选择房间")
            HorizontalDivider(color = colors.outlineVariant)
            RouteEndpointRow("终点", label(toKey), false, false, { picking = IndoorEndpoint.END }, emptyLabel = "选择房间")
            Text("跨层偏好", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IndoorVerticalPreference.entries.forEach { option ->
                    FilterChip(preference == option, { preference = option }, label = { Text(option.label) })
                }
            }
            Text("路线由室内平面几何推断，尚未实测。",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            MapActionButton("规划路线", mapRouteIcon, { onConfirm(fromKey, toKey, preference) },
                Modifier.fillMaxWidth(), enabled = fromKey in roomByKey && toKey in roomByKey)
        }
    } else {
        val selectedKey = if (endpoint == IndoorEndpoint.START) fromKey else toKey
        val initialLevel = floorByRoom[selectedKey]?.level ?: currentLevel
        var level by rememberSaveable(endpoint) { mutableStateOf(initialLevel?.takeIf { l -> levels.any { it.level == l } } ?: levels.firstOrNull()?.level) }
        val visibleRooms = remember(rooms, level) { rooms.filter { floorByRoom[it.key]?.level == level } }
        val list = rememberLazyListState()
        LaunchedEffect(level) { list.scrollToItem(visibleRooms.indexOfFirst { it.key == selectedKey }.coerceAtLeast(0)) }
        MapListDialog(
            if (endpoint == IndoorEndpoint.START) "选择起点房间" else "选择终点房间",
            "返回路线设置", { picking = null },
        ) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(levels, key = { it.level }) { floor ->
                    FilterChip(level == floor.level, { level = floor.level }, label = { Text(floor.label) })
                }
            }
            if (visibleRooms.isEmpty()) {
                Text("本楼暂无可选房间", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            } else {
                LazyColumn(state = list, modifier = Modifier.heightIn(max = 320.dp)) {
                    items(visibleRooms, key = { it.key }) { place ->
                        val subtitle = listOf(floorByRoom[place.key]?.label.orEmpty(),
                            place.fullName.takeIf { it != place.name }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
                        MapPlaceRow(place.name, subtitle, Glyph.grid, selected = selectedKey == place.key, onClick = {
                            if (endpoint == IndoorEndpoint.START) fromKey = place.key else toKey = place.key
                            picking = null
                        })
                    }
                }
            }
        }
    }
}
