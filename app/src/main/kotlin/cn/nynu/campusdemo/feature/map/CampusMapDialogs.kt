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

// 24-unit 线性图标（与 Glyph 同一套画法）

@Composable
internal fun BuildingListDialog(
    state: CampusMapUiState,
    manifest: CampusMapManifest,
    vm: CampusMapViewModel,
    onDismiss: () -> Unit,
) {
    val outdoor = state.outdoor ?: return
    val zones = remember(outdoor, manifest) {
        val collator = java.text.Collator.getInstance(java.util.Locale.CHINA)
        val comparator = Comparator<OutdoorBuilding> { a, b ->
            collator.compare(a.name, b.name).takeIf { it != 0 } ?: a.id.compareTo(b.id)
        }
        val named = outdoor.buildings.filter { it.name.isNotBlank() }
        val knownZones = manifest.zones.map { it.id }
        val grouped = named.groupBy { if (it.zone in knownZones) it.zone else "" }
        (knownZones + "").mapNotNull { zone ->
            grouped[zone]?.let { zone to it.sortedWith(comparator) }
        }.toMap()
    }
    val duplicates = remember(outdoor) { outdoor.buildings.groupingBy { it.name }.eachCount() }
    val initialZone = state.selectedBuilding?.zone?.takeIf { it in zones } ?: state.zone.takeIf { it in zones }
    var zone by rememberSaveable { mutableStateOf(initialZone ?: zones.keys.firstOrNull().orEmpty()) }
    val buildings = zones[zone].orEmpty()
    val listState = rememberLazyListState()
    LaunchedEffect(zone) {
        val index = buildings.indexOfFirst { it.id == state.selectedBuildingId }
        listState.scrollToItem(index.coerceAtLeast(0))
    }
    MapListDialog("楼栋列表", "关闭楼栋列表", onDismiss) {
        if (zones.size > 1) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                zones.keys.forEach { id ->
                    FilterChip(zone == id, { zone = id }, label = { Text(manifest.zoneName(id).ifBlank { "其他" }) })
                }
            }
        }
        Text("${buildings.size} 栋", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(state = listState, modifier = Modifier.heightIn(max = 380.dp)) {
            items(buildings, key = { it.id }) { building ->
                val status = if (building.hasIndoor) "可查看楼层" else "暂无室内平面"
                val subtitle = if ((duplicates[building.name] ?: 0) > 1) "$status · 地图编号 ${building.id}" else status
                MapPlaceRow(
                    building.name, subtitle, mapBuildingIcon(building.category),
                    onClick = { vm.selectBuilding(building.id); onDismiss() },
                    selected = state.selectedBuildingId == building.id,
                )
            }
        }
    }
}

/** 室外楼栋候选 / 室内房间候选：标题读“找到 N 个可能的位置，请选择”，逐项读区域、楼名、楼层、房号；不自动选中。 */
@Composable
internal fun TapCandidateDialog(
    candidates: List<MapTapCandidate>,
    onChoose: (MapTapCandidate) -> Unit,
    onDismiss: () -> Unit,
) {
    MapListDialog(candidateTitle(candidates.size), "关闭候选列表", onDismiss) {
        LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(candidates, key = { it.key }) { candidate ->
                val building = candidate.kind == TapCandidateKind.BUILDING
                val title = if (building) candidate.buildingName else candidate.roomName.orEmpty().ifBlank { "未命名房间" }
                val subtitle = if (building) {
                    listOf(candidate.zoneName, "楼栋", "可查看楼层".takeIf { candidate.buildingPkg != 0 }.orEmpty())
                } else {
                    listOf(candidate.zoneName, candidate.buildingName, candidate.floorLabel.orEmpty(), candidate.roomType ?: "房间")
                }
                MapPlaceRow(title, subtitle.filter { it.isNotBlank() }.joinToString(" · "),
                    if (building) mapLessonIcon else Glyph.grid, onClick = { onChoose(candidate) })
            }
        }
    }
}
