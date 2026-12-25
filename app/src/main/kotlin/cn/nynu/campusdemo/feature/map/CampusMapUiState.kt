package cn.nynu.campusdemo.feature.map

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
    /** 公共点位分类筛选（多选）；空集 = 全部。首次进入默认全部，之后记住上次选择。 */
    val publicPointFilters: Set<String> = emptySet(),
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
    /** 投稿批次定位的地图选点模式：只显示地图与选点层，确认后把局部米制坐标换算为 WGS84 返回。 */
    val locationPickMode: Boolean = false,
    val pickedX: Float? = null,
    val pickedY: Float? = null,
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
