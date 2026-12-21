package cn.nynu.campusdemo.feature.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope

/**
 * P4.11.3 地图页共享上下文：把相机/定位/选择/校准等已协调好的对象一次性传给地图画布、浮层按钮与对话框，
 * 避免 MapContent 通过几十个参数或散落的 Boolean 组合传递状态。
 */
@Stable
internal class MapScaffold(
    val state: CampusMapUiState,
    val vm: CampusMapViewModel,
    val manifest: CampusMapManifest,
    val outdoor: OutdoorMap,
    val palette: MapPalette,
    val painter: MapLabelPainter,
    val outdoorRender: OutdoorRenderCache,
    val staticBase: StaticBaseCache,
    val indoorRender: IndoorRenderCache?,
    val floor: IndoorFloor?,
    val controller: MapCameraController,
    val session: MapLocationSession,
    val view: MapCameraViewState,
    val wide: Boolean,
    val mapWidth: Float,
    val height: Float,
    val fitTop: Float,
    val fitBottom: Float,
    val topInset: Float,
    val bottomInset: Float,
    val sidebarWidthPx: Float,
    val fitCamera: MapCamera?,
    val viewBounds: MapBounds,
    val locationViewBounds: MapBounds,
    val minScale: Float,
    val maxScale: Float,
    val rasterMode: Boolean,
    val obliqueReady: Boolean?,
    val georef: ObliqueGeoref?,
    val obliqueLoader: ObliqueTileLoader,
    val pointIcons: PointIconStore,
    val roofMarkers: List<RoofAnchor>,
    val visiblePoints: List<PublicPoint>,
    val highlightedPointIds: Set<Int>,
    val correctedRoofShapes: Map<Int, MapShape>,
    val density: Density,
    val scope: CoroutineScope,
    val debugBuild: Boolean,
    val browseStore: MapBrowseStore,
    val createdElapsedMs: Long,
    val target: String?,
) {
    // 与右下工具列的 48dp 触点、8dp 间隔同步。整列外多留 4dp 的标签间距。
    val toolBounds: Rect = with(density) {
        val count = 2 + (if (obliqueReady == true && georef != null) 1 else 0) +
            (if (state.navPrototypeEnabled && !state.navPanelOpen) 1 else 0)
        val bottom = height - (if (wide) fitBottom else avoidBottom + 8.dp.toPx())
        Rect(mapWidth - 64.dp.toPx(), maxOf(avoidTop, bottom - (56 * count - 4).dp.toPx()),
            mapWidth, bottom + 4.dp.toPx())
    }
    val locationActive: Boolean get() = session.snapshot.markerVisible
    /** 顶部/底部浮层占位（竖屏用于标记避让；宽屏地图占满左侧，不避让）。 */
    val avoidTop: Float get() = if (wide) 0f else topInset
    val avoidBottom: Float get() = if (wide) 0f else bottomInset
}

@Composable
internal fun rememberDensity(): Density = LocalDensity.current
