package cn.nynu.campusdemo.feature.map

import kotlinx.coroutines.flow.update
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * P4.11.1 统一前台定位会话：权限/系统开关轮询、定位源订阅、指南针传感器、前台生命周期、过期检查与状态提示
 * 只在此处维护一份系统监听器；普通地图、动态导航（复用地图页）和现场校准工具共享同一会话，不重复注册 GPS。
 *
 * 仍然只使用前台原生 LocationManager/SensorManager，不注册后台服务、不申请后台定位权限、不保存历史轨迹。
 */
@androidx.compose.runtime.Stable
internal class MapLocationSession(
    context: Context,
    manifest: CampusMapManifest,
    outdoor: OutdoorMap,
) {
    val source = MapLocationSource(context)
    val projector = CampusLocationProjector(manifest.originLon, manifest.originLat)
    val coverage = CampusCoverage(outdoor.bounds)
    val tracker = MapLocationTracker()

    var permission by mutableStateOf(source.permissionLevel())
        private set
    var systemOn by mutableStateOf(source.isSystemEnabled())
        private set
    var sourceActive by mutableStateOf(false)
        private set
    /** 定位源重启序号（点“正在定位”重试、权限刚授予时递增）。 */
    var epoch by mutableIntStateOf(0)
        private set
    var snapshot by mutableStateOf(tracker.snapshot(System.currentTimeMillis()))
        internal set
    var follow by mutableStateOf(false)
        private set
    var resumed by mutableStateOf(true)
        private set
    var headingDeg by mutableFloatStateOf(Float.NaN)
        private set
    var headingReliable by mutableStateOf(false)
        private set

    /** 每一条原始 WGS84 回调（含将被过滤的差样本），仅给现场校准采样观察者使用；不上传、不持久化。 */
    var rawFixObserver: ((WgsFix) -> Unit)? = null

    private val headingFilter = MapHeadingFilter()
    private val declination = MapHeadingSensor.campusDeclination(manifest.originLon, manifest.originLat)
    private var lastNoticeStatus: MapLocationStatus = snapshot.status
    private var pendingNotice: String? = null
    private var pendingDismissNotice: Boolean = false

    private val headingSensor = MapHeadingSensor(context) { magnetic, reliable ->
        if (magnetic != null && reliable) {
            val trueHeading = headingToTrueNorth(magnetic, declination)
            val filtered = headingFilter.update(trueHeading)
            if (filtered != null) {
                headingDeg = filtered
                headingReliable = true
                tracker.setHeading(filtered, true)
            }
        } else {
            headingDeg = Float.NaN
            headingReliable = false
            tracker.setHeading(null, false)
        }
    }

    init {
        when (permission) {
            LocationPermissionLevel.FINE -> tracker.setPermission(LocationPermissionLevel.FINE, true)
            LocationPermissionLevel.COARSE -> tracker.setPermission(LocationPermissionLevel.COARSE, true)
            LocationPermissionLevel.NONE -> Unit
        }
        tracker.setSystemEnabled(systemOn)
    }

    fun setFollowing(on: Boolean) {
        if (follow == on) return
        follow = on
        tracker.setFollow(on)
        snapshot = tracker.snapshot(System.currentTimeMillis())
    }

    fun exitFollow() = setFollowing(false)

    fun refreshNow() {
        snapshot = tracker.snapshot(System.currentTimeMillis())
    }

    fun onLifecycleResumed(resumedNow: Boolean) {
        resumed = resumedNow
        if (!resumedNow) {
            source.stop()
            headingSensor.stop()
            sourceActive = false
        }
    }

    fun release() {
        source.stop()
        headingSensor.stop()
        sourceActive = false
    }

    internal suspend fun pollLoop() {
        if (!resumed) return
        kotlinx.coroutines.coroutineScope {
            while (isActive) {
                delay(1000)
                val permNow = source.permissionLevel()
                if (permNow != permission) {
                    permission = permNow
                    tracker.setPermission(permNow, true)
                    if (permNow != LocationPermissionLevel.FINE) {
                        setFollowing(false)
                        headingSensor.stop()
                    }
                }
                val sysNow = source.isSystemEnabled()
                if (sysNow != systemOn) {
                    systemOn = sysNow
                    tracker.setSystemEnabled(sysNow)
                    if (!sysNow) setFollowing(false)
                }
                snapshot = tracker.onTick(System.currentTimeMillis(), coverage)
            }
        }
    }

    internal fun runSource(floorActive: Boolean) {
        if (!resumed || floorActive || permission != LocationPermissionLevel.FINE || !systemOn) {
            source.stop()
            headingSensor.stop()
            sourceActive = false
            tracker.setSourceAvailable(true)
            snapshot = tracker.snapshot(System.currentTimeMillis())
            return
        }
        val ok = source.start(
            onFix = { fix ->
                rawFixObserver?.invoke(fix)
                snapshot = tracker.onFix(fix, System.currentTimeMillis(), projector, coverage)
            },
            onProviderStateChanged = {
                val sys = source.isSystemEnabled()
                systemOn = sys
                tracker.setSystemEnabled(sys)
                snapshot = tracker.snapshot(System.currentTimeMillis())
            },
        )
        sourceActive = ok
        tracker.setSourceAvailable(ok)
        if (ok) headingSensor.start() else headingSensor.stop()
        snapshot = tracker.snapshot(System.currentTimeMillis())
    }

    /** 状态切换时的短提示（与原地图页逻辑一致）：恢复后自动收起旧提示，故障状态给出原因并退出跟随。 */
    internal fun consumeStatusNotice(): Pair<String?, Boolean> {
        val st = snapshot.status
        if (st == lastNoticeStatus) return pendingNotice to pendingDismissNotice
        val prev = lastNoticeStatus
        lastNoticeStatus = st
        pendingNotice = null
        pendingDismissNotice = false
        if (st == MapLocationStatus.ACTIVE || st == MapLocationStatus.LOW_ACCURACY) {
            if (prev == MapLocationStatus.OUT_OF_CAMPUS || prev == MapLocationStatus.SIGNAL_LOST ||
                prev == MapLocationStatus.SYSTEM_DISABLED || prev == MapLocationStatus.UNAVAILABLE ||
                prev == MapLocationStatus.DENIED || prev == MapLocationStatus.COARSE_ONLY
            ) pendingDismissNotice = true
        }
        when (st) {
            MapLocationStatus.OUT_OF_CAMPUS -> { setFollowing(false); pendingNotice = "当前位置不在校园地图范围内" }
            MapLocationStatus.SYSTEM_DISABLED -> { setFollowing(false); pendingNotice = "系统定位已关闭，请先在系统设置中开启定位" }
            MapLocationStatus.COARSE_ONLY -> pendingNotice = "当前仅允许大致位置，无法显示精确蓝点；精确位置请在系统设置中开启"
            MapLocationStatus.DENIED -> pendingNotice = "未授权定位，仍可正常浏览地图和搜索地点"
            MapLocationStatus.SIGNAL_LOST -> pendingNotice = "定位信号暂时丢失，正在等待恢复"
            MapLocationStatus.UNAVAILABLE -> pendingNotice = "定位暂时不可用，请稍后重试"
            else -> Unit
        }
        return pendingNotice to pendingDismissNotice
    }

    /** 权限申请返回：更新权限/系统状态，精确权限时重置定位源并请求居中（不修改其它页面状态）。 */
    fun onPermissionResult(view: MapCameraViewState, zone: String, restoreAllZone: () -> Unit) {
        val level = source.permissionLevel()
        val sysOn = source.isSystemEnabled()
        permission = level
        systemOn = sysOn
        tracker.setPermission(level, true)
        tracker.setSystemEnabled(sysOn)
        if (level == LocationPermissionLevel.FINE) {
            view.locationInteracted = true
            view.pendingCenterOnUser = true
            // 用户点定位按钮并授权：把地图从其它分区拉回“全校”再居中到当前位置（仅此一次，不随定位更新反复切区）
            if (zone != "all") {
                restoreAllZone()
                view.zoneResetForLocation = true
            }
            epoch++
        }
        snapshot = tracker.snapshot(System.currentTimeMillis())
    }

    /**
     * 点击定位按钮：未授权→请求权限；仅大致/系统关闭→提示；否则按当前快照状态定位、重试或切跟随。
     * 与原 P1.5 行为一致：用户位于当前分区之外时先回“全校”，再平滑移到用户步行视野。
     */
    fun onLocateClick(
        view: MapCameraViewState,
        state: CampusMapUiState,
        showNotice: (String) -> Unit,
        requestPermission: () -> Unit,
        restoreAllZone: () -> Unit,
    ) {
        when {
            permission == LocationPermissionLevel.NONE -> requestPermission()
            permission == LocationPermissionLevel.COARSE ->
                showNotice("当前仅允许大致位置，无法显示精确蓝点；精确位置请在系统设置中开启")
            !systemOn -> showNotice("系统定位已关闭，请先在系统设置中开启定位")
            else -> {
                val now = System.currentTimeMillis()
                val snap = tracker.onTick(now, coverage)
                snapshot = snap
                when (snap.status) {
                    MapLocationStatus.OUT_OF_CAMPUS -> {
                        setFollowing(false)
                        showNotice("当前位置不在校园地图范围内")
                    }
                    MapLocationStatus.LOCATING, MapLocationStatus.SIGNAL_LOST, MapLocationStatus.UNAVAILABLE -> {
                        view.locationInteracted = true
                        view.pendingCenterOnUser = true
                        if (snap.status != MapLocationStatus.LOCATING || !sourceActive) epoch++
                        showNotice("正在定位，请稍候")
                    }
                    MapLocationStatus.ACTIVE, MapLocationStatus.LOW_ACCURACY -> {
                        if (state.zone != "all") {
                            view.lastZoneForFollow = "all"
                            view.zoneResetForLocation = true
                            restoreAllZone()
                        }
                        view.pendingCenterOnUser = true
                        if (!view.locationInteracted) {
                            view.locationInteracted = true
                            setFollowing(false)
                        } else {
                            setFollowing(true)
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
}

/** 地图页定位生命周期绑定：前台/后台切换、权限与系统开关轮询、定位源/传感器启停、状态提示。 */
@Composable
internal fun MapLocationEffects(
    session: MapLocationSession,
    floorActive: Boolean,
    showNotice: (String) -> Unit,
    dismissNotice: () -> Unit,
) {
    val owner: LifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(owner, session) {
        session.onLifecycleResumed(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> session.onLifecycleResumed(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> session.onLifecycleResumed(false)
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            session.release()
        }
    }
    LaunchedEffect(session, session.resumed, session.permission, session.systemOn) {
        session.pollLoop()
    }
    LaunchedEffect(session, session.resumed, session.permission, session.systemOn, floorActive, session.epoch) {
        session.runSource(floorActive)
    }
    LaunchedEffect(session, session.snapshot.status) {
        val (text, dismiss) = session.consumeStatusNotice()
        if (dismiss) dismissNotice()
        if (text != null) showNotice(text)
    }
}

internal fun CampusMapViewModel.showLocationNotice(text: String) {
    _state.update { it.copy(locationNotice = text) }
}


internal fun CampusMapViewModel.dismissLocationNotice() {
    _state.update { if (it.locationNotice != null) it.copy(locationNotice = null) else it }
}

