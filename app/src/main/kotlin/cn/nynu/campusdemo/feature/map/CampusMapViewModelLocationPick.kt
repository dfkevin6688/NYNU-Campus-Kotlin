package cn.nynu.campusdemo.feature.map

import kotlinx.coroutines.flow.update

/** 进入地图选点模式；给出初始经纬度时换算为地图局部米制坐标并预置标记。 */
internal fun CampusMapViewModel.beginLocationPick(latitude: Double?, longitude: Double?) {
    val manifest = _state.value.manifest
    _state.update { it.withLocationPickStarted(manifest, latitude, longitude) }
}

/** 选点模式下记录用户点击的地图局部米制坐标（raster 模式已在调用方换算为矢量米制）。 */
internal fun CampusMapViewModel.pickMapLocation(localX: Float, localY: Float) {
    _state.update { it.withPickedMapLocation(localX, localY) }
}
