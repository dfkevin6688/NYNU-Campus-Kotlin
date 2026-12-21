package cn.nynu.campusdemo.feature.map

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
import androidx.compose.ui.graphics.graphicsLayer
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
internal fun MapHeaderContent(
    state: CampusMapUiState,
    manifest: CampusMapManifest,
    vm: CampusMapViewModel,
    onBack: () -> Unit,
    onSearch: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var showBuildingList by rememberSaveable { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = colors.surface, contentColor = colors.onSurface,
        shadowElevation = 4.dp,
    ) {
        Row(Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(48.dp).semantics { contentDescription = "返回"; traversalIndex = 0f },
            ) { Mark(mapBackIcon, 22.dp) }
            Row(
                Modifier.weight(1f).heightIn(min = 50.dp)
                    .clickable(role = Role.Button, onClickLabel = "搜索地点", onClick = onSearch)
                    .semantics { traversalIndex = 1f }
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Mark(mapSearchIcon, 18.dp, colors.primary)
                Text(
                    if (state.indoor) state.selectedInfo?.name ?: "当前楼层" else "搜教室或地点",
                    color = if (state.indoor) colors.onSurface else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (!state.indoor) {
                VerticalDivider(Modifier.height(20.dp), color = colors.outlineVariant)
                IconButton(
                    onClick = { showBuildingList = true },
                    modifier = Modifier.size(48.dp).semantics { contentDescription = "楼栋列表"; traversalIndex = 2f },
                ) { Mark("M4 6H5M9 6H20M4 12H5M9 12H20M4 18H5M9 18H20", 22.dp, colors.primary) }
            }
        }
    }
    if (showBuildingList && !state.indoor && !state.searchOpen && state.tapCandidates.isEmpty()) {
        BuildingListDialog(state, manifest, vm, onDismiss = { showBuildingList = false })
    }
    if (state.indoor) FloorStrip(state, vm)
    else if (!state.navPanelOpen && state.selectedBuildingId == 0 && state.selectedPointId == 0 &&
        state.selectedPanoramaId.isBlank()) ZoneRow(state, manifest, vm)
}

/** 提示条 + 演示标记 + 地点卡/楼层卡/分类入口：竖屏在底部，宽屏在右侧栏滚动区。 */
@Composable
internal fun MapBottomContent(
    state: CampusMapUiState, vm: CampusMapViewModel, manifest: CampusMapManifest,
    onOpenPanoramaList: () -> Unit = {},
    onOpenRoutePanel: () -> Unit = {},
    routePanelVisible: Boolean = false,
    onCollapseRoutePanel: () -> Unit = {},
    location: MapLocationSnapshot,
    onOpenIndoorRoute: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val panelKey: Any = when {
        routePanelVisible && state.navPrototypeEnabled && (!state.indoor || state.navStage != StagedNavStage.IDLE) ->
            "nav-${state.navNavigating}-${state.navStage}-${state.navRoute?.signature}"
        state.indoor -> "indoor-${state.selectedPkg}-${state.sameFloorOpen}-${state.navStage}"
        state.selectedBuildingId != 0 -> "b-${state.selectedBuildingId}"
        state.selectedPointId != 0 -> "p-${state.selectedPointId}"
        state.selectedPanoramaId.isNotBlank() -> "pano-${state.selectedPanoramaId}"
        state.pointGroup != null -> "pg-${state.pointGroup}"
        state.category != null -> "cat-${state.category}"
        else -> "home"
    }
    MapPanelAppearance(panelKey) {
    state.notice?.let { text ->
        Surface(
            onClick = vm::dismissNotice,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = colors.inverseSurface,
            contentColor = colors.inverseOnSurface,
        ) {
            Text(
                text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    state.locationNotice?.takeIf { !state.navNavigating }?.let { notice ->
        Surface(
            onClick = vm::dismissLocationNotice, shape = RoundedCornerShape(12.dp),
            color = colors.inverseSurface, contentColor = colors.inverseOnSurface,
        ) {
            Text(notice, Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    if (state.demo) {
        Text(
            "合成示例数据 · 非真实校园",
            Modifier.padding(start = 4.dp).background(colors.surface.copy(alpha = .86f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
        )
    }
    // P4.12：逐段导航进行中即使已切到室内楼层也保留导航面板（展示入口/楼层/房间确认阶段）
    if (routePanelVisible && state.navPrototypeEnabled && (!state.indoor || state.navStage != StagedNavStage.IDLE)) {
        NavigationPanel(state, vm, location.markerVisible, onCollapseRoutePanel)
    }
    if (state.indoor) IndoorPanel(state, vm, manifest, onOpenIndoorRoute)
    else OutdoorPanel(state, vm, manifest, location, onOpenPanoramaList, onOpenRoutePanel, routePanelVisible)
    }
}

/** P4.13.6 克制的内容切换过渡：仅新内容轻微淡入并上移 10dp；不改布局测量、不阻塞点击，尊重系统动画时长设置。 */
@Composable
internal fun MapPanelAppearance(panelKey: Any, content: @Composable () -> Unit) {
    val alpha = remember(panelKey) { Animatable(0f) }
    val shift = remember(panelKey) { Animatable(1f) }
    LaunchedEffect(panelKey) {
        alpha.snapTo(0f)
        shift.snapTo(1f)
        launch { alpha.animateTo(1f, tween(170)) }
        launch { shift.animateTo(0f, tween(200)) }
    }
    Column(
        Modifier.fillMaxWidth().graphicsLayer {
            this.alpha = alpha.value
            translationY = shift.value * 10.dp.toPx()
        },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
internal fun ZoneRow(state: CampusMapUiState, manifest: CampusMapManifest, vm: CampusMapViewModel) {
    val colors = MaterialTheme.colorScheme
    val zones = remember(manifest) { listOf("all" to "全校") + manifest.zones.map { it.id to it.name } }
    // Keep each touch target 48dp tall while the visible segment stays compact.
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth(),
            shape = RoundedCornerShape(50),
            color = colors.surface, contentColor = colors.onSurface,
            shadowElevation = 2.dp,
        ) {
            Row(Modifier.padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                zones.forEachIndexed { index, (id, label) ->
                    val active = state.zone == id
                    Box(
                        Modifier.weight(1f).heightIn(min = 48.dp)
                            .selectable(active, role = Role.Tab) { vm.selectZone(id) }
                            .semantics { traversalIndex = 10f + index }
                            .padding(vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            modifier = Modifier.fillMaxWidth()
                                .background(if (active) colors.primary else Color.Transparent, RoundedCornerShape(50))
                                .padding(vertical = 7.dp),
                            color = if (active) colors.onPrimary else colors.onSurfaceVariant,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun FloorStrip(state: CampusMapUiState, vm: CampusMapViewModel) {
    val colors = MaterialTheme.colorScheme
    val floors = remember(state.floors) { state.floors?.values?.sortedBy { it.level }.orEmpty() }
    val active = floors.firstOrNull { it.level == state.floorLevel } ?: return
    val otherFloors = remember(floors, active) { floors.filter { it != active } }
    val listState = rememberLazyListState()
    LaunchedEffect(active, otherFloors) {
        val index = otherFloors.indexOfFirst { it.level > active.level }
        if (otherFloors.isNotEmpty()) listState.scrollToItem((if (index < 0) otherFloors.lastIndex else index - 1).coerceAtLeast(0))
    }
    Surface(
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        color = colors.surface, contentColor = colors.onSurface, shadowElevation = 2.dp,
    ) {
        Row(Modifier.padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                active.label, Modifier.clip(RoundedCornerShape(20.dp)).background(colors.primary)
                    .semantics { stateDescription = "当前楼层" }.padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleSmall, color = colors.onPrimary, fontWeight = FontWeight.SemiBold,
            )
            LazyRow(
                state = listState, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(otherFloors, key = { it.level }) { floor ->
                    Box(
                        Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp)
                            .selectable(false, role = Role.Tab) { vm.selectFloor(floor.level) }
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(floor.label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
        }
    }
}

@Composable
internal fun OutdoorPanel(
    state: CampusMapUiState, vm: CampusMapViewModel, manifest: CampusMapManifest,
    location: MapLocationSnapshot,
    onOpenPanoramaList: () -> Unit = {},
    onOpenRoutePanel: () -> Unit = {},
    routePanelVisible: Boolean = false,
) {
    val selected = state.selectedBuilding
    val selectedPoint = state.selectedPoint
    val selectedPanorama = state.selectedPanorama
    var showGroupPicker by rememberSaveable { mutableStateOf(false) }
    val categories = remember(state.outdoor, state.points) {
        state.outdoor?.let { mapBrowseCategories(it, state.points) }.orEmpty()
    }
    val active = state.pointGroup ?: state.category
    val category = categories.firstOrNull { it.id == active }
    // 路线面板打开时收起楼栋/点位卡片，避免两块大面板同时挤占地图可见区域
    val cardSuppressed = state.navPrototypeEnabled && routePanelVisible
    if (cardSuppressed) {
        // 只保留路线面板
    } else if (selected != null) {
        BuildingCard(state, selected, manifest, vm, onOpenRoutePanel)
    } else if (selectedPoint != null) {
        PointCard(selectedPoint, state, manifest, vm, onOpenRoutePanel)
    } else if (selectedPanorama != null) {
        PanoramaCard(selectedPanorama, vm)
    } else {
        if (category != null) {
            PointGroupPanel(category, manifest, location, vm,
                onClose = {
                    if (state.pointGroup != null) vm.selectPointGroup(null) else vm.selectCategory(null)
                },
                onMore = { showGroupPicker = true },
            )
        } else {
            if (state.showGroundPanorama || state.showAerialPanorama) {
                PanoramaActiveBar(state, onOpenPanoramaList)
            }
            CategoryChips(state, vm, onMore = { showGroupPicker = true })
        }
    }
    if (showGroupPicker && !state.searchOpen && !cardSuppressed) {
        PointGroupPickerDialog(categories, active, onSelect = {
            showGroupPicker = false
            if (it.id != active) vm.openBrowseCategory(it)
        }, onDismiss = { showGroupPicker = false })
    }
}

/** 默认卡片内的长文本：默认折叠 2 行，有溢出时才显示“展开/收起”。 */
@Composable
internal fun ExpandableText(text: String, label: String, modifier: Modifier = Modifier, collapsedLines: Int = 2) {
    val colors = MaterialTheme.colorScheme
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    var overflowed by remember(text) { mutableStateOf(false) }
    Column(modifier) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else collapsedLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded && it.hasVisualOverflow) overflowed = true },
        )
        if (overflowed || expanded) {
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            ) {
                Text(if (expanded) "收起$label" else "展开$label", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
