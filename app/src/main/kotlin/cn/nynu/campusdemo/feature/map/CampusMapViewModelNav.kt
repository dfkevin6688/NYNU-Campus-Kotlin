package cn.nynu.campusdemo.feature.map

import android.app.Application
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * P4.5.4 地图 ViewModel 拆分：导航路线/动态导航/室内路线状态与操作从基础地图 ViewModel 独立出来，
 * 仍通过同一 StateFlow 更新状态（避免多处状态源竞争）；基础地图、选楼、搜索、全景逻辑留在 CampusMapViewModel.kt。
 */
    // ================================ P4 离线步行路线（Debug 原型） ================================

    /** 地图页上报当前定位（地面局部米制）；仅用于路线起点与动态导航原型，不保存历史轨迹。 */
internal fun CampusMapViewModel.onLocationForNavigation(localX: Float?, localY: Float?, accuracyM: Float?, headingDeg: Float?, visible: Boolean) {
        if (localX == null || localY == null || !visible || !localX.isFinite() || !localY.isFinite()) {
            lastLocationLocal = null
            return
        }
        lastLocationLocal = floatArrayOf(localX, localY, accuracyM ?: 25f, headingDeg ?: Float.NaN)
        val s = _state.value
        if (!s.navNavigating || s.navRoute?.ok != true) return
        stepNavigation(android.os.SystemClock.elapsedRealtime())
    }

internal fun CampusMapViewModel.redirectFromNotice() {
        _state.update { it.copy(navNotice = null) }
    }

    /** 动态导航中：解除手势暂停的相机跟随，重新回到当前位置。 */
internal fun CampusMapViewModel.recenterNavigation() {
        _state.update { it.copy(navRecenterTick = it.navRecenterTick + 1, navNotice = null) }
    }

internal fun CampusMapViewModel.setNavPanel(open: Boolean) {
        if (_state.value.navPanelOpen == open) return
        _state.update { it.copy(navPanelOpen = open) }
        if (!open) _state.update { it.copy(navPick = null) }
    }

    /** 搜索结果“到这里”：楼栋/房间只规划到楼栋附近公共道路（入口未核实），点位按点位坐标。 */
internal fun CampusMapViewModel.setNavEndForHit(hit: PlaceHit) {
        if (!_state.value.navPrototypeEnabled) return
        recordSearch(_state.value.query)
        if (_state.value.indoor) backToBuilding()
        clearSelection()
        _state.update { it.copy(pointGroup = null, category = null) }
        _state.update { it.copy(navStage = StagedNavStage.IDLE, navStagePrompt = false, navStageNotice = null) }
        when (hit) {
            is PlaceHit.BuildingHit -> {
                _state.update { it.copy(navTargetRoomLabel = "", navTargetRoomKey = "") }
                setNavEndForBuildingInfo(hit.building, hit.building.name)
            }
            is PlaceHit.RoomHit -> {
                _state.update {
                    it.copy(
                        navTargetRoomLabel = "${hit.building.name} ${hit.roomName}".trim(),
                        navTargetRoomKey = hit.roomKey,
                    )
                }
                setNavEndForBuildingInfo(hit.building, "${hit.building.name} ${hit.roomName}".trim())
            }
            is PlaceHit.OutdoorHit -> setNavEndForBuilding(hit.building, hit.building.name.ifBlank { hit.building.rawName })
            is PlaceHit.PointHit -> setNavEndForPoint(hit.point)
        }
        _state.update { it.copy(searchOpen = false, navPanelOpen = true) }
    }

internal fun CampusMapViewModel.setNavEndForBuildingInfo(info: MapBuildingInfo, label: String) {
        val confirmed = _state.value.entrances.confirmed.firstOrNull {
            it.buildingId == info.id && it.usableAsDailyEndpoint
        }
        _state.update {
            it.copy(
                navEndX = confirmed?.x ?: info.centerX, navEndY = confirmed?.y ?: info.centerY,
                navEndLabel = label.ifBlank { info.name },
                navEndUnverified = confirmed == null, navEndBuildingPkg = info.id, navPick = null, navNotice = null,
                searchOpen = false, navPanelOpen = true,
            )
        }
        if (_state.value.navStartX == null) {
            val loc = lastLocationLocal
            if (loc != null) _state.update {
                it.copy(navStartX = loc[0], navStartY = loc[1], navStartLabel = "当前位置")
            }
        }
        recomputeNavRoute()
    }

internal fun CampusMapViewModel.setNavPick(target: NavPickTarget?) {
        if (!_state.value.navPrototypeEnabled && target != null) return
        _state.update { it.copy(navPick = target, navNotice = null) }
    }

internal fun CampusMapViewModel.dismissNavNotice() {
        if (_state.value.navNotice != null) _state.update { it.copy(navNotice = null) }
    }

internal fun CampusMapViewModel.clearNavRoute() {
        navTracker = null
        _state.update { it.clearedNavRoute() }
    }

    /** 当前位置设为路线起点（需要已获得有效精确位置；不伪造位置）。 */
internal fun CampusMapViewModel.useCurrentLocationAsNavStart() {
        val loc = lastLocationLocal
        if (loc == null) {
            _state.update { it.copy(navNotice = "当前没有可用定位，可在地图上选择起点") }
            return
        }
        _state.update {
            it.copy(
                navStartX = loc[0], navStartY = loc[1], navStartLabel = "当前位置", navPick = null, navNotice = null,
            )
        }
        recomputeNavRoute()
    }

    /** 建筑卡片“到这里”：只规划到附近可通行公共道路，并提示建筑入口尚未核实现场。 */
internal fun CampusMapViewModel.setNavEndForBuilding(building: OutdoorBuilding, displayName: String) {
        if (!_state.value.navPrototypeEnabled) return
        val b = building.shape.bounds
        val pkgId = building.pkg.takeIf { it > 0 } ?: _state.value.selectedInfo?.id ?: 0
        val confirmed = _state.value.entrances.confirmed.firstOrNull {
            it.buildingId == pkgId && it.usableAsDailyEndpoint
        }
        _state.update {
            it.copy(
                navEndX = confirmed?.x ?: b.centerX, navEndY = confirmed?.y ?: b.centerY,
                navEndLabel = displayName.ifBlank { "楼栋" },
                navEndUnverified = confirmed == null, navEndBuildingPkg = pkgId, navPick = null, navNotice = null,
                navTargetRoomLabel = "", navTargetRoomKey = "",
            )
        }
        if (_state.value.navStartX == null) {
            val loc = lastLocationLocal
            if (loc != null) _state.update {
                it.copy(navStartX = loc[0], navStartY = loc[1], navStartLabel = "当前位置")
            }
        }
        recomputeNavRoute()
    }

internal fun CampusMapViewModel.setNavEndForPoint(point: PublicPoint) {
        if (!_state.value.navPrototypeEnabled) return
        _state.update {
            it.copy(navEndX = point.x, navEndY = point.y, navEndLabel = point.name, navEndUnverified = false, navPick = null, navNotice = null,
                navEndBuildingPkg = 0, navTargetRoomLabel = "", navTargetRoomKey = "")
        }
        if (_state.value.navStartX == null) {
            val loc = lastLocationLocal
            if (loc != null) _state.update { it.copy(navStartX = loc[0], navStartY = loc[1], navStartLabel = "当前位置") }
        }
        recomputeNavRoute()
    }

    /** 地图选点（地面局部米制）：吸附到最近可通行道路；过远不硬吸。 */
internal fun CampusMapViewModel.pickNavAtLocal(x: Float, y: Float) {
        val target = _state.value.navPick ?: return
        val router = navRouter
        if (router == null) {
            _state.update { it.copy(navPick = null, navNotice = "离线路网数据不可用") }
            return
        }
        val snap = router.snapToNetwork(x, y, 80f)
        if (snap == null) {
            _state.update { it.copy(navPick = null, navNotice = NavUnreachableReason.TOO_FAR.label) }
            return
        }
        _state.update {
            when (target) {
                NavPickTarget.START -> it.copy(
                    navStartX = snap.x, navStartY = snap.y, navStartLabel = "地图选点", navPick = null, navNotice = null,
                )
                NavPickTarget.END -> it.copy(
                    navEndX = snap.x, navEndY = snap.y, navEndLabel = "地图选点", navEndUnverified = false,
                    navPick = null, navNotice = null, navEndBuildingPkg = 0,
                    navTargetRoomLabel = "", navTargetRoomKey = "",
                )
            }
        }
        recomputeNavRoute()
    }

internal fun CampusMapViewModel.swapNavEndpoints() {
        val s = _state.value
        if (s.navStartX == null || s.navEndX == null) return
        _state.update { it.swappedNavEndpoints() }
        navTracker = null
        recomputeNavRoute()
    }

internal fun CampusMapViewModel.recomputeNavRoute() {
        // 完整重算走共享规划/映射：路线、候选、入口状态与阶段一次性写入，失败/缺端点/无路网时清空旧候选。
        val result = computeNavRecompute(_state.value, navRouter)
        navTracker = result.trackerRoute?.let { NavProgressTracker(it.points) }
        _state.value = result.state
    }

    /** 开始动态导航原型（需要路线与有效精确位置；模拟位置仅用于验证逻辑）。 */
internal fun CampusMapViewModel.startLiveNavigation() {
        val s = _state.value
        val route = s.navRoute ?: return
        if (!route.ok) return
        val loc = lastLocationLocal
        if (loc == null) {
            _state.update { it.copy(navNotice = "需要实时定位才能开始动态导航") }
            return
        }
        if (s.floorLevel != null) backToBuilding()
        navTracker = NavProgressTracker(route.points)
        navTracker?.reset()
        lastRerouteMs = 0L
        val plan = _state.value.navStaged
        val initStage = StagedNavigationPlanner.initialStage(true, plan)
        _state.update {
            it.copy(
                navNavigating = true, navArrived = false, navPick = null, navNotice = null, navProgress = null,
                navStage = initStage, navStagePrompt = false, navStageNotice = null, navPromptDistanceM = null,
            )
        }
        stepNavigation(android.os.SystemClock.elapsedRealtime())
    }

internal fun CampusMapViewModel.stepNavigation(nowMs: Long) {
        val s = _state.value
        val tracker = navTracker ?: return
        val loc = lastLocationLocal ?: return
        val route = s.navRoute ?: return
        val heading = loc.getOrNull(3)?.takeIf { it.isFinite() }
        val p = tracker.update(loc[0], loc[1], loc[2], heading, nowMs)
        val stagePlan = s.navStaged
        val entrance = stagePlan?.entrance
        val distEntrance = if (entrance != null) kotlin.math.hypot(entrance.x - loc[0], entrance.y - loc[1]) else null
        val prompt = StagedNavigationPlanner.shouldPromptEntrance(
            s.navStage, stagePlan, distEntrance, loc[2], p.remainingM,
        )
        if (!s.navArrived && p.arrived) {
            _state.update {
                it.copy(
                    navProgress = p, navArrived = true, navNotice = "已到达目的地附近，可结束导航",
                    navStagePrompt = prompt, navPromptDistanceM = distEntrance,
                )
            }
            return
        }
        // 偏航重规划：连续偏航时长 + 冷却双重抑制，避免 GPS 漂移时频繁重规划
        if (p.offRoute && !s.navArrived && p.offRouteDurationMs >= 900L && (lastRerouteMs == 0L || nowMs - lastRerouteMs > 5000L)) {
            lastRerouteMs = nowMs
            // 与首次规划共用规划/映射：单次状态更新同步新路线、起点(当前位置)、候选、入口状态、
            // 连续路线与进度；保持导航进行中、用户终点和当前逐段阶段；失败保留旧路线并提示。
            val result = computeOffRouteReplan(
                state = s, router = navRouter,
                localX = loc[0], localY = loc[1], accuracyM = loc[2], headingDeg = heading, nowMs = nowMs,
                fallbackProgress = p, fallbackPrompt = prompt, fallbackDistEntrance = distEntrance,
            )
            if (result.succeeded) {
                navTracker = result.tracker
            }
            _state.value = result.state
            return
        }
        _state.update {
            it.copy(navProgress = p, navStagePrompt = prompt, navPromptDistanceM = distEntrance)
        }
        if (route.status != NavRouteStatus.OK && route.status != NavRouteStatus.SAME_EDGE) return
    }

    /** 结束导航并恢复普通浏览：清除路线、进度、逐段阶段与起终点；若处于逐段室内引导则退回室外，不残留室内路线。 */
internal fun CampusMapViewModel.endLiveNavigation() {
        val s = _state.value
        val stagedIndoor = s.navStage == StagedNavStage.INDOOR_VERTICAL || s.navStage == StagedNavStage.INDOOR_ROOM ||
            s.navStage == StagedNavStage.DONE
        clearNavRoute()
        if (stagedIndoor && _state.value.floorLevel != null) backToBuilding()
    }

// ================================ P4.12 逐段导航手动确认 ================================

internal fun CampusMapViewModel.confirmEnteredBuilding() {
        val s = _state.value
        val plan = s.navStaged
        val t = StagedNavigationPlanner.confirmEntered(s.navStage, plan)
        if (!t.accepted) {
            _state.update { it.copy(navStageNotice = t.notice) }
            return
        }
        _state.update { it.copy(navStage = t.stage, navStagePrompt = false, navStageNotice = t.notice) }
        if (plan != null) openNavigationIndoor(plan.buildingId, t.focusFloor)
    }

internal fun CampusMapViewModel.confirmReachedFloor() {
        val s = _state.value
        val plan = s.navStaged
        val t = StagedNavigationPlanner.confirmReachedFloor(s.navStage, plan)
        if (!t.accepted) {
            _state.update { it.copy(navStageNotice = t.notice) }
            return
        }
        _state.update { it.copy(navStage = t.stage, navStageNotice = t.notice) }
        val lv = t.focusFloor ?: return
        val floors = _state.value.floors
        if (floors?.containsKey(lv) == true) {
            if (_state.value.indoorRoute?.levelPolyline(lv) != null) focusIndoorRouteLevel(lv)
            else _state.update { it.copy(floorLevel = lv, selectedRoomId = 0) }
        } else if (plan != null) {
            openNavigationIndoor(plan.buildingId, lv, plan.targetRoomKey.takeIf { it.isNotBlank() })
        }
    }

internal fun CampusMapViewModel.confirmArrivedRoom() {
        val s = _state.value
        val t = StagedNavigationPlanner.confirmArrivedRoom(s.navStage, s.navStaged)
        if (!t.accepted) {
            _state.update { it.copy(navStageNotice = t.notice) }
            return
        }
        _state.update { it.copy(navStage = t.stage, navStageNotice = t.notice, navArrived = true, navStagePrompt = false) }
    }

internal fun CampusMapViewModel.dismissStagedNotice() {
        if (_state.value.navStageNotice != null) _state.update { it.copy(navStageNotice = null) }
    }

    /** 室内路线试验：仅对已实现原型的楼栋与已加载楼层；无可靠连接返回不可达。 */
internal fun CampusMapViewModel.planIndoorRoute(fromKey: String, toKey: String, preference: IndoorVerticalPreference = IndoorVerticalPreference.ANY) {
        val s = _state.value
        val floors = s.floors ?: return
        val r = IndoorRouter.route(floors, fromKey, toKey, preference)
        _state.update { it.copy(indoorPreference = preference) }
        _state.update {
            it.copy(
                indoorRoute = r,
                floorLevel = r.startLevel ?: it.floorLevel,
                selectedRoomId = 0, indoorError = null,
            )
        }
    }

internal fun CampusMapViewModel.clearIndoorRoute() {
        if (_state.value.indoorRoute == null) return
        _state.update { it.copy(indoorRoute = null) }
    }

    /** 室内路线：自动切到路线中的下一楼层（按 visitedLevels 顺序循环）。 */
internal fun CampusMapViewModel.nextIndoorRouteLevel() {
        val s = _state.value
        val r = s.indoorRoute ?: return
        val levels = r.floorOrder
        if (levels.size <= 1) return
        val cur = s.floorLevel ?: return
        val idx = levels.indexOf(cur)
        focusIndoorRouteLevel(levels[(idx + 1) % levels.size])
    }

    /** 室内路线试验：切换到下一有路段的楼层并显示。 */
internal fun CampusMapViewModel.focusIndoorRouteLevel(level: Int) {
        val s = _state.value
        val r = s.indoorRoute ?: return
        if (s.floors?.containsKey(level) != true) return
        if (level !in r.visitedLevels) return
        _state.update { it.copy(floorLevel = level, selectedRoomId = 0) }
    }

