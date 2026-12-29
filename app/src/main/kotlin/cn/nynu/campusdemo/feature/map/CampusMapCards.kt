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

private const val mapPanoramaIcon = "M3 6H21V18H3ZM3 15L8 10L12 14L16 9L21 14"

@Composable
internal fun BuildingCard(
    state: CampusMapUiState, building: OutdoorBuilding, manifest: CampusMapManifest, vm: CampusMapViewModel,
    onOpenRoutePanel: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val info = state.selectedInfo
    val extra = state.extras[building.id]
    val zone = manifest.zoneName(building.zone).ifEmpty { manifest.zoneName(info?.zone.orEmpty()) }
    val floorLabels = info?.floors?.map { it.label }.orEmpty()
    val canFloors = floorLabels.isNotEmpty()
    val aliases = remember(info, extra, building) {
        (info?.aliases.orEmpty() + extra?.aliases.orEmpty())
            .map { it.trim() }.filter { it.isNotEmpty() && it != building.name }.distinct()
    }
    val cardFocus = remember(building.id) { FocusRequester() }
    val context = LocalContext.current
    val panoScene = state.panoramaForBuilding(building.id)
    var showMore by rememberSaveable(building.id) { mutableStateOf(false) }
    LaunchedEffect(building.id) { runCatching { cardFocus.requestFocus() } }
    val subtitle = listOf(zone, if (canFloors) "已收录 ${floorLabels.size} 层室内平面" else "暂无室内平面")
        .filter { it.isNotBlank() }.joinToString(" · ")
    MapBottomPanel(Modifier.focusRequester(cardFocus).focusable()) {
        MapPanelHeading(building.name.ifBlank { "未命名建筑" }, vm::clearSelection, subtitle, "取消选中")
        val brief = extra?.brief?.trim().orEmpty()
        state.indoorError?.let { message ->
            Text(message, style = MaterialTheme.typography.bodyMedium, color = colors.error)
        }
        // 主操作：查看楼层（主按钮，仅教学楼/图书馆等有室内平面时）+ 到这里（次按钮）
        if (canFloors || state.navPrototypeEnabled) {
            Row(
                Modifier.fillMaxWidth().padding(end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (canFloors) {
                    MapActionButton(if (state.indoorLoading) "正在打开" else "查看楼层", mapLayersIcon,
                        { vm.openFloors() }, Modifier.weight(1f), enabled = !state.indoorLoading, loading = state.indoorLoading)
                }
                if (state.navPrototypeEnabled) {
                    MapActionButton(
                        "到这里", mapRouteIcon,
                        {
                            vm.setNavEndForBuilding(building, state.selectedInfo?.name ?: building.name.ifBlank { building.rawName })
                            onOpenRoutePanel()
                        },
                        Modifier.weight(1f).semantics { contentDescription = "到这里：${state.selectedInfo?.name ?: building.name}" },
                        primary = !canFloors,
                    )
                }
            }
        }
        // 次操作：全景（仅存在可靠官方场景时）、展开更多（楼层/别名/室内说明）
        val hasMore = brief.isNotEmpty() || aliases.isNotEmpty() || canFloors || !info?.indoorNote.isNullOrBlank()
        if (panoScene != null || hasMore) {
            Row(
                Modifier.fillMaxWidth().padding(end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (hasMore) {
                    TextButton(
                        onClick = { showMore = !showMore },
                        modifier = Modifier.heightIn(min = 44.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        val label = when {
                            showMore -> "收起详情"
                            brief.isNotEmpty() -> "楼栋简介"
                            aliases.isNotEmpty() && canFloors -> "楼层与别名"
                            else -> "更多详情"
                        }
                        Text(label, style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.width(4.dp))
                        Mark(if (showMore) Glyph.chevronUp else Glyph.chevronDown, 15.dp)
                    }
                }
                Spacer(Modifier.weight(1f))
                if (panoScene != null) {
                    TextButton(
                        onClick = { openCampusPanorama(context, panoScene) },
                        modifier = Modifier.heightIn(min = 44.dp).semantics {
                            contentDescription = "查看官方${panoScene.kind.title}"
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) { Text("查看${panoScene.kind.title}", style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
        if (showMore) {
            if (brief.isNotEmpty()) {
                Text(brief, Modifier.padding(end = 6.dp), style = MaterialTheme.typography.bodyMedium)
            }
            if (canFloors) {
                Text(
                    "已确认楼层：${floorLabels.joinToString("、")}",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
            if (aliases.isNotEmpty()) {
                Text(
                    "又称：${aliases.joinToString("、")}", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
            info?.indoorNote?.takeIf { it.isNotBlank() }?.let { note ->
                Text(
                    note, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
        }
    }
}

/** P2.5 选中的官方全景点位卡：显示类型、名称、位置与在线打开按钮；不自动打开页面。 */
@Composable
internal fun PanoramaCard(scene: PanoramaScene, vm: CampusMapViewModel) {
    val context = LocalContext.current
    val subtitle = listOf(
        "学校官方${scene.kind.title} · 在线",
        scene.location.takeIf { it.isNotBlank() && it != scene.displayName }.orEmpty(),
    ).filter { it.isNotBlank() }.joinToString(" · ")
    MapBottomPanel {
        MapPanelHeading(scene.displayName, vm::clearPanoramaSelection, subtitle, "取消选中")
        MapActionButton("查看${scene.kind.title}", mapPanoramaIcon,
            { openCampusPanorama(context, scene) }, Modifier.fillMaxWidth())
    }
}

/** P2.5 全景点位列表：地面/航拍分组，选择后在地图上定位并显示地点卡（不直接打开页面）。 */
@Composable
internal fun PanoramaListDialog(
    scenes: List<PanoramaScene>,
    selectedId: String,
    onSelect: (PanoramaScene) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ground = remember(scenes) { scenes.filter { it.kind == PanoramaKind.GROUND } }
    val aerial = remember(scenes) { scenes.filter { it.kind == PanoramaKind.AERIAL } }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        title = {
            Text(
                "全景与航拍点位", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                item(key = "sec-ground") {
                    Text(
                        "地面全景 · ${ground.size} 处", Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.labelLarge, color = colors.primary, fontWeight = FontWeight.SemiBold,
                    )
                }
                items(ground, key = { "g-${it.id}" }) { scene -> PanoramaListRow(scene, scene.id == selectedId, onSelect) }
                item(key = "sec-aerial") {
                    Text(
                        "航拍校园 · ${aerial.size} 处", Modifier.padding(start = 4.dp, top = 10.dp, bottom = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.labelLarge, color = colors.primary, fontWeight = FontWeight.SemiBold,
                    )
                }
                items(aerial, key = { "a-${it.id}" }) { scene -> PanoramaListRow(scene, scene.id == selectedId, onSelect) }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("关闭") }
        },
    )
}

@Composable
internal fun PanoramaListRow(scene: PanoramaScene, selected: Boolean, onSelect: (PanoramaScene) -> Unit) {
    val subtitle = listOf(scene.kind.title, scene.location.takeIf { it != scene.displayName }.orEmpty())
        .filter { it.isNotBlank() }.joinToString(" · ")
    MapPlaceRow(scene.displayName, subtitle, mapPanoramaIcon, { onSelect(scene) }, selected = selected)
}

/** P1 公共点位详情卡：类型图标、名称、所属分类/区域/位置、有效简介；空字段隐藏。 */
@Composable
internal fun PointCard(
    point: PublicPoint, state: CampusMapUiState, manifest: CampusMapManifest, vm: CampusMapViewModel,
    onOpenRoutePanel: () -> Unit = {},
) {
    val brief = point.brief.trim()
    val memo = point.memo.trim().takeIf { it.isNotBlank() && it != brief }
    MapBottomPanel {
        MapPanelHeading(point.name, vm::clearPointSelection, PointGroups.subtitle(point, manifest), "取消选中")
        if (state.navPrototypeEnabled) {
            MapActionButton(
                "到这里", mapRouteIcon,
                {
                    vm.setNavEndForPoint(point)
                    onOpenRoutePanel()
                },
                Modifier.fillMaxWidth().semantics { contentDescription = "到这里：${point.name}" },
            )
        }
        if (brief.isNotEmpty()) ExpandableText(brief, label = "简介")
        memo?.let { ExpandableText(it, label = "备注") }
    }
}

/** 全景/航拍图层开启时的简短提示条：显示已开启内容并提供点位列表入口（不堆叠按钮）。 */
@Composable
internal fun PanoramaActiveBar(state: CampusMapUiState, onOpenPanoramaList: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val g = state.panoramas.count { it.available && it.kind == PanoramaKind.GROUND }
    val a = state.panoramas.count { it.available && it.kind == PanoramaKind.AERIAL }
    val parts = buildList {
        if (state.showGroundPanorama && g > 0) add("地面全景 $g 处")
        if (state.showAerialPanorama && a > 0) add("航拍 $a 处")
    }.joinToString(" · ")
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = colors.surface,
        contentColor = colors.onSurface,
        shadowElevation = 1.dp, tonalElevation = 0.dp,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "已开启：$parts", modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            TextButton(
                onClick = onOpenPanoramaList,
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) { Text("点位列表") }
        }
    }
}
