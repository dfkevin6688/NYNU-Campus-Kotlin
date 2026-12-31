package cn.nynu.campusdemo.feature.hot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cn.nynu.campusdemo.CampusServiceBackground
import cn.nynu.campusdemo.CampusServiceBar
import kotlinx.coroutines.awaitCancellation

private val HotNavigationSaver = listSaver<HotNavigation, Any>(
    save = { listOf(it.historyOpen, it.detailId ?: "", it.snapshotId ?: 0L) },
    restore = {
        HotNavigation(
            historyOpen = it[0] as Boolean,
            detailId = (it[1] as String).ifBlank { null },
            snapshotId = (it[2] as Long).takeIf { id -> id > 0L },
        )
    },
)

/**
 * 今日热点（0.3.0，接服务端）：GET /v1/hot/topics + /v1/hot/history + /v1/hot/hidden。
 * 离线时展示带抓取时间的本地缓存；无缓存显示「暂无可用热点」；停止展示时清空缓存并隐藏内容。
 * 所有异步请求与页面状态由 [HotController] 统一持有，Composable 只读状态并转发动作。
 */
@Composable
fun HotNativePanel(onExit: () -> Unit, environment: HotEnvironment) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val source = remember(app, environment) { HotRepositorySource(app, environment) }
    val controller = remember(source, scope) { HotController(source, scope) }
    HotPanel(controller = controller, onExit = onExit)
}

/**
 * Testable production panel: state, navigation and lifecycle live here; the data source/controller
 * is supplied by [HotNativePanel] in production or by synthetic fakes in JVM UI regression tests.
 */
@Composable
internal fun HotPanel(controller: HotController, onExit: () -> Unit) {
    var savedNavigation by rememberSaveable(stateSaver = HotNavigationSaver) { mutableStateOf(HotNavigation()) }
    // 三个列表分支各自独立的滚动状态，提升到 when 分支之外并在进程/配置重建时保存。
    val todayScroll = rememberSaveable(saver = HotListScrollState.Saver) { HotListScrollState() }
    val historyScroll = rememberSaveable(saver = HotListScrollState.Saver) { HotListScrollState() }
    val snapshotScroll = rememberSaveable(saver = HotListScrollState.Saver) { HotListScrollState() }
    LaunchedEffect(controller) {
        controller.restore(savedNavigation)
        controller.start()
        controller.state.collect { state -> savedNavigation = state.navigation() }
    }
    DisposableEffect(controller) {
        onDispose { controller.close() }
    }
    val state by controller.state.collectAsState()
    val current = state.panel
    val readyBoard = (current as? HotPanelState.Ready)?.board
    val listBoard = if (state.snapshotId != null) state.snapshotBoard else readyBoard
    val selected = state.detailId?.let { id ->
        state.detailEntry?.takeIf { it.threadId == id } ?: listBoard?.items?.firstOrNull { it.threadId == id }
    }
    val showDisabled = current is HotPanelState.Disabled
    val showDetail = !showDisabled && selected != null && listBoard != null
    val showSnapshot = !showDisabled && !showDetail && state.snapshotBoard != null
    val showHistory = !showDisabled && !showDetail && !showSnapshot && state.historyOpen &&
        !state.snapshotLoading && !state.snapshotFailed
    // 最新榜顶层页面（加载中/已就绪/无缓存暂时不可用）都参与前台复查：
    // 无缓存首读失败落到「暂无可用热点」后，停留 60 秒自动再查，回前台立即再查；停止展示不参与。
    val latestRecoverable = !showDisabled && !showDetail && !showSnapshot && !state.snapshotLoading &&
        !state.snapshotFailed && !state.historyOpen &&
        (current is HotPanelState.Ready || current is HotPanelState.Loading || current is HotPanelState.Unavailable)

    // 最新榜顶层页面前台可见期间才做定时复查；回前台/从详情或历史返回列表时立即复查。
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(controller, lifecycle, latestRecoverable) {
        if (!latestRecoverable) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            controller.setListVisible(true)
            try {
                awaitCancellation()
            } finally {
                controller.setListVisible(false)
            }
        }
    }

    BackHandler(
        enabled = selected != null || state.snapshotBoard != null || state.snapshotLoading ||
            state.snapshotFailed || state.historyOpen,
    ) {
        when {
            selected != null -> controller.closeDetail()
            state.snapshotBoard != null || state.snapshotLoading || state.snapshotFailed -> controller.closeSnapshot()
            state.historyOpen -> controller.closeHistory()
        }
    }
    Surface(
        Modifier.fillMaxSize().background(CampusServiceBackground()).testTag("hot-panel"),
        color = Color.Transparent,
    ) {
        when {
            showDisabled -> HotUnavailableScreen(
                onExit, "热点内容暂不可用", "运营已关闭热点展示，请稍后再来看看。",
            )
            showDetail -> key(listBoard!!.snapshotId, selected!!.threadId) {
                HotDetailScreen(selected, listBoard, isHistory = state.snapshotBoard != null) {
                    controller.closeDetail()
                }
            }
            showSnapshot -> HotListScreen(
                board = state.snapshotBoard!!, cacheNote = null, historyMode = true,
                onBack = { controller.closeSnapshot() }, onOpen = { controller.openDetail(it.threadId) },
                onHistory = null, scroll = snapshotScroll,
            )
            !showDisabled && !showDetail && state.snapshotLoading -> HotLoadingBar("历史热点", { controller.closeSnapshot() })
            !showDisabled && !showDetail && state.snapshotFailed -> HotErrorBar(
                "历史热点", "该期快照暂时无法加载", { controller.closeSnapshot() },
                onRetry = { controller.retrySnapshot() },
            )
            showHistory -> HotHistoryScreen(
                entries = state.historyEntries, onBack = { controller.closeHistory() },
                onOpen = {
                    snapshotScroll.resetToTop()
                    controller.openSnapshot(it)
                },
                loading = state.historyLoading, failed = state.historyFailed, hasMore = state.historyHasMore,
                loadingMore = state.historyLoadingMore,
                onLoadMore = { controller.loadHistory(false) }, onRetry = { controller.loadHistory(true) },
                scroll = historyScroll,
            )
            current is HotPanelState.Ready -> HotListScreen(
                board = current.board, cacheNote = current.cacheNote, historyMode = false,
                onBack = onExit, onOpen = { controller.openDetail(it.threadId) },
                onRefresh = { controller.refresh() }, refreshing = state.refreshing,
                onHistory = { controller.openHistory() },
                scroll = todayScroll,
            )
            current is HotPanelState.Loading -> HotLoadingBar("今日热点", onExit)
            else -> HotUnavailableScreen(
                onExit, "暂无可用热点", "热点内容整理中，或当前网络不可用，请稍后再来看看。",
                onRetry = { controller.refresh() },
            )
        }
    }
}

@Composable
private fun HotLoadingBar(title: String, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().testTag("hot-loading"), horizontalAlignment = Alignment.CenterHorizontally) {
        CampusServiceBar(title, onBack)
        Box(Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
        }
    }
}

@Composable
private fun HotErrorBar(title: String, message: String, onBack: () -> Unit, onRetry: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        CampusServiceBar(title, onBack)
        Box(Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                TextButton(onClick = onRetry) { Text("重试") }
            }
        }
    }
}
