package cn.nynu.campusdemo.feature.map

import kotlinx.coroutines.flow.update

/**
 * P4.5.6 地图选点模式：进入选点（经纬度转局部米制）与记录点击坐标从基础地图 ViewModel 独立出来，
 * 仍通过同一 StateFlow 更新状态；基础地图、选楼、搜索等逻辑留在 CampusMapViewModel.kt。
 */

/** 进入地图选点模式并重置会与选点冲突的浏览状态；无有效初始经纬度时不预置标记。 */
internal fun CampusMapUiState.withLocationPickStarted(
    manifest: CampusMapManifest?, latitude: Double?, longitude: Double?,
): CampusMapUiState {
    val local = if (manifest != null && latitude != null && longitude != null && latitude.isFinite() && longitude.isFinite()) {
        CampusLocationProjector(manifest.originLon, manifest.originLat).wgsToLocal(longitude, latitude)
    } else null
    val lx = local?.getOrNull(0)?.takeIf { it.isFinite() }?.toFloat()
    val ly = local?.getOrNull(1)?.takeIf { it.isFinite() }?.toFloat()
    return copy(
        locationPickMode = true, pickedX = lx, pickedY = ly, searchOpen = false, query = "",
        tapCandidates = emptyList(), navPick = null, notice = null, locationNotice = null,
        selectedBuildingId = 0, selectedPointId = 0, selectedPanoramaId = "", selectedPkg = 0,
        floorLevel = null, roomName = null, roomLevel = null, roomKey = null,
    )
}

/** 选点模式下记录局部米制坐标；非选点模式或任一坐标非有限值时保持原状态。 */
internal fun CampusMapUiState.withPickedMapLocation(localX: Float, localY: Float): CampusMapUiState {
    if (!locationPickMode) return this
    if (!localX.isFinite() || !localY.isFinite()) return this
    return copy(pickedX = localX, pickedY = localY)
}

/** 进入地图选点模式；给出初始经纬度时换算为地图局部米制坐标并预置标记。 */
internal fun CampusMapViewModel.beginLocationPick(latitude: Double?, longitude: Double?) {
    val manifest = _state.value.manifest
    _state.update { it.withLocationPickStarted(manifest, latitude, longitude) }
}

/** 选点模式下记录用户点击的地图局部米制坐标（raster 模式已在调用方换算为矢量米制）。 */
internal fun CampusMapViewModel.pickMapLocation(localX: Float, localY: Float) {
    _state.update { it.withPickedMapLocation(localX, localY) }
}
