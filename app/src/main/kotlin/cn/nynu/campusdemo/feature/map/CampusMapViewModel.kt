package cn.nynu.campusdemo.feature.map

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

/** 校园地图页面状态。室外/室内共用一套相机与选择状态，楼层非空即处于室内视图。 */
internal data class CampusMapUiState(
    val loading: Boolean = true,
    val error: String? = null,
    /** 尚未安装基础校园地图（正式版首次进入）：显示原生下载页，不显示错误页或合成样例。 */
    val needsBaseDownload: Boolean = false,
    val manifest: CampusMapManifest? = null,
    val outdoor: OutdoorMap? = null,
    val points: List<PublicPoint> = emptyList(),
    val roofs: List<RoofAnchor> = emptyList(),
    val correctedRoofs: List<RoofAnchor> = emptyList(),
    val extras: Map<Int, BuildingExtra> = emptyMap(),
    val demo: Boolean = false,
    val zone: String = "all",
    val selectedBuildingId: Int = 0,
    val selectedPointId: Int = 0,
    val pointGroup: String? = null,
    val selectedPkg: Int = 0,
    val floorLevel: Int? = null,
    val floors: Map<Int, IndoorFloor>? = null,
    val sameFloorOpen: Boolean = false,
    val indoorLoading: Boolean = false,
    val indoorError: String? = null,
    val selectedRoomId: Int = 0,
    val roomName: String? = null,
    val roomLevel: Int? = null,
    /** P3 房间联合键（精确回到同一房间；旧数据为空）。 */
    val roomKey: String? = null,
    /** P3 当前楼翼筛选（仅多楼翼楼栋生效；null=全部声明的楼翼）。 */
    val selectedWing: String? = null,
    val category: String? = null,
    val searchOpen: Boolean = false,
    val query: String = "",
    val searchPending: Boolean = false,
    val searchResults: PlaceSearchResult = PlaceSearchResult(),
    /** P4.13 最近搜索（仅本机保存，可清除）。 */
    val searchHistory: List<String> = emptyList(),
    val notice: String? = null,
    val locationNotice: String? = null,
    val showPublicPoints: Boolean = true,
    val publicPointFilter: String? = null,
    val tapCandidates: List<MapTapCandidate> = emptyList(),
    /** P2.5 官方在线全景/航拍：可选图层开关与当前选中的场景。 */
    val panoramas: List<PanoramaScene> = emptyList(),
    val panoramaBuildingLinks: Map<Int, String> = emptyMap(),
    val showGroundPanorama: Boolean = false,
    val showAerialPanorama: Boolean = false,
    val selectedPanoramaId: String = "",
    /** P4 离线步行路线试验（路网未经现场核验；真实地图含 navigation-v2.json 时开放，界面保留试验提示）。 */
    val navNetworkReady: Boolean = false,
    val navPrototypeEnabled: Boolean = false,
    val navPanelOpen: Boolean = false,
    /** 动态导航“回到当前位置”：递增触发相机重新跟随。 */
    val navRecenterTick: Int = 0,
    val navRoute: NavRoute? = null,
    val navPick: NavPickTarget? = null,
    val navStartX: Float? = null,
    val navStartY: Float? = null,
    val navStartLabel: String = "",
    val navEndX: Float? = null,
    val navEndY: Float? = null,
    val navEndLabel: String = "",
    val navEndUnverified: Boolean = false,
    /** 楼栋终点附近的道路候选（仅诊断/提示；未确认入口时默认仍走最近道路，不因更短自动切换）。 */
    val navEndCandidates: List<NavEndpointCandidateInfo> = emptyList(),
    /** 终点是否使用了现场确认的日常入口（存在时优先于道路候选）。 */
    val navEndConfirmedEntrance: Boolean = false,
    val navNotice: String? = null,
    val navNavigating: Boolean = false,
    val navProgress: NavProgress? = null,
    val navArrived: Boolean = false,
    /** P4 indoor prototype: selected room-to-room route (only for prototype buildings). */
    val indoorRoute: IndoorRoute? = null,
    /** 该室内路线所属楼栋包 id（0=未知/无）；用于逐段导航校验路线与目标楼栋一致，避免沿用其它楼栋的旧路线。 */
    val indoorRoutePkg: Int = 0,
    val indoorPreference: IndoorVerticalPreference = IndoorVerticalPreference.ANY,
    /** P4.7 室内外分段路线（入口未确认时保持局部路线）。 */
    val navContinuous: ContinuousRoute? = null,
    val navTargetRoomLabel: String = "",
    val navTargetRoomKey: String = "",
    val navEndBuildingPkg: Int = 0,
    val entrances: EntranceRegistry = EntranceRegistry.EMPTY,
    /** P4.12 室内外逐段导航：已确认入口 + 室内路线时的手动确认阶段。 */
    val navStaged: StagedNavPlan? = null,
    val navStage: StagedNavStage = StagedNavStage.IDLE,
    val navStagePrompt: Boolean = false,
    val navStageNotice: String? = null,
    val navPromptDistanceM: Float? = null,
) {
    val selectedPanorama: PanoramaScene? get() = if (selectedPanoramaId.isBlank()) null else panoramas.firstOrNull { it.id == selectedPanoramaId && it.available }
    val visiblePanoramas: List<PanoramaScene>
        get() = panoramas.filter { it.available && ((it.kind == PanoramaKind.GROUND && showGroundPanorama) || (it.kind == PanoramaKind.AERIAL && showAerialPanorama)) }
    fun panoramaForBuilding(buildingId: Int): PanoramaScene? =
        panoramaBuildingLinks[buildingId]?.let { id -> panoramas.firstOrNull { it.id == id && it.available } }

    val selectedBuilding: OutdoorBuilding? get() = outdoor?.buildingById?.get(selectedBuildingId)
    val selectedPoint: PublicPoint? get() = if (selectedPointId == 0) null else points.firstOrNull { it.id == selectedPointId }
    val selectedInfo: MapBuildingInfo? get() = manifest?.buildingById?.get(selectedPkg)
    val floor: IndoorFloor? get() = floors?.get(floorLevel)
    val indoor: Boolean get() = floorLevel != null && floors != null
}

internal enum class NavPickTarget { START, END }

internal class CampusMapViewModel(application: Application) : AndroidViewModel(application) {
    /**
     * 数据源：优先私有目录中在线分发安装的基础地图；仅开发构建（campus_map_dev_assets=true）才允许
     * 读取 assets 注入的真实数据或合成样例。正式 Release 未下载基础地图时进入首次下载页。
     */
    private val repo = CampusMapRepository(
        assets = application.assets,
        filesDir = application.filesDir,
        allowDevAssets = runCatching {
            application.resources.getBoolean(cn.nynu.campusdemo.R.bool.campus_map_dev_assets)
        }.getOrDefault(false),
    )
    private val searchHistoryStore = MapSearchHistoryStore(application)
    internal val _state = MutableStateFlow(CampusMapUiState())
    val state: StateFlow<CampusMapUiState> = _state.asStateFlow()

    private var bundle: CampusMapBundle? = null
    private var started = false
    private var searchJob: Job? = null
    private var indoorJob: Job? = null
    private var generation = 0
    private var pendingTarget: String? = null
    internal var navRouter: NavRouter? = null
    internal var navTracker: NavProgressTracker? = null
    internal var lastLocationLocal: FloatArray? = null // [x, y, accuracyM, headingDeg?]
    internal var lastRerouteMs = 0L
    private var entrancesLoaded = false
    private val createdAtMs = android.os.SystemClock.elapsedRealtime()

    /** 首次进入加载数据；target 是外部入口传来的地点原文/楼名+房号（浏览时为 null）。 */
    fun start(target: String?) {
        val wanted = target?.trim()?.takeIf { it.isNotEmpty() }
        if (started) {
            if (wanted != null) applyTarget(wanted)
            return
        }
        started = true
        if (wanted != null) pendingTarget = wanted
        viewModelScope.launch {
            try {
                val t0 = android.os.SystemClock.elapsedRealtime()
                val loaded = repo.load()
                val t1 = android.os.SystemClock.elapsedRealtime()
                bundle = loaded
                _state.update {
                    it.copy(
                        loading = false, error = null, needsBaseDownload = false, manifest = loaded.manifest, outdoor = loaded.outdoor,
                        points = loaded.points, roofs = loaded.roofs, correctedRoofs = loaded.correctedRoofs,
                        extras = loaded.extras, demo = loaded.manifest.demo,
                        panoramas = loaded.panoramas.scenes,
                        panoramaBuildingLinks = loaded.panoramas.buildingLinks,
                    )
                }
                val t2 = android.os.SystemClock.elapsedRealtime()
                mapPerfLog(getApplication(), "loadMs=${t1 - t0} stateMs=${t2 - t0}")
                val hist = searchHistoryStore.load().entries
                if (hist.isNotEmpty()) _state.update { it.copy(searchHistory = hist) }
                // P4.1 离线路网可选加载：本机生成目录带 navigation-v2.json 时开放导航入口
                // （样例包无该文件；路网未经现场核验，界面保留“试验·未实测”提示）。
                if (!entrancesLoaded) {
                    entrancesLoaded = true
                    val reg = repo.loadEntrances()
                    _state.update { it.copy(entrances = reg) }
                }
                val net = repo.loadNavigationNetwork()
                if (net != null) {
                    navRouter = NavRouter(net)
                    _state.update { it.copy(navNetworkReady = true, navPrototypeEnabled = true) }
                }
                pendingTarget?.let { t ->
                    pendingTarget = null
                    applyTarget(t)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: MapDataMissingException) {
                // 正式版首次进入：没有基础地图 → 进入原生下载准备页（不是错误）。
                started = false
                _state.update { it.copy(loading = false, error = null, needsBaseDownload = true) }
            } catch (e: Throwable) {
                started = false
                _state.update { it.copy(loading = false, error = describe(e)) }
            }
        }
    }

    fun retry() {
        if (_state.value.loading) return
        _state.update { it.copy(loading = true, error = null, needsBaseDownload = false) }
        viewModelScope.launch {
            repo.reload()
            started = false
            start(null)
        }
    }

    /**
     * 基础地图安装/更新/删除后的协调：
     *  - 首次安装完成：自动加载真实校园地图，无需重新打开页面；
     *  - 已在使用旧地图时安装新版本：当前会话继续用旧数据，提示下次进入生效；
     *  - 用户显式删除基础地图：回到首次准备页（发布版无内置样例，不会展示虚拟校园）。
     */
    fun onBaseMapChanged() {
        viewModelScope.launch {
            val hadMap = _state.value.manifest != null
            if (hadMap) {
                if (repo.hasDataSource()) {
                    _state.update { it.copy(notice = "校园地图已更新，下次进入地图后生效") }
                    return@launch
                }
                bundle = null
                started = false
                _state.update {
                    CampusMapUiState(
                        loading = false, needsBaseDownload = true,
                        searchHistory = it.searchHistory,
                    )
                }
                return@launch
            }
            repo.reload()
            if (!repo.hasDataSource()) {
                _state.update { it.copy(loading = false, needsBaseDownload = true, error = null) }
                return@launch
            }
            started = false
            _state.update { it.copy(loading = true, needsBaseDownload = false, error = null) }
            start(null)
        }
    }

    private fun describe(e: Throwable): String = when (e) {
        is CampusMapParser.Malformed -> e.message ?: "地图数据格式异常"
        is IOException -> e.message?.takeIf { it.isNotBlank() } ?: "地图数据读取失败"
        else -> "地图数据读取失败"
    }

    /** 外部入口直达：唯一房间/楼栋 → 定位；多候选 → 打开搜索层交用户选；未匹配 → 回到搜索框可改词。 */
    fun applyTarget(raw: String) {
        val q = PlaceText.clean(raw)
        if (q.isEmpty()) return
        val resolver = bundle?.resolver
        if (resolver == null) {
            pendingTarget = raw
            return
        }
        when (val r = resolver.resolve(q)) {
            is PlaceResolution.Room -> selectBuildingFor(r.hit.building, true, r.hit.level, r.hit.roomName, r.hit.roomKey)
            is PlaceResolution.Building -> selectBuildingFor(r.building, false)
            is PlaceResolution.BuildingWithoutRoom -> {
                selectBuildingFor(r.building, false)
                _state.update { it.copy(notice = "已找到${r.building.name}，未收录该教室") }
            }
            is PlaceResolution.Candidates -> openSearch(q)
            PlaceResolution.None -> {
                searchJob?.cancel()
                _state.update {
                    it.copy(searchOpen = true, query = q, searchPending = false, searchResults = PlaceSearchResult(),
                        notice = null, tapCandidates = emptyList())
                }
            }
        }
    }

    private fun selectBuildingFor(
        building: MapBuildingInfo, openFloor: Boolean, level: Int? = null, roomName: String? = null,
        roomKey: String? = null,
    ) {
        val outdoor = _state.value.outdoor ?: return
        val ob = outdoor.buildingByPkg[building.id]
        indoorJob?.cancel()
        generation++
        val zone = building.zone.takeIf { z -> _state.value.manifest?.zone(z) != null } ?: "all"
        _state.update {
            it.copy(
                zone = zone, selectedBuildingId = ob?.id ?: 0, selectedPkg = building.id,
                floorLevel = null, floors = null, sameFloorOpen = false, indoorLoading = false, indoorError = null,
                selectedRoomId = 0, roomName = null, roomLevel = null, roomKey = null, selectedWing = null,
                category = null, notice = null, indoorRoute = null, indoorRoutePkg = 0,
                tapCandidates = emptyList(), selectedPointId = 0, pointGroup = null, selectedPanoramaId = "",
            )
        }
        if (openFloor) openFloors(level, roomName, roomKey)
    }

    /** 室外点选楼栋（0 = 取消选中）。 */
    fun selectBuilding(outdoorId: Int) {
        val outdoor = _state.value.outdoor ?: return
        val ob = outdoor.buildingById[outdoorId] ?: return
        indoorJob?.cancel()
        generation++
        _state.update {
            it.copy(
                selectedBuildingId = outdoorId, selectedPkg = ob.pkg, floorLevel = null, floors = null, sameFloorOpen = false,
                indoorLoading = false, indoorError = null, selectedRoomId = 0, roomName = null,
                roomLevel = null, roomKey = null, selectedWing = null, category = null, notice = null,
                tapCandidates = emptyList(), selectedPointId = 0, pointGroup = null, selectedPanoramaId = "",
                indoorRoute = null, indoorRoutePkg = 0,
            )
        }
    }

    fun clearSelection() {
        indoorJob?.cancel()
        generation++
        _state.update {
            it.copy(
                selectedBuildingId = 0, selectedPkg = 0, floorLevel = null, floors = null, sameFloorOpen = false, indoorLoading = false,
                indoorError = null, selectedRoomId = 0, roomName = null, roomLevel = null, roomKey = null,
                selectedWing = null, notice = null, indoorRoute = null, indoorRoutePkg = 0,
                tapCandidates = emptyList(), selectedPointId = 0, selectedPanoramaId = "",
            )
        }
    }

    /** 分区切换只移动视野并退出选择；不限制搜索范围。 */
    fun selectZone(zoneId: String) {
        if (_state.value.zone == zoneId) return
        indoorJob?.cancel()
        generation++
        _state.update {
            it.copy(
                zone = zoneId, selectedBuildingId = 0, selectedPkg = 0, floorLevel = null, floors = null, sameFloorOpen = false,
                indoorLoading = false, indoorError = null, selectedRoomId = 0, roomName = null, roomLevel = null,
                roomKey = null, selectedWing = null, category = null, notice = null, tapCandidates = emptyList(),
                selectedPointId = 0, pointGroup = null, selectedPanoramaId = "", indoorRoute = null, indoorRoutePkg = 0,
            )
        }
    }

    /** P1 浏览状态恢复：只设置分区，不清除其它状态（首帧由地图页接续相机）。 */
    fun restoreZone(zoneId: String) {
        val s = _state.value
        val valid = zoneId == "all" || s.manifest?.zone(zoneId) != null
        if (!valid || s.zone == zoneId) return
        _state.update { it.copy(zone = zoneId) }
    }

    /** 进入选中楼栋的楼层视图；level/roomName/roomKey 为空时按默认楼层打开。 */
    fun openFloors(level: Int? = null, roomName: String? = null, roomKey: String? = null) {
        val manifest = _state.value.manifest ?: return
        val pkg = _state.value.selectedPkg
        val info = manifest.buildingById[pkg] ?: return
        if (info.indoorFile.isBlank() || info.floors.isEmpty()) {
            _state.update { it.copy(indoorError = "暂时没有这层的平面图") }
            return
        }
        indoorJob?.cancel()
        val gen = ++generation
        val wing = _state.value.selectedWing
        _state.update {
            it.copy(indoorLoading = true, indoorError = null, notice = null, selectedRoomId = 0, tapCandidates = emptyList())
        }
        val floorStart = android.os.SystemClock.elapsedRealtime()
        indoorJob = viewModelScope.launch {
            try {
                val floors = repo.loadFloors(info, wing)
                if (gen != generation) return@launch
                fun matches(f: IndoorFloor, name: String?): IndoorRoom? {
                    if (name == null) return null
                    return f.rooms.firstOrNull { it.name == name }
                        ?: f.rooms.firstOrNull { it.rawName == name || it.doorSn == name }
                }
                val targetLevel = when {
                    level != null && floors.containsKey(level) -> level
                    roomKey != null -> floors.entries.firstOrNull { (_, f) -> f.rooms.any { it.key == roomKey } }?.key
                    roomName != null -> floors.entries.firstOrNull { (_, f) -> matches(f, roomName) != null }?.key
                    else -> floors.keys.first()
                } ?: floors.keys.first()
                val floor = floors[targetLevel] ?: floors.values.first()
                val room = when {
                    roomKey != null -> floor.rooms.firstOrNull { it.key == roomKey }
                    roomName != null -> matches(floor, roomName)
                    else -> null
                }
                _state.update {
                    it.copy(
                        indoorLoading = false, floors = floors, floorLevel = floor.level,
                        selectedRoomId = room?.id ?: 0,
                        roomName = room?.name?.takeIf { n -> n.isNotBlank() } ?: roomName ?: it.roomName,
                        roomLevel = if (room != null) floor.level else it.roomLevel,
                        roomKey = room?.key ?: roomKey,
                    )
                }
                mapPerfLog(getApplication(), "floorOpenMs=${android.os.SystemClock.elapsedRealtime() - floorStart} level=${floor.level} wing=${wing.orEmpty()}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (gen != generation) return@launch
                // 保持楼栋高亮，仅在卡片上说明没有该层平面
                _state.update { it.copy(indoorLoading = false, indoorError = "暂时没有这层的平面图") }
            }
        }
    }

    /** P3 多楼翼楼栋：切换楼翼（null=全部楼翼）；重新按翼筛选同一室内包（包已解析缓存，不重复读盘）。 */
    fun selectWing(wing: String?) {
        val s = _state.value
        val info = s.manifest?.buildingById?.get(s.selectedPkg) ?: return
        if (info.wings.size <= 1 || wing == s.selectedWing) return
        val nextWing = wing?.takeIf { it in info.wings }
        indoorJob?.cancel()
        val gen = ++generation
        val keepLevel = s.floorLevel
        val start = android.os.SystemClock.elapsedRealtime()
        _state.update {
            it.copy(selectedWing = nextWing, indoorLoading = true, indoorError = null, selectedRoomId = 0,
                roomName = null, roomLevel = null, roomKey = null, tapCandidates = emptyList())
        }
        indoorJob = viewModelScope.launch {
            try {
                val floors = repo.loadFloors(info, nextWing)
                if (gen != generation) return@launch
                val target = keepLevel?.takeIf { floors.containsKey(it) } ?: floors.keys.firstOrNull() ?: return@launch
                _state.update {
                    it.copy(indoorLoading = false, floors = floors, floorLevel = target)
                }
                mapPerfLog(getApplication(), "wingSwitchMs=${android.os.SystemClock.elapsedRealtime() - start} wing=${nextWing.orEmpty()} level=$target")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (gen != generation) return@launch
                _state.update { it.copy(indoorLoading = false, indoorError = "该楼翼暂无可用室内平面") }
            }
        }
    }

    /** 手动换层：清除上层房间高亮，保留“回到某室”的快捷操作。 */
    fun selectFloor(level: Int) {
        val s = _state.value
        val floors = s.floors ?: return
        if (!floors.containsKey(level) || s.floorLevel == level) return
        val t0 = android.os.SystemClock.elapsedRealtime()
        _state.update { it.copy(floorLevel = level, selectedRoomId = 0, indoorError = null, tapCandidates = emptyList()) }
        mapPerfLog(getApplication(), "floorSwitchMs=${android.os.SystemClock.elapsedRealtime() - t0} level=$level")
    }

    fun selectRoom(roomId: Int) {
        val s = _state.value
        val floor = s.floors?.get(s.floorLevel) ?: return
        val room = floor.rooms.firstOrNull { it.id == roomId } ?: return
        _state.update {
            it.copy(
                selectedRoomId = room.id,
                roomName = room.name.takeIf { n -> n.isNotBlank() } ?: room.rawName.takeIf { n -> n.isNotBlank() } ?: it.roomName,
                roomLevel = floor.level,
                roomKey = room.key.takeIf { k -> k.isNotBlank() } ?: it.roomKey,
                tapCandidates = emptyList(),
            )
        }
    }

    fun clearRoomSelection() {
        if (_state.value.selectedRoomId == 0) return
        _state.update { it.copy(selectedRoomId = 0, tapCandidates = emptyList()) }
    }

    /** “回到 304”：切回房间所在楼层并重新高亮（优先房间联合键，兼容旧数据按名称）。 */
    fun returnToRoom() {
        val s = _state.value
        val name = s.roomName ?: return
        val level = s.roomLevel ?: return
        val floor = s.floors?.get(level) ?: return
        val key = s.roomKey
        val room = (if (!key.isNullOrBlank()) floor.rooms.firstOrNull { it.key == key } else null)
            ?: floor.rooms.firstOrNull { it.name == name && it.isClassroom }
            ?: floor.rooms.firstOrNull { it.name == name || it.rawName == name || it.doorSn == name }
        _state.update {
            it.copy(floorLevel = level, selectedRoomId = room?.id ?: 0, indoorError = null,
                roomKey = room?.key?.takeIf { k -> k.isNotBlank() } ?: it.roomKey)
        }
    }

    /** 从室内退回室外，保留楼栋选中；再次进入室内会重新走 openFloors。 */
    fun backToBuilding() {
        indoorJob?.cancel()
        generation++
        _state.update {
            it.copy(
                floorLevel = null, floors = null, sameFloorOpen = false, indoorLoading = false, indoorError = null,
                selectedRoomId = 0, roomName = null, roomLevel = null, roomKey = null, selectedWing = null,
                tapCandidates = emptyList(), indoorRoute = null, indoorRoutePkg = 0,
            )
        }
    }

    /**
     * P4.12 逐段导航：为导航目标楼栋加载室内平面并切到指定楼层（不改变路线/阶段状态）。
     * 仅用于入口已现场确认后的逐层引导；无平面时保持室外，不抛错。
     */
    internal fun openNavigationIndoor(pkg: Int, level: Int?, roomKey: String? = null) {
        val manifest = _state.value.manifest ?: return
        val info = manifest.buildingById[pkg] ?: return
        if (info.indoorFile.isBlank() || info.floors.isEmpty()) return
        indoorJob?.cancel()
        val gen = ++generation
        _state.update { it.copy(indoorLoading = true, indoorError = null) }
        indoorJob = viewModelScope.launch {
            try {
                val floors = repo.loadFloors(info, null)
                if (gen != generation) return@launch
                val target = level?.takeIf { floors.containsKey(it) } ?: floors.keys.firstOrNull() ?: return@launch
                val floor = floors[target] ?: return@launch
                val key = roomKey?.takeIf { k -> k.isNotBlank() && floor.rooms.any { it.key == k } }
                val room = key?.let { k -> floor.rooms.firstOrNull { it.key == k } }
                _state.update {
                    it.copy(
                        indoorLoading = false, floors = floors, floorLevel = target, selectedPkg = pkg,
                        selectedRoomId = room?.id ?: 0, roomName = room?.name, roomLevel = if (room != null) target else it.roomLevel,
                        roomKey = key, selectedWing = null, indoorError = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (gen != generation) return@launch
                _state.update { it.copy(indoorLoading = false, indoorError = "该楼暂无可用室内平面") }
            }
        }
    }

    fun selectCategory(category: String?) {
        val next = category?.takeUnless { it == _state.value.category }
        if (next != null) clearSelection()
        _state.update { it.copy(category = next, pointGroup = null, selectedPointId = 0) }
    }

    /** P1 公共点选用途分组（与楼栋分类互斥；不移动相机，只更新高亮与列表）。 */
    fun selectPointGroup(groupId: String?) {
        val next = groupId?.takeUnless { it == _state.value.pointGroup }
        if (next != null) clearSelection()
        _state.update {
            it.copy(
                pointGroup = next, category = null, selectedPointId = 0, selectedBuildingId = 0, selectedPkg = 0,
                floorLevel = null, floors = null, sameFloorOpen = false, indoorLoading = false, indoorError = null,
                selectedRoomId = 0, roomName = null, roomLevel = null, roomKey = null, selectedWing = null,
                notice = null, tapCandidates = emptyList(),
                selectedPanoramaId = "",
            )
        }
    }

    /** P1 选中公共点位：收起楼栋/室内状态，聚焦由地图页根据 selectedPoint 处理；保留当前分组。 */
    fun selectPoint(pointId: Int) {
        val p = _state.value.points.firstOrNull { it.id == pointId } ?: return
        indoorJob?.cancel()
        generation++
        _state.update {
            it.copy(
                selectedPointId = p.id, selectedBuildingId = 0, selectedPkg = 0, floorLevel = null, floors = null, sameFloorOpen = false,
                indoorLoading = false, indoorError = null, selectedRoomId = 0, roomName = null, roomLevel = null,
                roomKey = null, selectedWing = null, category = null, notice = null, tapCandidates = emptyList(),
                searchOpen = false, selectedPanoramaId = "",
            )
        }
    }

    fun clearPointSelection() {
        if (_state.value.selectedPointId == 0) return
        _state.update { it.copy(selectedPointId = 0) }
    }

    /** P2.5 打开/关闭官方全景点位图层（地面/航拍分开）；关闭该层时顺带收起该层选中点。 */
    fun setPanoramaLayer(kind: PanoramaKind, enabled: Boolean) {
        val s = _state.value
        if (enabled && s.panoramas.none { it.available && it.kind == kind }) return
        _state.update { st ->
            val nextGround = if (kind == PanoramaKind.GROUND) enabled else st.showGroundPanorama
            val nextAerial = if (kind == PanoramaKind.AERIAL) enabled else st.showAerialPanorama
            val clear = st.selectedPanorama?.kind == kind && !enabled
            st.copy(
                showGroundPanorama = nextGround, showAerialPanorama = nextAerial,
                selectedPanoramaId = if (clear) "" else st.selectedPanoramaId,
            )
        }
    }

    /** P2.5 选中全景点位（不自动打开播放器；由用户点卡片/列表确认进入），清掉其它选中态。 */
    fun selectPanorama(sceneId: String) {
        val scene = _state.value.panoramas.firstOrNull { it.id == sceneId && it.available } ?: return
        indoorJob?.cancel()
        generation++
        _state.update {
            it.copy(
                selectedPanoramaId = scene.id, selectedBuildingId = 0, selectedPkg = 0, floorLevel = null,
                floors = null, sameFloorOpen = false, indoorLoading = false, indoorError = null, selectedRoomId = 0, roomName = null,
                roomLevel = null, roomKey = null, category = null, pointGroup = null, notice = null,
                selectedWing = null, indoorRoute = null, indoorRoutePkg = 0, tapCandidates = emptyList(),
                selectedPointId = 0, searchOpen = false,
            )
        }
    }

    fun clearPanoramaSelection() {
        if (_state.value.selectedPanoramaId.isEmpty()) return
        _state.update { it.copy(selectedPanoramaId = "") }
    }

    fun openSearch(initial: String? = null) {
        _state.update { it.copy(searchOpen = true, notice = null, tapCandidates = emptyList(), navPick = null) }
        if (initial != null) setQuery(initial)
    }

    /** P4.13.2 记录最近搜索（仅本机、去重、最多 8 条）；空词忽略。 */
    fun recordSearch(raw: String) {
        val next = MapSearchHistory(_state.value.searchHistory).add(raw)
        if (next.entries == _state.value.searchHistory) return
        _state.update { it.copy(searchHistory = next.entries) }
        searchHistoryStore.save(next)
    }

    fun clearSearchHistory() {
        searchHistoryStore.clear()
        _state.update { it.copy(searchHistory = emptyList()) }
    }

    fun applyHistoryQuery(raw: String) {
        val q = MapSearchHistory.sanitize(raw) ?: return
        mapPerfLog(getApplication(), "historyReuse qlen=${q.length}")
        setQuery(q)
    }

    fun removeHistoryQuery(raw: String) {
        val next = MapSearchHistory(_state.value.searchHistory.filter { it != raw })
        _state.update { it.copy(searchHistory = next.entries) }
        searchHistoryStore.save(next)
    }

    fun closeSearch() {
        _state.update { it.copy(searchOpen = false) }
    }

    fun setQuery(text: String) {
        searchJob?.cancel()
        val resolver = bundle?.resolver
        val pending = text.isNotBlank() && resolver != null
        _state.update { it.copy(query = text, searchPending = pending, searchResults = PlaceSearchResult()) }
        if (!pending) return
        searchJob = viewModelScope.launch {
            delay(90)
            val t0 = android.os.SystemClock.elapsedRealtime()
            val results = withContext(Dispatchers.Default) { resolver.search(text, mapSearchLimit + 1) }
            val ms = android.os.SystemClock.elapsedRealtime() - t0
            _state.update { if (it.query == text) it.copy(searchResults = results, searchPending = false) else it }
            mapPerfLog(getApplication(), "searchMs=$ms qlen=${text.length} results=${results.total}")
        }
    }

    fun chooseHit(hit: PlaceHit) {
        if (!_state.value.navNavigating && _state.value.navPanelOpen) {
            clearNavRoute()
            setNavPanel(false)
        }
        recordSearch(_state.value.query)
        _state.update { it.copy(searchOpen = false, notice = null, category = null, pointGroup = null) }
        when (hit) {
            is PlaceHit.BuildingHit -> selectBuildingFor(hit.building, false)
            is PlaceHit.RoomHit -> selectBuildingFor(hit.building, true, hit.level, hit.roomName, hit.roomKey)
            is PlaceHit.OutdoorHit -> selectBuilding(hit.building.id)
            is PlaceHit.PointHit -> selectPoint(hit.point.id)
        }
    }

    /** 室外点选：多个合理楼栋 → 候选列表（不自动选中任何一栋）。 */
    fun showBuildingCandidates(buildings: List<OutdoorBuilding>) {
        val manifest = _state.value.manifest
        val list = buildings.take(MAX_TAP_CANDIDATES).map { b ->
            MapTapCandidate(
                kind = TapCandidateKind.BUILDING,
                key = "b:${b.id}",
                buildingId = b.id,
                buildingPkg = b.pkg,
                zoneName = manifest?.zoneName(b.zone).orEmpty(),
                buildingName = b.name.ifBlank { b.rawName }.ifBlank { "未命名建筑" },
            )
        }
        _state.update { it.copy(tapCandidates = list, notice = null) }
    }

    /** 室内房间点选重叠/小房间触点相邻 → 候选列表（不自动选中任何一间）。 */
    fun showRoomCandidates(rooms: List<IndoorRoom>) {
        val s = _state.value
        val floor = s.floor ?: return
        val info = s.manifest?.buildingById?.get(s.selectedPkg) ?: return
        val zoneName = s.manifest?.zoneName(info.zone).orEmpty()
        val list = rooms.take(MAX_TAP_CANDIDATES).map { room ->
            MapTapCandidate(
                kind = TapCandidateKind.ROOM,
                key = "r:${room.id}",
                buildingId = s.selectedBuildingId,
                buildingPkg = info.id,
                zoneName = zoneName,
                buildingName = info.name,
                floorLabel = floor.label,
                roomId = room.id,
                roomName = room.name,
                roomType = roomCategoryLabel(room.category),
            )
        }
        _state.update { it.copy(tapCandidates = list, notice = null) }
    }

    fun chooseTapCandidate(candidate: MapTapCandidate) {
        when (candidate.kind) {
            TapCandidateKind.BUILDING -> selectBuilding(candidate.buildingId)
            TapCandidateKind.ROOM -> selectRoom(candidate.roomId)
        }
    }

    fun dismissTapCandidates() {
        if (_state.value.tapCandidates.isEmpty()) return
        _state.update { it.copy(tapCandidates = emptyList()) }
    }

    fun dismissNotice() {
        _state.update { it.copy(notice = null) }
    }

    /** 显示一条可点击关闭的短提示（定位状态、定位按钮等使用；不弹大卡片）。 */
    fun showNotice(text: String) {
        if (text.isBlank()) return
        _state.update { it.copy(notice = text, tapCandidates = emptyList()) }
    }

    /** 点选官方公共点：复用顶部提示条展示名称/类型/位置/说明。 */
    fun showPointNotice(point: PublicPoint) {
        _state.update { it.copy(notice = point.noticeText()) }
    }
}
