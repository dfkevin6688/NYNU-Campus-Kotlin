package cn.nynu.campusdemo.feature.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.Mark
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

/**
 * P4.11 地图舞台：Canvas 绘制（室外/室内/路线/全景/定位/校准覆盖层）、右侧浮层按钮（图层/路线/全图/定位）
 * 与 Debug 定位诊断面板。仅此一处绑定手势 modifier 与当前交互模式。
 */
@Composable
internal fun BoxScope.MapStage(
    sc: MapScaffold,
    showLocationDiag: Boolean,
    onCloseLocationDiag: () -> Unit,
    onOpenLayers: () -> Unit,
    onRequestLocationPermission: () -> Unit,
) {
    val state = sc.state
    val vm = sc.vm
    val colors = MaterialTheme.colorScheme
    val floor = sc.floor
    val scRef = rememberUpdatedState(sc)
    val perfContext = LocalContext.current
    val lastDisplayedBaseVersion = remember { intArrayOf(-1) }
    var gestureReleaseTick by remember { mutableIntStateOf(0) }
    // 2.5D 静态底图：相机/环境变化先 observe 立即失效不匹配构建；手势移动期间按 policy.gestureIntervalMs
    // （高内存初始 100ms）低频请求 preview 重建，且不因每帧相机变化取消在途任务；松手瞬间立即调度最终清晰底图。
    val staticBase = sc.staticBase
    LaunchedEffect(
        staticBase, sc.rasterMode, floor, sc.manifest.version, sc.outdoor, sc.palette,
        sc.mapWidth, sc.height, sc.density.density, sc.viewBounds,
    ) {
        if (!staticBase.policy.enabled || sc.rasterMode || floor != null) {
            staticBase.trim()
            return@LaunchedEffect
        }
        var lastTrim = staticBase.trimTick
        var lastGestureRequest = 0L
        snapshotFlow { scRef.value.controller.camera.value to scRef.value.staticBase.trimTick }
            .collectLatest { (cam, tick) ->
                if (tick != lastTrim) {
                    lastTrim = tick
                    return@collectLatest
                }
                val cur = scRef.value
                if (cur.rasterMode || cur.floor != null) return@collectLatest
                val interval = staticBase.policy.gestureIntervalMs
                val interacting = cur.controller.isUserInteracting()
                if (interacting && interval > 0L) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastGestureRequest >= interval) {
                        lastGestureRequest = now
                        staticBase.requestGesture(buildStaticBaseRequest(cur, cam))
                    }
                    // 手势进行中不在去抖里调用 request()（它会立即失效在途任务，帧率偏低时会反复取消重绘）；
                    // 松手由 gestureReleaseTick 立即精确重建；手指按住不动超过 130ms 才由下方去抖补精确图。
                } else {
                    staticBase.observe(buildStaticBaseRequest(cur, cam))
                }
                delay(staticBase.policy.debounceMs)
                val after = scRef.value
                if (after.rasterMode || after.floor != null) return@collectLatest
                val now2 = android.os.SystemClock.elapsedRealtime()
                if (after.controller.isUserInteracting(now2)) {
                    // 帧变慢时 lastGestureAt 可能刚更新；等待“停止移动/松手”窗口，期间任何新相机帧都会取消此等待。
                    val remain = 130L - (now2 - after.controller.lastGestureAt())
                    if (remain > 0L) delay(remain)
                }
                val latest = scRef.value
                if (latest.rasterMode || latest.floor != null) return@collectLatest
                staticBase.request(buildStaticBaseRequest(latest, latest.controller.camera.value))
            }
    }
    // 手指离开屏幕：立即请求与最新相机精确一致的清晰底图（同时清空静态底图旧意图）。
    LaunchedEffect(gestureReleaseTick) {
        if (gestureReleaseTick == 0) return@LaunchedEffect
        val cur = scRef.value
        if (cur.rasterMode || cur.floor != null) return@LaunchedEffect
        staticBase.request(buildStaticBaseRequest(cur, cur.controller.camera.value))
    }
    val gestureMod = Modifier.fillMaxSize().campusTransformGestures(
        sc.minScale, sc.maxScale, sc.viewBounds, sc.mapWidth, sc.height, sc.controller,
    ) {
        val cur = scRef.value
        cur.session.exitFollow()
        if (cur.state.navNavigating) cur.view.navFollowPaused = true
    }.pointerInput(Unit) {
        // 只观察不消费：所有触点从按下变为全部抬起时递增 releaseTick（不拦截手势本身）。
        var wasDown = false
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                val anyPressed = event.changes.any { it.pressed }
                if (anyPressed) {
                    wasDown = true
                } else if (wasDown) {
                    wasDown = false
                    gestureReleaseTick++
                }
            }
        }
    }
    val tapMod = Modifier.fillMaxSize().pointerInput(Unit) {
        detectTapGestures(
            onTap = { offset ->
                val cur = scRef.value
                val cam = cur.controller.current()
                if (cam.scale <= 0f) return@detectTapGestures
                val wx = MapCameraMath.worldX(offset.x, cam, cur.mapWidth)
                val wy = MapCameraMath.worldY(offset.y, cam, cur.height)
                handleCampusMapTap(cur, offset, wx, wy)
            },
            onDoubleTap = { offset -> handleCampusMapDoubleTap(scRef.value, offset) },
        )
    }
    Box(Modifier.align(Alignment.TopStart).fillMaxHeight().width(with(sc.density) { sc.mapWidth.toDp() })) {
        val mapSemantics = when {
            floor != null -> "室内平面图，${state.selectedInfo?.name ?: "当前楼栋"}，${floor.label}，可通过同层教室列表选择房间"
            else -> "校园地图，当前${sc.manifest.zoneName(state.zone).ifEmpty { "全校" }}，可通过楼栋列表选择地点"
        }
        Canvas(
            Modifier.fillMaxSize().then(gestureMod).then(tapMod)
                .semantics { contentDescription = mapSemantics; traversalIndex = 80f },
        ) {
            val tileTick = sc.obliqueLoader.version + sc.obliqueLoader.packGeneration
            val iconTick = sc.pointIcons.version
            val baseTick = sc.staticBase.version
            if (tileTick < 0 && iconTick < 0 && baseTick < 0) return@Canvas
            val cam = sc.controller.camera.value
            val scaleBottomY = size.height - sc.fitBottom - 14.dp.toPx()
            val avoidTopPx = sc.avoidTop
            val avoidBottomPx = sc.avoidBottom
            val obstacles = if (floor == null) sc.markerObstacles(cam) else emptyList()
            val lodRegion = sc.outdoorRender.expertApartment
            val lodForced = sc.residentialLodForced(lodRegion)
            val viewW = sc.mapWidth.roundToInt()
            val viewH = sc.height.roundToInt()
            val vectorLod = floor == null && !sc.rasterMode && !lodForced &&
                residentialLodActive(cam, viewW.toFloat(), viewH.toFloat(), lodRegion.bounds)
            if (floor != null && sc.indoorRender != null) {
                drawIndoorScene(sc.indoorRender, floor, state.selectedRoomId, cam, sc.palette, sc.painter)
                drawIndoorNavigationRoute(state.indoorRoute, floor.level, cam, sc.palette, sc.painter)
            } else if (sc.rasterMode && sc.georef != null) {
                // 斜视底图固定为浅色实景图，标签/标记统一用浅色配色，避免深色主题下白字压浅图
                val rasterRegion = sc.georef.boundsToRaster(lodRegion.bounds).expand(6f)
                val rasterLod = !lodForced && residentialLodActive(
                    cam, viewW.toFloat(), viewH.toFloat(), rasterRegion,
                )
                drawRasterScene(
                    sc.obliqueLoader, sc.georef, sc.outdoor, sc.outdoorRender.labels, state.selectedBuildingId,
                    cam, mapPalette(false), sc.painter, sc.visiblePoints, sc.pointIcons, sc.roofMarkers,
                    state.selectedPointId, sc.highlightedPointIds, avoidTopPx, avoidBottomPx, obstacles,
                    rasterRegion, rasterLod,
                )
            } else {
                val staticViewW = sc.mapWidth.roundToInt()
                val staticViewH = sc.height.roundToInt()
                val cachedBase = sc.staticBase.base?.takeIf {
                    it.matches(sc.manifest.version, sc.palette, staticViewW, staticViewH, sc.density.density)
                }
                if (cachedBase != null) {
                    drawRect(sc.palette.land)
                    val dst = staticBaseDstRect(
                        cam, cachedBase.cam, cachedBase.bitmapW, cachedBase.bitmapH, size.width, size.height,
                    )
                    val covers = dst.x <= 0f && dst.y <= 0f &&
                        dst.x + dst.width >= size.width && dst.y + dst.height >= size.height
                    if (!covers) {
                        sc.staticBase.coarse?.takeIf {
                            it.dataVersion == sc.manifest.version && it.palette == sc.palette
                        }?.let { drawCoarseStaticBase(it, cam, size.width, size.height) }
                    }
                    // 仅可调试包：记录新底图首次进入绘制帧距最后一次手势结束的实测耗时。
                    if (baseTick != lastDisplayedBaseVersion[0]) {
                        lastDisplayedBaseVersion[0] = baseTick
                        val gestureAt = sc.controller.lastGestureAt()
                        if (gestureAt > 0L) {
                            val since = android.os.SystemClock.elapsedRealtime() - gestureAt
                            mapPerfLog(perfContext, "baseDisplayed version=$baseTick sinceGestureMs=$since " +
                                "interacting=${sc.controller.isUserInteracting()} scale=${"%.3f".format(cam.scale)}")
                        }
                    }
                    drawStaticBaseImage(cachedBase, cam, size.width, size.height)
                    drawOutdoorDynamic(
                        sc.outdoorRender, sc.outdoor, state.selectedBuildingId, cam, sc.palette, sc.painter,
                        sc.visiblePoints, sc.pointIcons, state.selectedPointId, sc.highlightedPointIds,
                        avoidTopPx, avoidBottomPx, obstacles, vectorLod, lodRegion.buildingIds,
                    )
                } else {
                    drawOutdoorScene(
                        sc.outdoorRender, sc.outdoor, state.selectedBuildingId, cam, sc.palette, sc.painter,
                        sc.visiblePoints, sc.pointIcons, state.selectedPointId, sc.highlightedPointIds,
                        avoidTopPx, avoidBottomPx, obstacles, vectorLod, lodRegion.buildingIds,
                    )
                }
            }
            // P4.2 步行路线（地面投影，不做屋顶抬升；实景经 georef 逐点变换）
            if (floor == null) {
                drawOutdoorNavigationRoute(
                    state.navRoute, state.navProgress, sc.rasterMode, sc.georef, cam, sc.mapWidth, sc.height,
                    if (sc.rasterMode) mapPalette(false) else sc.palette, sc.painter,
                )
            }
            // P2.5 官方在线全景/航拍点位（仅开启对应图层时绘制；与定位蓝点、屋顶锚点区分）
            if (floor == null && state.visiblePanoramas.isNotEmpty()) {
                val panoPlan = planPanoramaMarkers(
                    state.visiblePanoramas, state.selectedPanoramaId, sc.rasterMode, sc.georef,
                    cam, sc.mapWidth, sc.height, sc.density.density,
                    avoidTop = avoidTopPx, avoidBottom = avoidBottomPx,
                )
                drawPanoramaMarkers(
                    plan = panoPlan,
                    palette = if (sc.rasterMode) mapPalette(false) else sc.palette,
                    painter = sc.painter, w = sc.mapWidth, h = sc.height,
                    avoidTop = avoidTopPx, avoidBottom = avoidBottomPx,
                )
            }
            // P1.5 用户位置蓝点（室内不画；与选中胶囊/屋顶锚点明显区分）
            if (floor == null) {
                val headingOk = sc.session.headingReliable && sc.session.headingDeg.isFinite()
                drawUserLocationOverlay(
                    snapshot = sc.session.snapshot, rasterMode = sc.rasterMode, georef = sc.georef,
                    cam = cam, w = sc.mapWidth, h = sc.height,
                    palette = if (sc.rasterMode) mapPalette(false) else sc.palette,
                    headingDeg = if (headingOk) sc.session.headingDeg else null,
                    headingReliable = headingOk,
                )
            }
            // 只有顶部栏与底部卡片之间还放得下时才画比例尺，避免窄高度/大字/横屏时压到楼层条
            if (!sc.rasterMode && scaleBottomY - 26.dp.toPx() >= sc.fitTop + 8.dp.toPx()) {
                drawScaleBar(cam, sc.painter, sc.palette, left = 16.dp.toPx(), bottomY = scaleBottomY)
            }
        }

        // 回全图 + 图层入口（室外）：室内不显示；有 45° 斜视包时可在实景与 2.5D 示意间切换
        if (floor == null) {
            Column(
                Modifier.align(Alignment.BottomEnd)
                    .then(if (sc.wide) Modifier.navigationBarsPadding() else Modifier)
                    .padding(
                        end = 12.dp,
                        bottom = if (sc.wide) 10.dp else with(sc.density) { (sc.bottomInset + 8.dp.toPx()).toDp() },
                    )
                    .heightIn(max = with(sc.density) {
                        (sc.height - sc.avoidTop - sc.avoidBottom - 16.dp.toPx()).coerceAtLeast(0f).toDp()
                    })
                    .verticalScroll(rememberScrollState(), reverseScrolling = true),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (sc.obliqueReady == true && sc.georef != null) {
                    FilledTonalIconButton(
                        onClick = onOpenLayers,
                        modifier = Modifier.size(48.dp).semantics { contentDescription = "地图图层与高清扩展包"; traversalIndex = 90f },
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (sc.rasterMode) colors.surface else colors.primaryContainer,
                            contentColor = if (sc.rasterMode) colors.onSurfaceVariant else colors.primary,
                        ),
                    ) { Mark(mapLayersIcon, 20.dp) }
                }
                if (state.navPrototypeEnabled && !state.navPanelOpen) {
                    val routeOn = state.navRoute?.ok == true
                    FilledTonalIconButton(
                        onClick = { vm.setNavPanel(true) },
                        modifier = Modifier.size(48.dp).semantics {
                            contentDescription = "步行路线（试验）"
                            stateDescription = when {
                                state.navNavigating -> "导航中"
                                routeOn -> "已有路线"
                                else -> "未规划路线"
                            }
                            traversalIndex = 89f
                        },
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (routeOn) colors.primaryContainer else colors.surface,
                            contentColor = if (routeOn) colors.primary else colors.onSurfaceVariant,
                        ),
                    ) { Mark(mapRouteIcon, 22.dp) }
                }
                FilledTonalIconButton(
                    onClick = {
                        // 用户主动回到全校：清除上次浏览位置与跟随，下一次自主进入默认全校全图
                        sc.browseStore.clear()
                        sc.session.setFollowing(false)
                        if (state.zone == "all" && state.selectedBuildingId == 0 && state.selectedPointId == 0) {
                            sc.fitCamera?.let { sc.controller.request(MapCameraOwner.SELECTION, it, 240, force = true) }
                        } else {
                            vm.selectZone("all")
                            vm.clearSelection()
                        }
                    },
                    modifier = Modifier.size(48.dp).semantics { contentDescription = "回到全图"; traversalIndex = 91f },
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = colors.surface, contentColor = colors.primary,
                    ),
                ) { Mark(mapFitIcon, 20.dp) }
                val locSnap = sc.session.snapshot
                val locActive = locSnap.status == MapLocationStatus.ACTIVE || locSnap.status == MapLocationStatus.LOW_ACCURACY
                val locFollowActive = sc.session.follow && locActive
                val locLocating = locSnap.status == MapLocationStatus.LOCATING &&
                    sc.session.permission == LocationPermissionLevel.FINE && sc.session.systemOn
                val locDesc = locationButtonDescription(locSnap.status, sc.session.follow, locSnap.accuracyM)
                FilledTonalIconButton(
                    onClick = {
                        sc.session.onLocateClick(
                            view = sc.view, state = vm.state.value, showNotice = vm::showLocationNotice,
                            requestPermission = onRequestLocationPermission, restoreAllZone = { vm.restoreZone("all") },
                        )
                    },
                    modifier = Modifier.size(48.dp).semantics {
                        contentDescription = locDesc
                        stateDescription = locSnap.status.label + if (locFollowActive) "，跟随中" else ""
                        traversalIndex = 92f
                    },
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = when {
                            locFollowActive -> colors.primary
                            locActive -> colors.primaryContainer
                            else -> colors.surface
                        },
                        contentColor = when {
                            locFollowActive -> colors.onPrimary
                            locActive || locLocating -> colors.primary
                            else -> colors.onSurfaceVariant
                        },
                    ),
                ) {
                    if (locLocating) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.primary)
                    } else {
                        Mark(mapLocationIcon, 20.dp)
                    }
                }
            }
        }
        // 仅 Debug 可调试包可打开的临时定位诊断面板（不保存、不上传；发布包不显示按钮/面板）
        if (sc.debugBuild && showLocationDiag && floor == null) {
            LocationDiagnosticsPanel(
                snapshot = sc.session.snapshot,
                permission = sc.session.permission,
                systemEnabled = sc.session.systemOn,
                rasterMode = sc.rasterMode,
                originValid = sc.session.projector.valid,
                headingDeg = sc.session.headingDeg.takeIf { sc.session.headingReliable },
                headingReliable = sc.session.headingReliable,
                modifier = Modifier.align(Alignment.TopStart).padding(
                    start = 8.dp,
                    top = with(sc.density) { (sc.fitTop + 8.dp.toPx()).toDp() },
                ),
                onClose = onCloseLocationDiag,
            )
        }
    }
}

/** 搜索/选中/定位/导航到专家公寓片区时恢复完整细节（不因区域 LOD 降低目标区域清晰度）。 */
internal fun MapScaffold.residentialLodForced(region: MapLodRegion): Boolean {
    if (region.buildingCount == 0) return false
    fun MapBounds.holds(x: Float, y: Float, pad: Float = 12f): Boolean =
        x >= minX - pad && x <= maxX + pad && y >= minY - pad && y <= maxY + pad
    if (state.selectedBuildingId in region.buildingIds) return true
    state.selectedPoint?.let { if (region.bounds.holds(it.x, it.y)) return true }
    val snap = session.snapshot
    val lx = snap.localX
    val ly = snap.localY
    if (lx != null && ly != null && region.bounds.holds(lx, ly)) return true
    state.navRoute?.points?.let { pts ->
        var i = 0
        while (i + 1 < pts.size) {
            if (region.bounds.holds(pts[i], pts[i + 1], 20f)) return true
            i += 2
        }
    }
    return false
}

/** 由当前地图脚手架与相机构造静态底图请求（手势/松手/稳定去抖共用同一份环境参数）。 */
private fun buildStaticBaseRequest(cur: MapScaffold, cam: MapCamera): StaticBaseRequest = StaticBaseRequest(
    dataVersion = cur.manifest.version,
    palette = cur.palette,
    viewW = cur.mapWidth.roundToInt().coerceAtLeast(1),
    viewH = cur.height.roundToInt().coerceAtLeast(1),
    density = cur.density.density,
    cam = cam,
    coarseBounds = cur.viewBounds.expand(24f),
    outdoor = cur.outdoor,
)
