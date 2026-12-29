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
import cn.nynu.campusdemo.CampusServiceBackground
import cn.nynu.campusdemo.CampusServiceBar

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
    val selected = state.detailId?.let { id -> listBoard?.items?.firstOrNull { it.threadId == id } }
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
            current is HotPanelState.Disabled -> HotUnavailableScreen(
                onExit, "热点内容暂不可用", "运营已关闭热点展示，请稍后再来看看。",
            )
            selected != null && listBoard != null -> key(listBoard.snapshotId, selected.threadId) {
                HotDetailScreen(selected, listBoard, isHistory = state.snapshotBoard != null) {
                    controller.closeDetail()
                }
            }
            state.snapshotBoard != null -> HotListScreen(
                board = state.snapshotBoard!!, cacheNote = null, historyMode = true,
                onBack = { controller.closeSnapshot() }, onOpen = { controller.openDetail(it.threadId) },
                onHistory = null,
            )
            state.snapshotLoading -> HotLoadingBar("历史热点", { controller.closeSnapshot() })
            state.snapshotFailed -> HotErrorBar(
                "历史热点", "该期快照暂时无法加载", { controller.closeSnapshot() },
                onRetry = { controller.retrySnapshot() },
            )
            state.historyOpen -> HotHistoryScreen(
                entries = state.historyEntries, onBack = { controller.closeHistory() },
                onOpen = { controller.openSnapshot(it) },
                loading = state.historyLoading, failed = state.historyFailed, hasMore = state.historyHasMore,
                loadingMore = state.historyLoadingMore,
                onLoadMore = { controller.loadHistory(false) }, onRetry = { controller.loadHistory(true) },
            )
            current is HotPanelState.Ready -> HotListScreen(
                board = current.board, cacheNote = current.cacheNote, historyMode = false,
                onBack = onExit, onOpen = { controller.openDetail(it.threadId) },
                onRefresh = { controller.refresh() }, refreshing = state.refreshing,
                onHistory = { controller.openHistory() },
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
