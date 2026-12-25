package cn.nynu.campusdemo.feature.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

internal data class CampusMapViewport(
    val fitCamera: MapCamera?,
    val viewBounds: MapBounds,
    val locationViewBounds: MapBounds,
    val minScale: Float,
    val maxScale: Float,
)

/** Bounds and scale limits for the current raster or vector viewport. */
@Composable
internal fun rememberMapViewport(
    state: CampusMapUiState,
    residentialRegion: MapLodRegion,
    obliqueLoader: ObliqueTileLoader,
    georef: ObliqueGeoref?,
    obliqueReady: Boolean?,
    rasterMode: Boolean,
    mapWidth: Float,
    height: Float,
    fitTop: Float,
    fitBottom: Float,
    wide: Boolean,
    density: Density,
): CampusMapViewport {
    val manifest = checkNotNull(state.manifest)
    val outdoor = checkNotNull(state.outdoor)
    val floor = state.floor
    val selectedPoint = state.selectedPoint
    val selectedBuilding = state.selectedBuilding
    val logicalBounds: MapBounds = remember(floor, state.selectedBuildingId, selectedBuilding, selectedPoint, state.zone, manifest, outdoor) {
        when {
            floor != null -> floor.bounds
            selectedBuilding != null -> selectedBuilding.shape.bounds
            selectedPoint != null -> MapBounds(selectedPoint.x - 70f, selectedPoint.y - 70f, selectedPoint.x + 70f, selectedPoint.y + 70f)
            state.zone != "all" -> manifest.zone(state.zone)?.bounds ?: outdoor.bounds
            // 默认全景取景：适度减少最南侧专家公寓住宅尾部占用，优先常用教学/生活/图书馆/体育区；
            // 真实坐标、搜索/导航定位与最小缩放（仍可查看完整全校）不变。
            else -> defaultCampusFramingBounds(outdoor, residentialRegion)
        }
    }
    val framingBounds: MapBounds = remember(rasterMode, logicalBounds, georef, obliqueReady, outdoor, state.zone, state.selectedBuildingId, state.selectedPointId) {
        if (rasterMode && georef != null) {
            if (state.selectedBuildingId != 0 || state.selectedPointId != 0) {
                georef.boundsToRaster(logicalBounds)
            } else {
                // 先投影每栋楼再合并，避免把分区外包矩形的空角也旋转进视口；全校默认取景适当减少最南端住宅尾部占用。
                val zoneBuildings = defaultFramingBuildings(outdoor, residentialRegion, state.zone)
                val all = zoneBuildings.asSequence()
                    .map { georef.boundsToRaster(it.shape.bounds) }
                    .filter { it.isValid }
                    .reduceOrNull { bounds, next -> bounds.union(next) }
                    ?: georef.boundsToRaster(logicalBounds)
                if (state.zone == "all") all.expand(105f) else {
                    // 中、东区的宿舍延伸到远端，切区时先聚焦教学楼群，仍可拖到整个校园。
                    val local = zoneBuildings.filter { it.category == "teaching" || it.category == "library" }
                        .map { georef.boundsToRaster(it.shape.bounds) }
                        .reduceOrNull { bounds, next -> bounds.union(next) }
                    val radius = maxOf(400f, (local?.width ?: 0f) / 2f + 60f)
                    if (local == null || all.width <= 2f * radius) all.expand(30f)
                    else {
                        val center = local.centerX.coerceIn(all.minX + radius, all.maxX - radius)
                        MapBounds(center - radius, local.centerY - radius, center + radius, local.centerY + radius)
                    }
                }
            }
        } else logicalBounds
    }
    val fitCamera: MapCamera? = remember(framingBounds, mapWidth, height, fitTop, fitBottom, floor != null, floor?.bounds, rasterMode, georef, state.selectedPointId) {
        if (floor != null) {
            val pad = with(density) { 12.dp.toPx() }
            MapCameraMath.fit(floor.bounds.expand(2.5f), mapWidth, height, pad, fitTop, fitBottom)
        } else if (state.selectedBuildingId != 0 && selectedBuilding != null) {
            val pad = with(density) { 22.dp.toPx() }
            val raster = rasterMode && georef != null
            val focus = selectedBuilding.shape.bounds.expand(if (raster) 48f else 22f)
            val target = if (raster && georef != null) georef.boundsToRaster(focus) else focus
            MapCameraMath.fit(target, mapWidth, height, pad, fitTop, fitBottom)
        } else if (selectedPoint != null) {
            val pad = with(density) { 56.dp.toPx() }
            val raster = rasterMode && georef != null
            val focus = MapBounds(selectedPoint.x - 80f, selectedPoint.y - 80f, selectedPoint.x + 80f, selectedPoint.y + 80f)
            val target = if (raster && georef != null) georef.boundsToRaster(focus) else focus
            MapCameraMath.fit(target, mapWidth, height, pad, fitTop, fitBottom)
        } else {
            val pad = with(density) { if (rasterMode) 6.dp.toPx() else 18.dp.toPx() }
            // 从上下富余空间中留出一部分给右下工具列，尽量让东区楼名露出。
            val spare = height - fitTop - fitBottom - mapWidth * framingBounds.height / framingBounds.width.coerceAtLeast(1f)
            val reserve = if (rasterMode && !wide) minOf(spare.coerceAtLeast(0f) * .4f, with(density) { 94.dp.toPx() }) else 0f
            MapCameraMath.fit(framingBounds, mapWidth, height, pad, fitTop, fitBottom + reserve)
        }
    }
    val fitScale = fitCamera?.scale ?: 1f
    val minScale = if (floor != null) fitScale * MapCameraMath.ZOOM_OUT_LIMIT else {
        val full = if (rasterMode) obliqueLoader.contentBounds ?: outdoor.bounds else outdoor.bounds
        minOf(fitScale, MapCameraMath.fit(full, mapWidth, height, 0f, fitTop, fitBottom)?.scale ?: fitScale) *
            MapCameraMath.ZOOM_OUT_LIMIT
    }
    val outdoorMax = fitScale * if (floor != null) MapCameraMath.INDOOR_ZOOM_IN else MapCameraMath.OUTDOOR_ZOOM_IN
    // 斜视底图按瓦片实际分辨率限制放大倍数（无高清包时 z19 约 3.35 px/m；有 z20 时约 6.7 px/m）
    val maxScale = if (rasterMode && obliqueReady == true) minOf(outdoorMax, obliqueLoader.maxTilePxPerMeter * 2.6f) else outdoorMax
    val locationViewBounds = remember(rasterMode, georef, obliqueReady, outdoor) {
        if (rasterMode && georef != null) {
            if (obliqueReady == true) obliqueLoader.contentBounds?.expand(12f) ?: georef.boundsToRaster(outdoor.bounds.expand(40f))
            else georef.boundsToRaster(outdoor.bounds.expand(40f))
        } else outdoor.bounds.expand(40f)
    }
    return CampusMapViewport(
        fitCamera = fitCamera,
        viewBounds = if (floor != null) framingBounds else locationViewBounds,
        locationViewBounds = locationViewBounds,
        minScale = minScale,
        maxScale = maxScale,
    )
}
