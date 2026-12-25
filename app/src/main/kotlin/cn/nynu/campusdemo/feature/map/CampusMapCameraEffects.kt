package cn.nynu.campusdemo.feature.map

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * P4.11.3 相机与定位协调的瞬态状态（由 MapCameraEffects 与定位按钮共享，避免在 MapContent 中散落多个 Boolean）。
 */
@Stable
internal class MapCameraViewState {
    var pendingCenterOnUser by mutableStateOf(false)
    var zoneResetForLocation by mutableStateOf(false)
    var locationInteracted by mutableStateOf(false)
    var navFollowPaused by mutableStateOf(false)
    var lastNavRecenteredTick by mutableStateOf(0)
    var restoredBrowse by mutableStateOf(false)
    var activeRaster by mutableStateOf<Boolean?>(null)
    var activeWide by mutableStateOf<Boolean?>(null)
    var lastZoneForFollow: String? = null
}

internal fun mapUserCameraTarget(
    snap: MapLocationSnapshot, scale: Float, rasterMode: Boolean, georef: ObliqueGeoref?,
    minScale: Float, maxScale: Float, fitTop: Float, height: Float, fitBottom: Float, viewBounds: MapBounds,
): MapCamera? {
    val lx = snap.localX ?: return null
    val ly = snap.localY ?: return null
    val pt = MapLocationGeometry.displayPoint(lx, ly, rasterMode, georef)
    val s = scale.coerceIn(minScale, maxScale)
    val visibleCenterY = fitTop + (height - fitTop - fitBottom) / 2f
    val cy = pt[1] + (visibleCenterY - height / 2f) / s
    return MapCameraMath.clamp(MapCamera(pt[0], cy, s), viewBounds, minScale, maxScale, extra = 70f)
}

/**
 * P4.11 统一相机/定位协调副作用：退出跟随、定位居中与跟随、全景点位居中、浏览恢复/保存、路线全览、
 * 导航跟随、高清包缩放回收与 45° 瓦片按需加载。所有相机写入经 [MapCameraController] 的优先级/取消机制。
 */
@Composable
internal fun MapCameraEffects(
    sc: MapScaffold,
    savedBrowse: MapBrowseState?,
    preferVector: Boolean,
    directedLaunch: Boolean,
    packGeneration: Int,
    browseStore: MapBrowseStore,
    context: Context,
) {
    val state = sc.state
    val vm = sc.vm
    val session = sc.session
    val controller = sc.controller
    val view = sc.view
    val camera = controller.camera
    val floor = state.floor
    val rasterMode = sc.rasterMode
    val georef = sc.georef
    val obliqueReady = sc.obliqueReady
    val obliqueLoader = sc.obliqueLoader
    val mapWidth = sc.mapWidth
    val height = sc.height
    val fitTop = sc.fitTop
    val fitBottom = sc.fitBottom
    val manifest = sc.manifest
    val minScale = sc.minScale
    val maxScale = sc.maxScale
    val walkingScale = (mapWidth / MapLocationTuning.WALKING_VISIBLE_WIDTH_M).coerceIn(minScale, maxScale)
    val locationViewBounds = remember(rasterMode, georef, obliqueReady, sc.outdoor) {
        if (rasterMode && georef != null) {
            if (obliqueReady == true) obliqueLoader.contentBounds?.expand(12f) ?: georef.boundsToRaster(sc.outdoor.bounds.expand(40f))
            else georef.boundsToRaster(sc.outdoor.bounds.expand(40f))
        } else sc.outdoor.bounds.expand(40f)
    }
    fun targetFor(snap: MapLocationSnapshot, scale: Float): MapCamera? = mapUserCameraTarget(
        snap, scale, rasterMode, georef, minScale, maxScale, fitTop, height, fitBottom, locationViewBounds,
    )

    // 搜索/选楼/选点/切区/进室内：退出跟随，不把地图强行拉回当前位置
    LaunchedEffect(state.searchOpen) { if (state.searchOpen && session.follow) session.setFollowing(false) }
    LaunchedEffect(state.selectedBuildingId) { if (state.selectedBuildingId != 0 && session.follow) session.setFollowing(false) }
    LaunchedEffect(state.selectedPointId) { if (state.selectedPointId != 0 && session.follow) session.setFollowing(false) }
    LaunchedEffect(state.floorLevel) { if (state.floorLevel != null && session.follow) session.setFollowing(false) }
    LaunchedEffect(state.zone) {
        if (state.zone != view.lastZoneForFollow) {
            view.lastZoneForFollow = state.zone
            if (session.follow) session.setFollowing(false)
        }
    }

    // 首次定位成功/再次点击定位：平滑移到步行尺度视野
    LaunchedEffect(view.pendingCenterOnUser, state.zone, session.snapshot.localX, session.snapshot.localY, session.snapshot.status, rasterMode, mapWidth, height) {
        if (!view.pendingCenterOnUser || !session.snapshot.markerVisible || floor != null) return@LaunchedEffect
        if (view.zoneResetForLocation) {
            // 等分区回到“全校”的相机吸附先结束，再平滑移动到用户位置
            delay(360)
            view.zoneResetForLocation = false
        }
        val t = targetFor(session.snapshot, maxOf(camera.value.scale, walkingScale)) ?: return@LaunchedEffect
        controller.request(MapCameraOwner.LOCATE_CLICK, t, 420)
        // 动画结束后再清标记（该标记是 LaunchedEffect key，提前清会取消动画自身）
        view.pendingCenterOnUser = false
    }

    // 跟随模式：位置更新时平滑跟随（用户拖动会立即退出）
    LaunchedEffect(session.follow, state.navNavigating, state.zone, session.snapshot.localX, session.snapshot.localY, session.snapshot.status, rasterMode, mapWidth, height, fitTop, fitBottom) {
        if (!session.follow || floor != null || state.searchOpen || state.navNavigating || !session.snapshot.markerVisible) return@LaunchedEffect
        if (view.zoneResetForLocation) {
            delay(360)
            view.zoneResetForLocation = false
        }
        val targetScale = maxOf(camera.value.scale, walkingScale).coerceIn(minScale, maxScale)
        val t = targetFor(session.snapshot, targetScale) ?: return@LaunchedEffect
        if (kotlin.math.abs(camera.value.cx - t.cx) > 0.6f || kotlin.math.abs(camera.value.cy - t.cy) > 0.6f) {
            controller.request(MapCameraOwner.AUTO_FOLLOW, t, 320)
        }
    }

    var lastPanorama by remember { mutableStateOf("") }
    // P2.5 选中全景点位（地图或列表）：平滑居中到点位（保留当前或步行尺度）
    LaunchedEffect(state.selectedPanoramaId, rasterMode, mapWidth, height, fitTop, fitBottom) {
        val newSelection = lastPanorama != state.selectedPanoramaId
        lastPanorama = state.selectedPanoramaId
        val scene = state.selectedPanorama ?: return@LaunchedEffect
        if (!newSelection && controller.activeOwner == MapCameraOwner.MANUAL) return@LaunchedEffect
        if (floor != null) return@LaunchedEffect
        val pt = if (rasterMode && georef != null) georef.toRasterMeters(scene.x, scene.y) else floatArrayOf(scene.x, scene.y)
        val box = MapBounds(pt[0] - 70f, pt[1] - 70f, pt[0] + 70f, pt[1] + 70f)
        val pad = with(sc.density) { 56.dp.toPx() }
        val fit = MapCameraMath.fit(box, mapWidth, height, pad, fitTop, fitBottom) ?: return@LaunchedEffect
        val wanted = MapCamera(fit.cx, fit.cy, maxOf(fit.scale.coerceAtMost(walkingScale * 1.6f), maxOf(camera.value.scale, walkingScale)))
        val clamped = MapCameraMath.clamp(wanted, sc.viewBounds, minScale, maxScale, extra = 70f)
        session.exitFollow()
        if (kotlin.math.abs(camera.value.cx - clamped.cx) > 0.6f ||
            kotlin.math.abs(camera.value.cy - clamped.cy) > 0.6f ||
            kotlin.math.abs(camera.value.scale - clamped.scale) > 0.001f
        ) {
            controller.request(MapCameraOwner.PANORAMA, clamped, 280)
        }
    }

    // 删除高清包后把超出新分辨率上限的缩放收回来（否则停在只有 z19 也强行放大的状态）
    LaunchedEffect(packGeneration) {
        if (!controller.ready) return@LaunchedEffect
        val cur = camera.value
        if (rasterMode && cur.scale > maxScale) controller.snap(MapCameraOwner.SELECTION, cur.copy(scale = maxScale), force = true)
    }

    val framingSelection = MapFramingSelection(
        state.zone, state.selectedBuildingId, state.selectedPointId, state.selectedPkg, state.floorLevel, state.selectedPanoramaId,
    )
    var framedSelection by remember { mutableStateOf(framingSelection) }
    // 分区、选中楼栋、楼层、底图模式、横竖屏变化时飞到对应视野（坐标系/布局切换直接吸附）
    LaunchedEffect(state.zone, state.selectedBuildingId, state.selectedPointId, state.floorLevel, floor != null, sc.fitCamera, rasterMode, sc.wide, obliqueReady) {
        // 路线展示期间保持路线全览优先级（由下方路线适配 effect 控制相机）
        if (state.navRoute?.ok == true && floor == null) { controller.ready = true; return@LaunchedEffect }
        val fit = sc.fitCamera ?: return@LaunchedEffect
        val previous = framedSelection
        val selectionChanged = previous != framingSelection
        // 点空白 / 卡片 ✕ / 返回键取消选中：保持当前视角，不缩回分区取景。
        val clearedOnly = previous.clearedSelection(framingSelection)
        framedSelection = framingSelection
        val zoneRestored = savedBrowse == null || state.zone == savedBrowse.zone
        val canRestore = !view.restoredBrowse && savedBrowse != null && !directedLaunch && zoneRestored && !clearedOnly &&
            floor == null && state.selectedBuildingId == 0 && state.selectedPointId == 0 &&
            savedBrowse.preferVector == preferVector && rasterMode == !savedBrowse.preferVector &&
            (preferVector || (obliqueReady == true && georef != null))
        if (canRestore) {
            controller.snap(MapCameraOwner.RESTORE, MapCamera(savedBrowse.cx, savedBrowse.cy, savedBrowse.scale), force = true)
            view.restoredBrowse = true
            controller.ready = true
            view.activeRaster = rasterMode
            view.activeWide = sc.wide
        } else if (!controller.ready || view.activeRaster != rasterMode || view.activeWide != sc.wide) {
            controller.snap(MapCameraOwner.SELECTION, fit, force = true)
            controller.ready = true
            view.activeRaster = rasterMode
            view.activeWide = sc.wide
        } else if (clearedOnly) {
            // 把相机标记为手动：分区筛选栏重新出现会改变取景框，但不应再自动拉走视角。
            controller.snapManual(camera.value)
        } else if (camera.value != fit && (selectionChanged || controller.activeOwner != MapCameraOwner.MANUAL)) {
            controller.request(MapCameraOwner.SELECTION, fit, 240)
        }
    }
    var readyLogged by remember { mutableStateOf(false) }
    LaunchedEffect(controller.ready) {
        if (controller.ready && !readyLogged) {
            readyLogged = true
            mapPerfLog(context, "firstFrameMs=${android.os.SystemClock.elapsedRealtime() - sc.createdElapsedMs}")
        }
    }
    // 模拟器/真机自主浏览后保存：相机/分区/图层；定向入口不覆盖
    LaunchedEffect(controller.ready, state.zone, preferVector, state.floorLevel, directedLaunch, manifest.version) {
        if (!controller.ready || directedLaunch || state.floorLevel != null) return@LaunchedEffect
        // Collect camera changes without reading camera.value in composition: keying the
        // effect on camera.value re-launched/recomposed on every pinch/zoom frame.
        snapshotFlow { controller.camera.value }.collectLatest { cur ->
            delay(450)
            browseStore.save(MapBrowseState(manifest.version, cur.cx, cur.cy, cur.scale, state.zone, preferVector))
        }
    }

    var framedRoute by remember { mutableStateOf(state.navRoute?.signature) }
    // P4.2 路线全览：适配路线包围盒并避开顶部/底部面板；不抢当前选中/搜索的判断条件
    LaunchedEffect(state.navRoute?.signature, rasterMode, georef, mapWidth, height, fitTop, fitBottom, maxScale, floor != null, state.navNavigating) {
        val route = state.navRoute
        val changedRoute = framedRoute != route?.signature
        framedRoute = route?.signature
        if (route == null || !route.ok || route.points.size < 4 || floor != null || state.navNavigating) return@LaunchedEffect
        if (!changedRoute && controller.activeOwner == MapCameraOwner.MANUAL) return@LaunchedEffect
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var i = 0
        while (i + 1 < route.points.size) {
            val pt = MapLocationGeometry.displayPoint(route.points[i], route.points[i + 1], rasterMode, georef)
            minX = minOf(minX, pt[0]); maxX = maxOf(maxX, pt[0])
            minY = minOf(minY, pt[1]); maxY = maxOf(maxY, pt[1])
            i += 2
        }
        if (!minX.isFinite() || maxX < minX) return@LaunchedEffect
        val box = MapBounds(minX - 30f, minY - 30f, maxX + 30f, maxY + 30f)
        val overview = MapCameraMath.fitRoute(
            box, mapWidth, height, with(sc.density) { 24.dp.toPx() },
            fitTop, fitBottom, mapWidth - sc.toolBounds.left, maxScale,
        ) ?: return@LaunchedEffect
        session.exitFollow()
        // 刚选楼时控制器仍保留 SELECTION，显式生成路线后应交给全览，不能被旧选楼动作拒绝。
        controller.request(
            MapCameraOwner.ROUTE_OVERVIEW, overview, 320,
            force = controller.activeOwner == MapCameraOwner.SELECTION ||
                (controller.activeOwner == MapCameraOwner.NAV_FOLLOW && !state.navNavigating) ||
                (controller.activeOwner == MapCameraOwner.LOCATE_CLICK && !view.pendingCenterOnUser),
        )
    }

    // P4.5 动态导航相机跟随（与普通定位跟随互斥；手势拖动暂停，点“回到当前位置”恢复）
    LaunchedEffect(state.navNavigating) { if (!state.navNavigating) view.navFollowPaused = false }
    LaunchedEffect(state.navNavigating, state.navProgress?.projectedX, state.navProgress?.projectedY, state.navRecenterTick, session.snapshot.localX, session.snapshot.localY, session.snapshot.status, rasterMode, mapWidth, height, fitTop, fitBottom) {
        if (!state.navNavigating || floor != null || !session.snapshot.markerVisible) return@LaunchedEffect
        if (view.navFollowPaused && state.navRecenterTick == view.lastNavRecenteredTick) return@LaunchedEffect
        view.lastNavRecenteredTick = state.navRecenterTick
        view.navFollowPaused = false
        val targetScale = maxOf(camera.value.scale, walkingScale).coerceIn(minScale, maxScale)
        val t = targetFor(session.snapshot, targetScale) ?: return@LaunchedEffect
        if (kotlin.math.abs(camera.value.cx - t.cx) > 0.6f || kotlin.math.abs(camera.value.cy - t.cy) > 0.6f) {
            controller.request(MapCameraOwner.NAV_FOLLOW, t, 280)
        }
    }

    // 45° 斜视瓦片调度 + 专家公寓片区 LOD：
    //  - 不再等待手势结束后才加载目标层级：层级变化仅短暂节流（40ms）即请求；
    //  - 全景/常规视角下住宅片区整块瓦片改用低 1–2 级父级（不主动加载其高精度瓦片），跨边界瓦片保持全分辨率；
    //  - 主动放大/搜索/选中/定位/导航进入片区后恢复全分辨率；
    //  - 优先视口中心，再补外围环与缩放方向相邻层级；切回 2.5D 收缩非活跃瓦片缓存；非活跃片区高倍瓦片优先淘汰。
    val lodRegion = sc.outdoorRender.expertApartment
    val lodRegionRaster = remember(georef, lodRegion) { georef?.boundsToRaster(lodRegion.bounds)?.expand(6f) }
    LaunchedEffect(rasterMode, mapWidth, height, obliqueLoader, packGeneration) {
        if (!rasterMode) {
            obliqueLoader.trimInactive()
            return@LaunchedEffect
        }
        var lastZoom = 0
        var lastLod = false
        var lastLodTrimAt = 0L
        var lastPlanLogAt = 0L
        snapshotFlow {
            if (obliqueLoader.packGeneration >= 0) {
                val forced = sc.residentialLodForced(lodRegion)
                Triple(obliqueLoader.plan(camera.value, mapWidth, height), camera.value, forced)
            } else null
        }.collectLatest { triple ->
            val plan = triple?.first ?: return@collectLatest
            val cam = triple.second
            val forced = triple.third
            val rasterRegion = lodRegionRaster
            val lodActive = rasterRegion != null && !forced &&
                residentialLodActive(cam, mapWidth, height, rasterRegion)
            val zoomChanged = lastZoom != 0 && plan.zoom != lastZoom
            val zoomDir = if (lastZoom != 0 && plan.zoom != lastZoom) {
                (plan.zoom - lastZoom).coerceIn(-1, 1)
            } else 0
            lastZoom = plan.zoom
            if (lodActive != lastLod) {
                lastLod = lodActive
                mapPerfLog(context, "residentialLod raster active=$lodActive regionLod=$forced region=${lodRegion.buildingCount} buildings")
            }
            if (lodActive && rasterRegion != null) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastLodTrimAt > 1500L) {
                    lastLodTrimAt = now
                    val freed = obliqueLoader.trimResidentialHighZoom(rasterRegion, minZoom = plan.zoom + 2)
                    if (freed > 0) mapPerfLog(context, "residentialLod trim freed=$freed ${obliqueLoader.cacheStats()}")
                }
            }
            if (zoomChanged) delay(40L)
            val tileWorld = plan.tileWorldMeters.toDouble()
            if (tileWorld <= 0.0) return@collectLatest
            val half = ObliqueGeoref.MERCATOR_HALF_WORLD
            val centerTx = (cam.cx + obliqueLoader.rasterOriginX + half) / tileWorld
            val centerTy = (half - (cam.cy + obliqueLoader.rasterOriginY)) / tileWorld
            fun distance(key: ObliqueTileKey): Double {
                val scale = Math.pow(2.0, (plan.zoom - key.z).toDouble())
                val tx = (key.x + 0.5) * scale
                val ty = (key.y + 0.5) * scale
                return kotlin.math.hypot(tx - centerTx, ty - centerTy)
            }
            val ancestors = ArrayList<ObliqueTileKey>()
            val targets = ArrayList<ObliqueTileKey>()
            var suppressed = 0
            val drop = if (plan.zoom <= 16) 2 else 1
            for (key in plan.keys) {
                if (lodActive && rasterRegion != null &&
                    isObliqueTileWhollyResidential(obliqueLoader.tileWorldBounds(key), rasterRegion)
                ) {
                    suppressed++
                    obliqueLoader.lodAncestorKey(key, drop)?.let { ancestors.add(it) }
                } else targets.add(key)
            }
            val distinctAncestors = ancestors.distinct()
            val missingAncestors = distinctAncestors.filter { obliqueLoader.cached(it) == null }
            val missingTargets = targets.filter { obliqueLoader.cached(it) == null }.sortedBy(::distance)
            val cachedCount = plan.keys.size - (missingTargets.size + suppressed)
            // 外围一圈（overscan 30%，最多 8 块），跳过住宅片区整块瓦片以免主动拉取高精度。
            val ring = obliqueLoader.plan(cam, mapWidth, height, overscan = 0.30f)?.keys
                ?.filter { it !in plan.keys && obliqueLoader.cached(it) == null }
                ?.filter { key ->
                    !(lodActive && rasterRegion != null &&
                        isObliqueTileWhollyResidential(obliqueLoader.tileWorldBounds(key), rasterRegion))
                }
                ?.sortedBy(::distance)
                ?.take(8)
                ?: emptyList()
            // 相邻缩放层级预取：刚跨层时备 4 块中心瓦片；接近当前层级切换阈值时再提前备 6 块下一层瓦片。
            val ahead = ArrayList<ObliqueTileKey>()
            if (zoomDir != 0) ahead.addAll(obliqueLoader.prefetchKeys(plan, cam, zoomDir, 4))
            val neededPxPerMeter = cam.scale * 0.9f
            if (neededPxPerMeter >= obliqueLoader.pxPerMeter(plan.zoom) * 0.90f) {
                ahead.addAll(obliqueLoader.prefetchKeys(plan, cam, +1, 6))
            }
            obliqueLoader.adjacentZoom(plan.zoom, -1)?.let { lower ->
                if (neededPxPerMeter <= obliqueLoader.pxPerMeter(lower) * 1.15f) {
                    ahead.addAll(obliqueLoader.prefetchKeys(plan, cam, -1, 6))
                }
            }
            val aheadKeys = ahead.filter { obliqueLoader.cached(it) == null }
                .filter { key ->
                    !(lodActive && rasterRegion != null &&
                        isObliqueTileWhollyResidential(obliqueLoader.tileWorldBounds(key), rasterRegion))
                }
                .distinct()
            // 本帧需求集合：过期/离屏的待解码请求会被取消，避免快速缩放时旧层级请求占满解码线程。
            val keep = HashSet<ObliqueTileKey>(plan.keys.size + distinctAncestors.size + ring.size + aheadKeys.size + 8)
            keep.addAll(plan.keys)
            keep.addAll(distinctAncestors)
            keep.addAll(ring)
            keep.addAll(aheadKeys)
            obliqueLoader.updateFocus(plan)
            obliqueLoader.retainDemand(keep)
            // 入队顺序即同优先级顺序：LOD 父级兜底（少量关键）→ 视口中心优先的目标 → 外围一圈 → 相邻层级。
            // 对全部请求键调用 enqueue：缓存命中由 loader 统一计 hits 并立即返回 null，未命中才入队并计入 misses，
            // 这样 cacheStats 的命中率反映真实规划/预取请求（而不是只统计漏过预过滤的少数回退请求）。
            val critical = ArrayList<Deferred<ImageBitmap?>>()
            distinctAncestors.forEach { key ->
                obliqueLoader.enqueue(key, ObliqueTileLoader.PRIORITY_LOD_ANCESTOR)?.let(critical::add)
            }
            targets.sortedBy(::distance).forEach { key ->
                obliqueLoader.enqueue(key, ObliqueTileLoader.PRIORITY_VISIBLE)?.let(critical::add)
            }
            ring.forEach { key -> obliqueLoader.enqueue(key, ObliqueTileLoader.PRIORITY_RING) }
            aheadKeys.forEach { key -> obliqueLoader.enqueue(key, ObliqueTileLoader.PRIORITY_PREFETCH) }
            val nowLog = android.os.SystemClock.elapsedRealtime()
            if (zoomChanged || missingTargets.isNotEmpty() || suppressed > 0 || nowLog - lastPlanLogAt > 150L) {
                lastPlanLogAt = nowLog
                mapPerfLog(
                    context,
                    "tilePlan zoom=${plan.zoom} visible=${plan.keys.size} missing=${missingTargets.size} " +
                        "cached=$cachedCount lod=$lodActive suppressed=$suppressed " +
                        "ancestors=${distinctAncestors.size} ring=${ring.size} ahead=${aheadKeys.size} " +
                        obliqueLoader.cacheStats(),
                )
            }
            // 只等待关键瓦片（视口目标与 LOD 父级）；外围与相邻层在后台按优先级继续解码。
            // 相机继续变化时 collectLatest 取消等待，但解码队列保留并按新 keep 集合续跑。
            for (d in critical) {
                if (!d.isCompleted) d.await()
            }
        }
    }
}
