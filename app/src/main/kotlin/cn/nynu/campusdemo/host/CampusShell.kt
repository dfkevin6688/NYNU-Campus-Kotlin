package cn.nynu.campusdemo

import cn.nynu.campusdemo.host.campusTimetableActions

import androidx.core.net.toUri

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import cn.nynu.campusdemo.feature.academic.Academic
import cn.nynu.campusdemo.feature.academic.AcademicScreen
import cn.nynu.campusdemo.feature.home.CampusDirectoryPage
import cn.nynu.campusdemo.feature.timetable.CampusState
import cn.nynu.campusdemo.feature.home.Climate
import cn.nynu.campusdemo.feature.home.Desktop
import cn.nynu.campusdemo.feature.academic.FitnessResult
import cn.nynu.campusdemo.designsystem.GlassNavigation
import cn.nynu.campusdemo.feature.home.HomePreferences
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.feature.home.NativeHome
import cn.nynu.campusdemo.common.NativeStats
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.feature.academic.SchoolGateway
import cn.nynu.campusdemo.feature.home.Tile
import cn.nynu.campusdemo.feature.timetable.TimetablePage
import cn.nynu.campusdemo.common.rememberResumedNow
import cn.nynu.campusdemo.feature.academic.fitnessCampusReadBlock
import cn.nynu.campusdemo.feature.map.openCampusMap
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.learning.rememberLocalLearningDashboard
import cn.nynu.campusdemo.widget.CampusShortcut

internal enum class Destination(val title: String, val path: String) {
    Home("首页", Glyph.home), Schedule("课表", Glyph.grid), Campus("校园", Glyph.book),
    Tasks("待办", Glyph.tasks), Me("我的", Glyph.user)
}

@Composable
internal fun CampusShell(state: CampusState, vm: CampusViewModel, gateway: SchoolGateway, dark: Boolean,
                         shortcut: CampusShortcut? = null, closeTimetable: (() -> Unit)? = null,
                         consume: () -> Unit = {}) {
    val context = LocalContext.current
    val prefs = remember { HomePreferences(context.applicationContext) }
    // Startup restore already read the saved scene/layout from DataStore before publishing state.
    val desktop by prefs.desktop.collectAsStateWithLifecycle(initialValue = vm.homeDesktop ?: Desktop())
    LaunchedEffect(desktop.scene) { CampusWidget.refreshSaved(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var target by rememberSaveable {
        mutableStateOf(if (closeTimetable != null) Destination.Schedule else
            Destination.entries.find { it.name == context.services().getString("launch", "") } ?: Destination.Home)
    }
    // Keep the directory viewport for this CampusShell/owner even while the in-shell
    // academic page replaces the tab content or the navigation bar switches tabs.
    val campusDirectoryScroll = rememberScrollState()
    var editing by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var showSchoolAccount by remember(state.session.owner) { mutableStateOf(false) }
    // Ask once, only after an actual login transition in this session; the choice is stored as
    // "stats" true/false so the later settings switch reflects it and the prompt does not repeat.
    var askStats by remember { mutableStateOf(false) }
    // CampusShell is first composed only after a session owner exists (i.e. after login), so
    // starting at false is what lets the first signed-in composition trigger the prompt.
    var wasSignedIn by remember { mutableStateOf(false) }
    LaunchedEffect(state.login) {
        val signedIn = state.login == LoginState.SignedIn
        if (signedIn && !wasSignedIn && context.services().getString("statsPrompted", null) == null) askStats = true
        wasSignedIn = signedIn
    }
    // Native telemetry: the legacy services.js uploader is not loaded by native pages.
    LaunchedEffect(state.login) {
        if (state.login == LoginState.SignedIn && context.services().getString("stats", null) == "true")
            NativeStats.record(context, "open", "app")
    }
    LaunchedEffect(state.login, target) {
        if (state.login == LoginState.SignedIn && context.services().getString("stats", null) == "true") {
            when (target) {
                Destination.Home -> NativeStats.record(context, "module", "home")
                Destination.Schedule -> NativeStats.record(context, "module", "grid")
                Destination.Tasks -> NativeStats.record(context, "module", "tasks")
                Destination.Me -> NativeStats.record(context, "module", "profile")
                else -> Unit
            }
        }
    }
    // Minute ticker only wakes while the shell is actually resumed; stopped (background) shells stay idle.
    val now = rememberResumedNow(alignToMinute = true)
    val color = MaterialTheme.colorScheme
    val backdrop = rememberGraphicsLayer()
    val view = LocalView.current
    var navAnimating by remember { mutableStateOf(false) }
    // Glass samples the page only when the blur/optics path is active (API 31+, accelerated).
    val canSampleBackdrop = android.os.Build.VERSION.SDK_INT >= 31 && view.isHardwareAccelerated
    LaunchedEffect(shortcut, state.page) {
        if (shortcut != null && state.page != null) vm.leave(gateway)
    }
    if (state.page != null) {
        val back = { vm.leave(gateway) }
        BackHandler(onBack = back)
        val owner = state.session.owner
        val identityRevision = remember(owner) { NativeExit.gate.revision }
        val fitnessReadBlock = {
            val live = vm.state.value
            if (live.page?.topic != Academic.Grades || live.session.owner != owner ||
                identityRevision != NativeExit.gate.revision || NativeExit.blocked(context)
            ) FitnessResult.Failure.Unavailable
            else fitnessCampusReadBlock(live.login, gateway.isSyncing)
        }
        CampusServiceEntrance {
            AcademicScreen(state.page, state.progress, back, vm::changeRoom, owner,
                fitnessReadBlock = fitnessReadBlock,
                refreshFitnessSchoolAccount = {
                    val block = fitnessReadBlock()
                    if (!vm.state.value.busy && !gateway.isSyncing &&
                        (block == null || block == FitnessResult.Failure.CampusLogin)) {
                        back()
                        target = Destination.Me
                        showSchoolAccount = true
                        vm.sync(gateway, owner, "", false, sessionOnly = true)
                    }
                },
            ) { vm.refresh(gateway, it) }
        }
        return
    }
    BackHandler(enabled = !editing && if (closeTimetable != null) target != Destination.Schedule else target != Destination.Home) {
        target = if (closeTimetable != null) Destination.Schedule else Destination.Home
    }
    val go: (Destination) -> Unit = {
        if (it == Destination.Tasks) (context as? CampusActivity)?.learning?.checkNow()
        target = it
    }
    val configure = { target = Destination.Home; editing = true }
    val service: (Tile) -> Unit = { tile ->
        when (tile) {
            Tile.Agenda -> go(Destination.Schedule)
            Tile.Grades -> vm.open(Academic.Grades)
            Tile.More -> go(Destination.Campus)
            Tile.Power -> context.openService(ServiceKind.POWER)
            Tile.Laundry -> context.openService(ServiceKind.LAUNDRY)
            Tile.Water -> context.openService(ServiceKind.WATER)
            Tile.Cats -> context.openService(ServiceKind.CATS)
            Tile.Tasks -> go(Destination.Tasks)
            Tile.Library -> context.openService("library")
            Tile.Climate -> context.openService(ServiceKind.CLIMATE)
            Tile.Dryer -> {
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW,
                    "alipays://platformapi/startapp?appId=10000007".toUri())
                    .setPackage("com.eg.android.AlipayGphone")
                runCatching { context.startActivity(intent) }.onFailure { note = "无法打开支付宝，请确认已安装。" }
            }
        }
    }
    LaunchedEffect(shortcut) {
        if (shortcut != null) {
            editing = false
            when (shortcut) {
                CampusShortcut.HOME -> go(Destination.Home)
                CampusShortcut.GRID -> service(Tile.Agenda)
                CampusShortcut.TASKS -> service(Tile.Tasks)
                CampusShortcut.GRADES -> service(Tile.Grades)
                CampusShortcut.ROOMS -> vm.open(Academic.Rooms)
                CampusShortcut.POWER -> service(Tile.Power)
                CampusShortcut.WASH -> service(Tile.Laundry)
                CampusShortcut.WATER -> service(Tile.Water)
                CampusShortcut.LIBRARY -> service(Tile.Library)
                CampusShortcut.CLIMATE -> service(Tile.Climate)
                CampusShortcut.CATS -> service(Tile.Cats)
                CampusShortcut.DRYER -> service(Tile.Dryer)
                CampusShortcut.MAP -> if (state.login == LoginState.SignedIn) context.openCampusMap()
                    else note = "请重新登录后打开校园地图"
            }
            consume()
        }
    }
    Box(Modifier.fillMaxSize().background(color.background)) {
        Box(Modifier.fillMaxSize().drawWithContent {
            // Re-record the full page only when the glass actually samples it and the page is not
            // already animating the glass. While the glass spring moves (or the bar is hidden/no
            // blur is available), drawing the page directly avoids a second full-screen pass.
            val sampleBackdrop = canSampleBackdrop && !editing && closeTimetable == null && !navAnimating
            if (sampleBackdrop) {
                backdrop.record {
                    drawRect(color.background)
                    this@drawWithContent.drawContent()
                }
                drawLayer(backdrop)
            } else {
                this@drawWithContent.drawContent()
            }
        }) {
            Crossfade(targetState = target, animationSpec = tween(220), label = "页面") { tab ->
                when (tab) {
                    Destination.Home -> NativeHome(state, now, desktop, editing, configure,
                        cancel = { editing = false }, save = { result ->
                            scope.launch {
                                try {
                                    prefs.save(result)
                                    editing = false
                                } catch (_: java.io.IOException) { note = "首页未能保存，请稍后重试。" }
                            }
                        }, service = service)
                    Destination.Schedule -> if (state.schedule != null && state.schedule.weekAt(now.atZone(campusZone).toLocalDate()) != null)
                        TimetablePage(state, now.atZone(campusZone).toLocalDateTime(), vm::setWeekly,
                            sync = { vm.sync(gateway, state.session.owner, "", false) }, profile = { go(Destination.Me) },
                            actions = campusTimetableActions(context))
                    else CampusScreen(state, vm, gateway, dark, profile = false)
                    Destination.Me -> CampusScreen(state, vm, gateway, dark, profile = true, edit = configure,
                        allowHomeEdit = closeTimetable == null, showSchoolAccount = showSchoolAccount,
                        onSchoolAccountShown = { showSchoolAccount = false })
                    Destination.Tasks -> CachedTasks(state, now)
                    Destination.Campus -> CampusDirectoryPage(vm::open, service, { context.openService(ServiceKind.LEARNING) },
                        openMap = { context.openCampusMap() }, openHot = { context.openService(ServiceKind.HOT) },
                        openQuiz = { context.openService(ServiceKind.QUIZ) },
                        scrollState = campusDirectoryScroll)
                }
            }
        }
        if (!editing) {
            Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp)) {
                if (closeTimetable == null) GlassNavigation(target, backdrop, dark, go) { navAnimating = it }
                else TextButton(
                    onClick = { if (target == Destination.Schedule) closeTimetable() else go(Destination.Schedule) },
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) { Text(if (target == Destination.Schedule) "返回上一页" else "返回课表") }
            }
        }
        CampusShaderWarmup(enabled = !editing && closeTimetable == null)
    }
    if (askStats) AlertDialog(
        onDismissRequest = {
            NativeStats.setEnabled(context, false)
            askStats = false
        },
        title = { Text("分享使用记录？") },
        text = { Text("同意后会上报设备标识、应用版本、启动和功能使用次数，以及登录和同步是否成功，用于改进体验。不会上传密码、课表、成绩等个人内容；可随时在「我的 → 服务设置」关闭。") },
        confirmButton = {
            TextButton({
                NativeStats.setEnabled(context, true)
                NativeStats.record(context, "open", "app")
                askStats = false
            }) { Text("同意并开启") }
        },
        dismissButton = {
            TextButton({
                NativeStats.setEnabled(context, false)
                askStats = false
            }) { Text("暂不分享") }
        },
    )
    if (note.isNotEmpty()) AlertDialog(onDismissRequest = { note = "" }, text = { Text(note) },
        confirmButton = { TextButton({ note = "" }) { Text("知道了") } })
}

@Composable
private fun CachedTasks(state: CampusState, now: Instant) {
    val context = LocalContext.current
    val day = now.atZone(campusZone).toLocalDate()
    val snapshot = rememberLocalLearningDashboard(state,day)
    val activity = context as CampusActivity
    var generation by remember { mutableIntStateOf(0) }
    val session = remember(activity, generation) { activity.taskSession { generation++ } }
    DisposableEffect(session) {
        activity.lifecycle.addObserver(session)
        onDispose {
            activity.lifecycle.removeObserver(session)
            session.close()
        }
    }
    session.Tab(snapshot)
}
