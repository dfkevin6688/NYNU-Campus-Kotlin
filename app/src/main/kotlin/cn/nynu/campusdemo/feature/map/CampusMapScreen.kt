package cn.nynu.campusdemo.feature.map

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import cn.nynu.campusdemo.CampusActivity
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.AnimationVector3D
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 24-unit 线性图标（与 Glyph 同一套画法）
internal const val mapBackIcon = "M20 12H4M11 5L4 12L11 19"
internal const val mapSearchIcon = "M11 4A7 7 0 1 0 11 18A7 7 0 1 0 11 4ZM16.5 16.5L21 21"
internal const val mapCloseIcon = "M6 6L18 18M18 6L6 18"
internal const val mapRouteIcon = "M7 18H16.5A3.5 3.5 0 0 0 16.5 11H7.5A3.5 3.5 0 0 1 7.5 4H16M14 1L17 4L14 7M7 18A2.5 2.5 0 1 1 2 18A2.5 2.5 0 1 1 7 18"
internal const val mapFitIcon = "M4 9V4H9M15 4H20V9M20 15V20H15M9 20H4V15"
internal const val mapChevronDown = "M6 9L12 15L18 9"
internal const val mapChevronUp = "M6 15L12 9L18 15"
internal const val mapLessonIcon = "M4 21V9L12 4L20 9V21M9 21V14H15V21"
internal const val mapCanteenIcon = "M5 3V21M5 3C8.5 3 8.5 11 5 11M17 3V21M14 3V9A3 3 0 0 0 20 9V3"
internal const val mapLayersIcon = "M12 3L2 8L12 13L22 8ZM2 12L12 17L22 12M2 16L12 21L22 16"
internal const val mapHeadUpIcon = "M12 4L4 20L12 16L20 20L12 4Z"
internal const val mapCalendarIcon = "M4 6H20V21H4ZM8 3V8M16 3V8M4 11H20"

internal val categoryOrder = listOf(
    "teaching" to ("教学楼" to mapLessonIcon),
    "library" to ("图书馆" to Glyph.book),
    "canteen" to ("食堂" to mapCanteenIcon),
    "gate" to ("校门" to Glyph.pin),
)

private enum class MapDialog { LAYERS, PANORAMAS, INDOOR_ROUTE, LOCATION_DIAGNOSTICS }

/** 地图全屏页：加载/错误兜底 + 加载完成后的主界面。 */
@Composable
internal fun CampusMapRoute(vm: CampusMapViewModel, target: String?, onClose: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    // 基础地图控制器随地图页存活：首次下载、更新提示、资源管理共用同一实例（任务去重）。
    val baseController = remember(context) { BaseMapController(context, scope) }
    val baseUi = baseController.ui
    DisposableEffect(lifecycleOwner, baseController) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) baseController.refreshLogin(scope)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            baseController.dispose()
        }
    }
    LaunchedEffect(baseController) { baseController.refreshLogin(scope) }
    LaunchedEffect(baseUi.changeGeneration) {
        if (baseUi.changeGeneration > 0) vm.onBaseMapChanged()
    }
    LaunchedEffect(Unit) { vm.start(target) }
    BackHandler(enabled = true) {
        if (state.needsBaseDownload) onClose() else handleCampusMapBack(state, vm, onClose)
    }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.45f
    val palette = remember(dark) { mapPalette(dark) }
    val suggestionsScroll = rememberLazyListState()
    val searchResultsScroll = rememberLazyListState()
    LaunchedEffect(state.query) { searchResultsScroll.scrollToItem(0) }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val error = state.error
        when {
            state.needsBaseDownload -> CampusMapPrepareHost(baseController, baseUi, onClose)
            state.loading -> MapLoading()
            error != null -> MapError(error, onRetry = vm::retry, onClose = onClose)
            state.manifest == null || state.outdoor == null ->
                MapError("地图数据不可用", onRetry = vm::retry, onClose = onClose)
            else -> MapContent(state, vm, palette, onClose, target, baseController, baseUi)
        }
        AnimatedVisibility(
            visible = state.searchOpen && state.manifest != null,
            enter = fadeIn(tween(210)) + slideInVertically(tween(210)) { it / 14 },
            exit = fadeOut(tween(180)),
        ) {
            if (state.manifest != null) CampusSearchOverlay(state, vm, suggestionsScroll, searchResultsScroll)
        }
        if (!state.searchOpen && state.tapCandidates.isNotEmpty()) {
            TapCandidateDialog(state.tapCandidates, vm::chooseTapCandidate, vm::dismissTapCandidates)
        }
    }
}

/**
 * 首次准备页协调：登录后自动检查并下载基础地图；下载完成由 [baseUi] 的 changeGeneration
 * 触发 ViewModel 重新加载，页面自动切到真实校园地图（无需重新打开）。
 */
@Composable
private fun CampusMapPrepareHost(base: BaseMapController, baseUi: BaseMapUiState, onClose: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(baseUi.loggedIn, baseUi.loginUnknown, baseUi.installed) {
        if (baseUi.loggedIn && !baseUi.installed) base.prepareOrRetry()
    }
    CampusMapPrepareScreen(
        state = baseUi,
        onCancel = base::cancel,
        onRetry = base::prepareOrRetry,
        onLogin = { context.startActivity(Intent(context, CampusActivity::class.java)) },
        onClose = onClose,
    )
}

/** 地图更新提示（不遮挡操作、不打断当前使用）：有新版本可立即更新或稍后；下载中可取消。 */
@Composable
private fun MapUpdateBanner(
    state: BaseMapUiState,
    modifier: Modifier = Modifier,
    onUpdate: () -> Unit,
    onLater: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.widthIn(max = 460.dp).fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = colors.surface,
        tonalElevation = 2.dp,
        shadowElevation = 3.dp,
    ) {
        if (state.downloading) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (state.phase == HdDownloadPhase.VERIFYING) "正在校验新地图…" else "正在更新校园地图 ${state.percent}%",
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 40.dp)) { Text("取消") }
                }
                LinearProgressIndicator(
                    progress = { state.percent / 100f },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                )
                Text(
                    "更新不会打断当前地图，完成后下次进入生效。",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
            }
        } else {
            Row(
                Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp).heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("校园地图有新版本", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    state.availableVersion?.let {
                        Text("数据版本 $it · 当前地图可继续使用", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                TextButton(onClick = onLater, modifier = Modifier.heightIn(min = 44.dp)) { Text("稍后") }
                Button(
                    onClick = onUpdate,
                    modifier = Modifier.heightIn(min = 44.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) { Text("立即更新", fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
private fun MapLoading() {
    Box(Modifier.fillMaxSize().semantics { contentDescription = "正在加载校园地图" }, contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
private fun MapError(message: String, onRetry: () -> Unit, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Mark(Glyph.pin, 38.dp, colors.primary)
        Text("校园地图暂时打不开", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(message, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) { Text("返回") }
            Button(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text("重试") }
        }
    }
}

/**
 * P4.11 页面协调层（已瘦身）：只负责创建共享对象、计算视口几何、组装 [MapScaffold] 并把
 * 定位会话（MapLocationEffects）、相机协调（MapCameraEffects）、地图舞台（MapStage）、
 * 页面 chrome（MapChromeLayout）、对话框与 Debug 校准浮层组合起来；不直接处理手势/定位生命周期。
 */
@Composable
private fun MapContent(
    state: CampusMapUiState, vm: CampusMapViewModel, palette: MapPalette, onClose: () -> Unit, target: String?,
    baseController: BaseMapController, baseUi: BaseMapUiState,
) {
    val outdoor = state.outdoor!!
    val manifest = state.manifest!!
    val density = LocalDensity.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer()
    val painter = remember(measurer) { MapLabelPainter(measurer) }
    val outdoorRender = remember(outdoor) { OutdoorRenderCache(outdoor) }
    // 2.5D 静态底图缓存：只缓存地面/道路/楼体/墙/阴影，动态层仍逐帧按当前相机与状态绘制。
    val staticBase = rememberStaticBaseCache(context, scope)
    val floor = state.floor
    val indoorRender = remember(floor) { floor?.let { IndoorRenderCache(it) } }
    val controller = remember(scope) { MapCameraController(scope) }
    val session = remember(manifest.version, outdoor) { MapLocationSession(context, manifest, outdoor) }
    val view = remember { MapCameraViewState() }
    val createdElapsedMs = remember { android.os.SystemClock.elapsedRealtime() }
    val browseStore = remember(context) { MapBrowseStore(context) }
    val debugBuild = remember(context) { (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 }
    // 采集工具已独立为「南师地图采集助手」；主应用普通界面不再创建采集控制器/浮层。
    // Debug 包仅在存在旧采集记录时保留只读迁移导出出口（不删除旧记录）。
    val legacyCalibration = remember(context, debugBuild) {
        if (debugBuild) loadLegacyCalibrationInfo(context) else LegacyCalibrationInfo()
    }
    var legacyCalibrationMessage by remember { mutableStateOf<String?>(null) }
    var topInset by remember { mutableStateOf(0f) }
    var bottomInset by remember { mutableStateOf(0f) }
    var dialog by remember { mutableStateOf<MapDialog?>(null) }
    LaunchedEffect(state.searchOpen, state.tapCandidates.isNotEmpty()) {
        if (state.searchOpen || state.tapCandidates.isNotEmpty()) dialog = null
    }
    BackHandler(dialog == MapDialog.LOCATION_DIAGNOSTICS) { dialog = null }
    var hdBusy by remember { mutableStateOf(false) }
    var hdMessage by remember { mutableStateOf<String?>(null) }
    var hdError by remember { mutableStateOf(false) }

    // 权限申请：仅前台；结果写入统一定位会话（精确权限后重置定位源并请求居中）
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        session.onPermissionResult(view, vm.state.value.zone) { vm.restoreZone("all") }
    }
    val mapFocus = remember { FocusRequester() }
    var candidateWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.tapCandidates.isNotEmpty()) {
        if (state.tapCandidates.isNotEmpty()) {
            candidateWasOpen = true
        } else if (candidateWasOpen) {
            candidateWasOpen = false
            runCatching { mapFocus.requestFocus() }
        }
    }
    // 高清扩展包依赖基础地图版本：基础版本变化时重建加载器，旧高清包不兼容则停用并保留文件。
    // 比较对象是已安装基础包的“发布版本”（current.json 的 version，如 2026.12.22），
    // 不是包内 manifest.version 的数据构建版本，否则高清清单 baseVersion 永远匹配不上。
    val baseReleaseVersion = remember(context, manifest, baseUi.changeGeneration) {
        hdBaseVersion(BaseMapStore(context.filesDir).installed()?.version, manifest.version)
    }
    val obliqueLoader = remember(context, baseReleaseVersion) { ObliqueTileLoader(context, baseReleaseVersion) }
    val pointIcons = remember(context) { PointIconStore(context) }
    var obliqueReady by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(obliqueLoader) {
        obliqueReady = obliqueLoader.init()
        mapPerfLog(context, "obliqueCache ready=$obliqueReady budgetKB=${obliqueLoader.maxCacheBytes / 1024}")
    }
    // 高清实景控制器：随地图页存活，关闭图层/管理面板不中断下载；退出页面保留临时分片供下次续传。
    val hdController = rememberMapHdController(context, scope, obliqueLoader, baseReleaseVersion, manifest.demo) {
        obliqueReady == true && obliqueLoader.georef != null
    }
    rememberObliqueLoaderLifecycle(context, obliqueLoader, pointIcons, state.points)
    // 高清扩展包：系统文件选择器挑本机 zip → 完整校验 → 原子替换；不联网、不接触 assets
    val hdPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || hdBusy) return@rememberLauncherForActivityResult
        hdBusy = true
        hdError = false
        hdMessage = "正在校验高清扩展包…"
        scope.launch {
            val result = obliqueLoader.importHdPack { context.contentResolver.openInputStream(uri) }
            hdController.onLocalImportFinished(result.ok)
            hdBusy = false
            hdError = !result.ok
            hdMessage = result.message
        }
    }

    val savedBrowse = remember(manifest.version) {
        if (target == null) browseStore.load()?.takeIf { it.isValidFor(manifest.version) } else null
    }
    var preferVector by rememberSaveable { mutableStateOf(savedBrowse?.preferVector ?: false) }
    val georef = obliqueLoader.georef
    val hdInfo = obliqueLoader.hdInfo
    val packGeneration = obliqueLoader.packGeneration
    // 有 45° 斜视底图包时室外默认显示实景底图；矢量 2.5D 作为可切换的示意层/兜底
    val rasterMode = floor == null && obliqueReady == true && georef != null && !preferVector
    val hdState = hdController.ui
    // 已安装基础地图后：后台异步检查更新（默认每 24 小时最多一次），不阻塞地图展示。
    LaunchedEffect(manifest.version, baseUi.loggedIn) {
        if (baseUi.loggedIn) baseController.autoCheckIfDue()
    }
    var updateDismissedVersion by remember { mutableStateOf<String?>(null) }
    val showUpdateBanner = baseUi.installed && (
        (baseUi.updateAvailable && baseUi.availableVersion != null && baseUi.availableVersion != updateDismissedVersion) ||
            (baseUi.downloading && baseUi.availableVersion != null)
        )
    val layerThumbnails = rememberMapLayerThumbnails(scope, obliqueLoader, outdoor, manifest, state.zone, palette, obliqueReady == true && georef != null, packGeneration)
    LaunchedEffect(savedBrowse, manifest.version) {
        if (savedBrowse != null && state.zone != savedBrowse.zone) vm.restoreZone(savedBrowse.zone)
    }
    val selectedPoint = state.selectedPoint
    val highlightedPointIds = remember(state.pointGroup, state.points, manifest) {
        state.pointGroup?.let { gid ->
            state.points.filter { PointGroups.indexable(it) && PointGroups.groupOf(it.typeId)?.id == gid }.map { it.id }.toSet()
        } ?: emptySet()
    }
    // 当前默认 A：D 修正轮廓只保留数据/代码/回放报告，默认不参与点选与额外标记
    val correctedRoofShapes = remember(state.correctedRoofs) {
        if (USE_D_ROOF_CORRECTIONS_DEFAULT) state.correctedRoofs.associate { it.buildingId to it.roofShape } else emptyMap()
    }
    // 显示标记：五栋重点楼固定显示锚点（D 启用时才追加当前选中的修正楼栋）
    val roofMarkers = remember(state.roofs, state.correctedRoofs, state.selectedBuildingId) {
        state.roofs + if (USE_D_ROOF_CORRECTIONS_DEFAULT) {
            state.correctedRoofs.filter { it.buildingId == state.selectedBuildingId }
        } else emptyList()
    }
    MapLocationEffects(
        session = session, floorActive = state.floorLevel != null,
        showNotice = vm::showLocationNotice, dismissNotice = vm::dismissLocationNotice,
    )
    LaunchedEffect(state.locationNotice) {
        if (state.locationNotice != null) {
            delay(4200)
            vm.dismissLocationNotice()
        }
    }
    val visiblePoints = remember(state.points, state.showPublicPoints, state.publicPointFilter, state.selectedPointId, state.pointGroup) {
        state.points.filter { point ->
            point.id == state.selectedPointId ||
                (state.pointGroup != null && point.id in highlightedPointIds) ||
                (state.showPublicPoints && (state.publicPointFilter == null ||
                    PointGroups.groupOf(point.typeId)?.id == state.publicPointFilter))
        }
    }
    // P4 导航原型：仅在室外把当前有效定位上报给路线/动态导航（不保存历史轨迹）
    LaunchedEffect(session.snapshot.localX, session.snapshot.localY, session.snapshot.status, state.floorLevel) {
        if (state.floorLevel != null) return@LaunchedEffect
        val hdg = if (session.headingReliable && session.headingDeg.isFinite()) session.headingDeg else null
        vm.onLocationForNavigation(
            session.snapshot.localX, session.snapshot.localY, session.snapshot.accuracyM, hdg,
            session.snapshot.markerVisible,
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        // 横屏/宽屏采用「地图 + 侧栏」并排：地图占左侧，顶栏与卡片收进右侧栏
        val wide = width > height * 1.15f
        val sidebarWidthPx = if (wide) {
            (width * 0.40f).coerceIn(with(density) { 272.dp.toPx() }, with(density) { 380.dp.toPx() })
        } else 0f
        val mapWidth = width - sidebarWidthPx
        val navBottomPx = WindowInsets.navigationBars.getBottom(density).toFloat()
        val fitTop = if (wide) with(density) { 14.dp.toPx() } else topInset
        val fitBottom = if (wide) navBottomPx + with(density) { 14.dp.toPx() } else bottomInset
        val selectedBuilding = state.selectedBuilding
        val logicalBounds: MapBounds = remember(floor, state.selectedBuildingId, selectedBuilding, selectedPoint, state.zone, manifest, outdoor) {
            when {
                floor != null -> floor.bounds
                selectedBuilding != null -> selectedBuilding.shape.bounds
                selectedPoint != null -> MapBounds(selectedPoint.x - 70f, selectedPoint.y - 70f, selectedPoint.x + 70f, selectedPoint.y + 70f)
                state.zone != "all" -> manifest.zone(state.zone)?.bounds ?: outdoor.bounds
                // 默认全景取景：适度减少最南侧专家公寓住宅尾部占用，优先常用教学/生活/图书馆/体育区；
                // 真实坐标、搜索/导航定位与最小缩放（仍可查看完整全校）不变。
                else -> defaultCampusFramingBounds(outdoor, outdoorRender.expertApartment)
            }
        }
        val framingBounds: MapBounds = remember(rasterMode, logicalBounds, georef, obliqueReady, outdoor, state.zone, state.selectedBuildingId, state.selectedPointId) {
            if (rasterMode && georef != null) {
                if (state.selectedBuildingId != 0 || state.selectedPointId != 0) {
                    georef.boundsToRaster(logicalBounds)
                } else {
                    // 先投影每栋楼再合并，避免把分区外包矩形的空角也旋转进视口；全校默认取景适当减少最南端住宅尾部占用。
                    val zoneBuildings = defaultFramingBuildings(outdoor, outdoorRender.expertApartment, state.zone)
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
        val sc = MapScaffold(
            state = state, vm = vm, manifest = manifest, outdoor = outdoor, palette = palette, painter = painter,
            outdoorRender = outdoorRender, staticBase = staticBase, indoorRender = indoorRender, floor = floor, controller = controller,
            session = session, view = view, wide = wide, mapWidth = mapWidth, height = height,
            fitTop = fitTop, fitBottom = fitBottom, topInset = topInset, bottomInset = bottomInset,
            sidebarWidthPx = sidebarWidthPx, fitCamera = fitCamera, viewBounds = if (floor != null) framingBounds else locationViewBounds,
            locationViewBounds = locationViewBounds, minScale = minScale, maxScale = maxScale, rasterMode = rasterMode,
            obliqueReady = obliqueReady, georef = georef, obliqueLoader = obliqueLoader, pointIcons = pointIcons,
            roofMarkers = roofMarkers, visiblePoints = visiblePoints, highlightedPointIds = highlightedPointIds, correctedRoofShapes = correctedRoofShapes,
            density = density, scope = scope, debugBuild = debugBuild, browseStore = browseStore,
            createdElapsedMs = createdElapsedMs, target = target,
        )
        MapCameraEffects(sc, savedBrowse, preferVector, target, packGeneration, browseStore, context)
        val requestLocationPermission: () -> Unit = {
            locationPermissionLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
        }
        MapStage(
            sc = sc,
            showLocationDiag = dialog == MapDialog.LOCATION_DIAGNOSTICS,
            onCloseLocationDiag = { dialog = null },
            onOpenLayers = { hdMessage = null; hdError = false; dialog = MapDialog.LAYERS },
            onRequestLocationPermission = requestLocationPermission,
        )
        if (showUpdateBanner) {
            MapUpdateBanner(
                state = baseUi,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding()
                    .padding(top = if (wide) 10.dp else 64.dp, start = 16.dp, end = 16.dp),
                onUpdate = { baseController.startUpdate() },
                onLater = { updateDismissedVersion = baseUi.availableVersion },
                onCancel = { baseController.cancel() },
            )
        }
        MapChromeLayout(
            sc = sc, onClose = onClose,
            onBackOverride = {
                (dialog == MapDialog.LOCATION_DIAGNOSTICS).also { if (it) dialog = null }
            },
            onTopInset = { topInset = it }, onBottomInset = { bottomInset = it },
            onOpenPanoramaList = { dialog = MapDialog.PANORAMAS },
            onOpenIndoorRoute = { dialog = MapDialog.INDOOR_ROUTE },
        )

        MapDialogHost(
            sc = sc, obliqueReady = obliqueReady, hdState = hdState, baseUi = baseUi, hdBusy = hdBusy, hdMessage = hdMessage, hdError = hdError,
            thumbnails = layerThumbnails,
            layersVisible = dialog == MapDialog.LAYERS,
            onRaster = { preferVector = false },
            onVector = { preferVector = true },
            onImport = {
                if (!hdBusy) {
                    hdMessage = null
                    hdError = false
                    hdPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                }
            },
            onOpenHdManage = {},
            onHdDownload = { hdController.startOrResume() },
            onHdPause = { hdController.pause() },
            onHdDelete = { hdController.deleteInstalled() },
            onHdViewRaster = { preferVector = false; dialog = null },
            onHdLogin = { context.startActivity(Intent(context, CampusActivity::class.java)) },
            onHdPageVisible = { hdController.refresh() },
            onBaseCheck = { baseController.checkNow() },
            onBaseUpdate = { baseController.startUpdate() },
            onBaseRedownload = { baseController.redownload() },
            onBaseDelete = { baseController.deleteBase() },
            onBaseCancel = { baseController.cancel() },
            onOpenLocationDiag = { dialog = MapDialog.LOCATION_DIAGNOSTICS },
            legacyCalibration = legacyCalibration,
            legacyMessage = legacyCalibrationMessage,
            onExportLegacyCalibration = {
                if (!hdBusy) legacyCalibrationMessage = exportLegacyCalibrationZip(context, manifest)
            },
            onOpenPanoramaList = { dialog = MapDialog.PANORAMAS },
            onDismissLayers = { if (!hdBusy) dialog = null },
            panoramaListVisible = dialog == MapDialog.PANORAMAS,
            onSelectPanorama = { scene -> vm.selectPanorama(scene.id); dialog = null },
            onDismissPanoramaList = { dialog = null },
            indoorRouteVisible = dialog == MapDialog.INDOOR_ROUTE,
            onConfirmIndoorRoute = { from, to, pref -> vm.planIndoorRoute(from, to, pref); dialog = null },
            onDismissIndoorRoute = { dialog = null },
        )
    }
}