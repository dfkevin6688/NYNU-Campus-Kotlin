package cn.nynu.campusdemo.feature.map

import kotlin.math.hypot

/** 偏航重算后写入状态的起点信息（动态导航从当前位置继续规划）。 */
internal data class NavStartInfo(val x: Float, val y: Float, val label: String)

/**
 * 共享端点规划结果：路线、候选列表（距离/选中项）、入口状态与目标信息一次计算完成，
 * 首次规划、端点变更和偏航重算共用同一份映射，避免候选与路线来自不同起点。
 */
internal data class NavEndpointPlan(
    val route: NavRoute,
    val candidates: List<NavEndpointCandidateInfo>,
    val confirmedEntrance: Boolean,
    val targetInfo: MapBuildingInfo?,
    val entrance: MapBuildingEntrance?,
)

internal fun resolveConfirmedNavEntrance(
    state: CampusMapUiState, targetInfo: MapBuildingInfo?,
): MapBuildingEntrance? = state.entrances.confirmed.firstOrNull {
    it.buildingId == targetInfo?.id && it.usableAsDailyEndpoint
}

/**
 * 共享规划及候选映射：楼栋终点保留多条附近道路候选，未确认入口时默认最近道路基线，
 * 已确认入口优先；普通点位/失败路线不产生候选。不得在此修改道路连通性或入口证据。
 */
internal fun computeNavEndpointPlan(
    router: NavRouter,
    state: CampusMapUiState,
    startX: Float, startY: Float, endX: Float, endY: Float,
    endBuildingPkg: Int = state.navEndBuildingPkg,
): NavEndpointPlan {
    val targetInfo = if (endBuildingPkg != 0) state.manifest?.buildingById?.get(endBuildingPkg) else null
    val entrance = if (endBuildingPkg != 0) resolveConfirmedNavEntrance(state, targetInfo) else null
    val route: NavRoute
    var confirmed = false
    var rows: List<NavEndpointCandidateInfo> = emptyList()
    if (endBuildingPkg != 0) {
        val plan = router.buildingRoutePlan(
            startX, startY, endX, endY, conservative = true, maxSnapM = 120f,
            confirmedEntranceX = entrance?.x, confirmedEntranceY = entrance?.y,
        )
        route = plan.route
        confirmed = plan.confirmedEntrance && plan.route.ok
        if (plan.route.ok) {
            rows = plan.candidates.mapIndexed { idx, c ->
                NavEndpointCandidateInfo(
                    roadId = c.roadId, roadName = c.roadName, highway = c.highway,
                    distanceM = c.distanceToDestinationM, routeLengthM = c.reachableLengthM,
                    deadEnd = c.deadEnd, selected = idx == plan.chosenIndex,
                )
            }
        }
    } else {
        route = router.route(startX, startY, endX, endY, conservative = true, maxSnapM = 120f)
    }
    return NavEndpointPlan(route, rows, confirmed, targetInfo, entrance)
}

private fun navFailureNotice(route: NavRoute): String? = when (route.status) {
    NavRouteStatus.TOO_FAR_FROM_ROAD -> NavUnreachableReason.TOO_FAR.label
    NavRouteStatus.UNREACHABLE -> NavUnreachableReason.NOT_CONNECTED.label
    else -> null
}

/**
 * 将共享规划结果一次性写入状态：新路线、起点信息（可选）、候选距离/选中项、入口状态、
 * 连续路线与进度在同一 copy 中完成，避免面板读到新旧混合数据。
 */
internal fun CampusMapUiState.withAppliedNavPlan(
    plan: NavEndpointPlan,
    continuous: ContinuousRoute,
    notice: String?,
    progress: NavProgress?,
    startInfo: NavStartInfo? = null,
    stagedPlan: StagedNavPlan? = this.navStaged,
    stage: StagedNavStage = this.navStage,
    stageNotice: String? = this.navStageNotice,
    stagePrompt: Boolean = this.navStagePrompt,
    promptDistanceM: Float? = this.navPromptDistanceM,
    navigating: Boolean = this.navNavigating,
    arrived: Boolean = this.navArrived,
): CampusMapUiState = copy(
    navRoute = plan.route,
    navEndCandidates = plan.candidates,
    navEndConfirmedEntrance = plan.confirmedEntrance,
    navContinuous = continuous,
    navNotice = notice,
    navProgress = progress,
    navStartX = startInfo?.x ?: navStartX,
    navStartY = startInfo?.y ?: navStartY,
    navStartLabel = startInfo?.label ?: navStartLabel,
    navStaged = stagedPlan,
    navStage = stage,
    navStageNotice = stageNotice,
    navStagePrompt = stagePrompt,
    navPromptDistanceM = promptDistanceM,
    navNavigating = navigating,
    navArrived = arrived,
)

/** 清除路线关联的全部派生状态（保留面板开关等与路线无关的界面状态）。 */
internal fun CampusMapUiState.clearedNavRoute(): CampusMapUiState = copy(
    navRoute = null, navPick = null, navStartX = null, navStartY = null, navStartLabel = "",
    navEndX = null, navEndY = null, navEndLabel = "", navEndUnverified = false, navNotice = null,
    navEndCandidates = emptyList(), navEndConfirmedEntrance = false,
    navNavigating = false, navProgress = null, navArrived = false, navContinuous = null,
    navTargetRoomLabel = "", navTargetRoomKey = "", navEndBuildingPkg = 0,
    navStaged = null, navStage = StagedNavStage.IDLE, navStagePrompt = false,
    navStageNotice = null, navPromptDistanceM = null,
)

/** 交换起终点时先清空与旧终点绑定的候选/入口/导航状态，避免旧候选混入新路线。 */
internal fun CampusMapUiState.swappedNavEndpoints(): CampusMapUiState = copy(
    navStartX = navEndX, navStartY = navEndY, navStartLabel = navEndLabel,
    navEndX = navStartX, navEndY = navStartY, navEndLabel = navStartLabel,
    navEndUnverified = navStartLabel != "当前位置" && navStartLabel != "地图选点",
    navEndBuildingPkg = 0, navTargetRoomLabel = "", navTargetRoomKey = "",
    navEndCandidates = emptyList(), navEndConfirmedEntrance = false,
    navNavigating = false, navProgress = null, navArrived = false, navNotice = null,
)

internal data class NavRecomputeResult(val state: CampusMapUiState, val trackerRoute: NavRoute?)

/**
 * 完整端点重算（面板端点变化、搜索结果/地图选点、交换等）：路线、候选、入口状态与阶段
 * 全部来自同一次规划；缺路网/缺端点/失败路线时清空派生状态，不保留旧候选。
 */
internal fun computeNavRecompute(state: CampusMapUiState, router: NavRouter?): NavRecomputeResult {
    val sx = state.navStartX; val sy = state.navStartY
    val ex = state.navEndX; val ey = state.navEndY
    if (router == null) {
        val cleared = state.copy(
            navRoute = null, navEndCandidates = emptyList(), navEndConfirmedEntrance = false,
            navContinuous = null, navStaged = null, navStage = StagedNavStage.IDLE,
            navStagePrompt = false, navStageNotice = null, navPromptDistanceM = null,
            navProgress = null, navArrived = false, navNavigating = false,
            navNotice = NavUnreachableReason.NO_NETWORK.label,
        )
        return NavRecomputeResult(cleared, null)
    }
    if (sx == null || sy == null || ex == null || ey == null) {
        val cleared = state.copy(
            navRoute = null, navEndCandidates = emptyList(), navEndConfirmedEntrance = false,
            navContinuous = null, navStaged = null, navStage = StagedNavStage.IDLE,
            navStagePrompt = false, navStageNotice = null, navPromptDistanceM = null,
            navProgress = null, navArrived = false, navNavigating = false, navNotice = null,
        )
        return NavRecomputeResult(cleared, null)
    }
    val plan = computeNavEndpointPlan(router, state, sx, sy, ex, ey)
    val r = plan.route
    val continuous = ContinuousRoutePlanner.build(
        r, plan.entrance, state.indoorRoute, state.navTargetRoomLabel,
    )
    // P4.12 逐段导航计划：仅当入口现场确认且室内路线与入口楼层一致时 ready；路线重算后阶段回到未开始
    val staged = if (r.ok) StagedNavigationPlanner.buildPlan(
        plan.targetInfo, plan.entrance, state.indoorRoute, state.navTargetRoomLabel, state.navTargetRoomKey,
    ) else null
    val prev = state.navStaged
    val targetChanged = prev != null && staged != null && (
        prev.buildingId != staged.buildingId || prev.targetRoomKey != staged.targetRoomKey ||
            prev.targetRoomLabel != staged.targetRoomLabel || prev.ready != staged.ready
        )
    val updated = state.withAppliedNavPlan(
        plan = plan,
        continuous = continuous,
        notice = navFailureNotice(r),
        progress = null,
        stagedPlan = staged,
        stage = StagedNavStage.IDLE,
        stagePrompt = false,
        promptDistanceM = null,
        stageNotice = if (targetChanged) "目标或入口条件已变更，已重新规划；开始导航后请重新确认各阶段" else null,
        navigating = false,
        arrived = false,
    )
    return NavRecomputeResult(updated, if (r.ok) r else null)
}

internal data class NavOffRouteResult(
    val state: CampusMapUiState,
    val tracker: NavProgressTracker?,
    val route: NavRoute?,
    val progress: NavProgress?,
    val attempted: Boolean,
    val succeeded: Boolean,
)

private fun CampusMapUiState.withOffRouteFailure(
    notice: String, fallbackProgress: NavProgress, fallbackPrompt: Boolean, fallbackDistEntrance: Float?,
): CampusMapUiState = copy(
    navProgress = fallbackProgress,
    navStagePrompt = fallbackPrompt,
    navPromptDistanceM = fallbackDistEntrance,
    navNotice = notice,
)

/**
 * 偏航重算：与首次规划共用 [computeNavEndpointPlan] 与 [withAppliedNavPlan]，在单次状态更新中
 * 写入新路线、对应起点（当前位置）、候选距离/选中项、入口状态、连续路线与进度；保持用户的
 * 终点目标与正在进行的逐段阶段，不调用会退出导航/重置阶段的完整初始化流程。
 * 失败时整体保留旧路线与旧候选，仅更新进度并明确标记重算失败。
 */
internal fun computeOffRouteReplan(
    state: CampusMapUiState,
    router: NavRouter?,
    localX: Float, localY: Float, accuracyM: Float, headingDeg: Float?, nowMs: Long,
    fallbackProgress: NavProgress,
    fallbackPrompt: Boolean,
    fallbackDistEntrance: Float?,
): NavOffRouteResult {
    val ex = state.navEndX
    val ey = state.navEndY
    if (router == null || ex == null || ey == null) {
        val notice = "偏航后重算失败：离线路网或终点不可用，仍显示原路线"
        return NavOffRouteResult(
            state.withOffRouteFailure(notice, fallbackProgress, fallbackPrompt, fallbackDistEntrance),
            null, null, fallbackProgress, attempted = true, succeeded = false,
        )
    }
    val plan = computeNavEndpointPlan(router, state, localX, localY, ex, ey)
    val r = plan.route
    if (!r.ok) {
        val reason = r.reason?.label ?: "暂无可达路线"
        val notice = "偏航后重算失败：$reason，仍显示原路线"
        return NavOffRouteResult(
            state.withOffRouteFailure(notice, fallbackProgress, fallbackPrompt, fallbackDistEntrance),
            null, null, fallbackProgress, attempted = true, succeeded = false,
        )
    }
    val tracker = NavProgressTracker(r.points)
    val np = tracker.update(localX, localY, accuracyM, headingDeg, nowMs)
    val continuous = ContinuousRoutePlanner.build(
        r, plan.entrance, state.indoorRoute, state.navTargetRoomLabel,
    )
    val distEntrance = plan.entrance?.let { hypot(it.x - localX, it.y - localY) }
    val newPrompt = StagedNavigationPlanner.shouldPromptEntrance(
        state.navStage, state.navStaged, distEntrance, accuracyM, np.remainingM,
    )
    val updated = state.withAppliedNavPlan(
        plan = plan,
        continuous = continuous,
        notice = "已偏离路线，已重新规划；路线为离线试验数据",
        progress = np,
        startInfo = NavStartInfo(localX, localY, "当前位置"),
        stagedPlan = state.navStaged,
        stage = state.navStage,
        stageNotice = state.navStageNotice,
        stagePrompt = newPrompt,
        promptDistanceM = distEntrance,
        navigating = true,
        arrived = false,
    )
    return NavOffRouteResult(updated, tracker, r, np, attempted = true, succeeded = true)
}
