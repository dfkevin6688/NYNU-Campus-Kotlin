package cn.nynu.campusdemo.feature.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import kotlin.math.hypot

/**
 * P4.11.2 地图点击分发：按当前交互模式唯一处理。
 *  - 路线选点（navPick）：点击处换算为地面米制吸附道路；
 *  - 普通浏览：已绘标记优先 → 室内/室外楼栋与候选 → 清除选中。
 */
internal fun handleCampusMapTap(sc: MapScaffold, offset: Offset, wx: Float, wy: Float) {
    val state = sc.state
    val vm = sc.vm
    val cam = sc.controller.current()
    // 投稿定位选点：任意点击都落到地图局部米制坐标，不吸附道路也不选楼栋。
    if (state.locationPickMode) {
        val ground = groundLocal(sc, wx, wy)
        vm.pickMapLocation(ground[0], ground[1])
        return
    }
    // P4 路线地图选点：点击处换算为地面局部米制并吸附最近可通行道路（不穿透屋顶）
    if (state.navPick != null) {
        val ground = groundLocal(sc, wx, wy)
        vm.pickNavAtLocal(ground[0], ground[1])
        return
    }
    val currentFloor = sc.floor
    val rasterMode = sc.rasterMode
    val georef = sc.georef
    val mapWidth = sc.mapWidth
    val height = sc.height
    val markerPalette = if (rasterMode) mapPalette(false) else sc.palette
    var marked = false
    with(sc.density) {
        if (currentFloor == null) {
            val obstacles = sc.markerObstacles(cam)
            val rPlan = if (rasterMode) planRoofMarkers(
                sc.roofMarkers, state.selectedBuildingId, cam, mapWidth, height, sc.painter, markerPalette,
                avoidTop = sc.avoidTop, avoidBottom = sc.avoidBottom, obstacles = obstacles,
            ) else emptyList()
            val pPlan = planPointMarkers(
                sc.visiblePoints, sc.pointIcons, rasterMode, if (rasterMode) georef else null,
                cam, mapWidth, height, markerPalette, sc.painter,
                selectedPointId = state.selectedPointId, highlightedIds = sc.highlightedPointIds,
                avoidTop = sc.avoidTop, avoidBottom = sc.avoidBottom, obstacles = obstacles, roofPlan = rPlan,
            )
            val pointHit = hitPointMarker(pPlan, offset, 30.dp.toPx())
            if (pointHit != null) {
                vm.selectPoint(pointHit.id)
                marked = true
            }
            // 全景/航拍点位绘制在屋顶锚点之上，命中顺序与画面层级一致（选中项优先）。
            if (!marked) {
                val panoPlan = planPanoramaMarkers(
                    state.visiblePanoramas, state.selectedPanoramaId, rasterMode,
                    if (rasterMode) georef else null, cam, mapWidth, height, density,
                    avoidTop = sc.avoidTop, avoidBottom = sc.avoidBottom,
                )
                val panoScene = panoramaSceneAtTap(panoPlan, offset, 8.dp.toPx())
                if (panoScene != null) {
                    vm.selectPanorama(panoScene.id)
                    marked = true
                }
            }
            if (!marked && rasterMode && sc.roofMarkers.isNotEmpty()) {
                val roofHit = hitRoofMarker(rPlan, offset, 22.dp.toPx(), 4.dp.toPx())
                val target = roofHit?.let { sc.outdoor.buildingById[it.buildingId] }
                if (target != null) {
                    vm.selectBuilding(target.id)
                    marked = true
                }
            }
        }
    }
    if (marked) return
    // 通用判定：唯一清晰屋面 → 直接选中；多个合理对象 → 候选；空地/无把握 → 清除
    if (currentFloor != null) {
        val touchMeters = with(sc.density) { INDOOR_TOUCH_RADIUS_DP.dp.toPx() } / cam.scale
        when (val r = resolveIndoorRoomTap(wx, wy, currentFloor, touchMeters)) {
            is IndoorTapResolution.Selected -> vm.selectRoom(r.room.id)
            is IndoorTapResolution.Candidates -> vm.showRoomCandidates(r.rooms)
            IndoorTapResolution.None -> vm.clearRoomSelection()
        }
    } else if (rasterMode && georef != null) {
        when (val r = resolveOutdoorRasterTap(
            wx, wy, sc.outdoor.buildings, georef,
            correctedRoofs = sc.correctedRoofShapes,
            rasterToGround = georef.groundMetersPerRasterMeter,
        )) {
            is OutdoorTapResolution.Selected -> vm.selectBuilding(r.building.id)
            is OutdoorTapResolution.Candidates -> vm.showBuildingCandidates(r.buildings)
            OutdoorTapResolution.None -> {
                vm.dismissTapCandidates()
                vm.clearSelection()
            }
        }
    } else {
        when (val r = resolveOutdoorVectorTap(wx, wy, sc.outdoor.buildings)) {
            is OutdoorTapResolution.Selected -> vm.selectBuilding(r.building.id)
            is OutdoorTapResolution.Candidates -> vm.showBuildingCandidates(r.buildings)
            OutdoorTapResolution.None -> {
                vm.dismissTapCandidates()
                vm.clearSelection()
            }
        }
    }
}

internal fun handleCampusMapDoubleTap(sc: MapScaffold, offset: Offset) {
    val ctl = sc.controller
    sc.session.exitFollow()
    if (sc.state.navNavigating) sc.view.navFollowPaused = true
    ctl.userGesture()
    val cur = ctl.camera.value
    val next = MapCameraMath.zoomAbout(cur, offset.x, offset.y, 1.9f, sc.mapWidth, sc.height, sc.minScale, sc.maxScale)
    ctl.request(MapCameraOwner.MANUAL, MapCameraMath.clamp(next, sc.viewBounds, sc.minScale, sc.maxScale, extra = 70f), 220, force = true)
}

/** 屏幕世界坐标 → 地面局部米制（45° 实景经 georef 反映射；2.5D 直接是地面）。 */
internal fun groundLocal(sc: MapScaffold, wx: Float, wy: Float): FloatArray =
    if (sc.rasterMode && sc.georef != null) sc.georef.rasterMetersToVector(wx, wy) else floatArrayOf(wx, wy)
