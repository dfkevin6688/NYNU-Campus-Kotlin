package cn.nynu.campusdemo.feature.hot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.CampusServiceBackground
import cn.nynu.campusdemo.CampusServiceBar

/**
 * 今日热点（只读）。当前原型从随包示例快照读取；接入服务端后改为
 * `GET /v1/hot/topics` + 本地缓存 + 离线兜底，展示层（本文件）不变。
 */
@Composable
internal fun HotSeedDemoPanel(onExit: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val controller = remember { HotSeedController(AssetHotSeedSource(app), scope) }
    LaunchedEffect(controller) { controller.start() }
    DisposableEffect(controller) { onDispose { controller.close() } }
    val seed by controller.state.collectAsState()
    Surface(Modifier.fillMaxSize().background(CampusServiceBackground()), color = Color.Transparent) {
        when (val current = seed) {
            HotSeedState.Failed -> HotUnavailableScreen(
                onExit, "暂无可用热点", "热点内容暂时无法加载，请稍后再来看看。",
                onRetry = { controller.retry() },
            )
            HotSeedState.Loading -> Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                CampusServiceBar("今日热点", onExit)
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
                }
            }
            is HotSeedState.Ready -> HotFlow(current.board, cacheNote = null, onExit = onExit)
        }
    }
}

/**
 * 热点主流程：最新榜 → 详情 / 历史热点 → 历史某期榜单 → 该期详情。
 * [cacheNote] 非空表示当前展示的是离线缓存（带抓取时间提示）。
 * 历史目录当前用示例数据（[previewHistoryEntries]），接服务端后替换为 `/v1/hot/history`。
 */
@Composable
internal fun HotFlow(board: HotBoard, cacheNote: String? = null, onExit: () -> Unit) {
    val historyEntries = remember(board) { previewHistoryEntries(board) }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var historyOpen by rememberSaveable { mutableStateOf(false) }
    var snapshotId by rememberSaveable { mutableStateOf<Long?>(null) }
    val snapshotBoard = snapshotId?.let { id -> historyEntries.firstOrNull { it.snapshotId == id }?.board }
    val listBoard = snapshotBoard ?: board
    val selected = detailId?.let { id -> listBoard.items.firstOrNull { it.threadId == id } }
    BackHandler(enabled = selected != null || snapshotBoard != null || historyOpen) {
        when {
            selected != null -> detailId = null
            snapshotBoard != null -> snapshotId = null
            else -> historyOpen = false
        }
    }
    when {
        selected != null -> key(listBoard.snapshotId, selected.threadId) {
            HotDetailScreen(selected, listBoard, isHistory = snapshotBoard != null) { detailId = null }
        }
        snapshotBoard != null -> HotListScreen(
            board = snapshotBoard, cacheNote = null, historyMode = true,
            onBack = { snapshotId = null }, onOpen = { detailId = it.threadId }, onHistory = null,
        )
        historyOpen -> HotHistoryScreen(historyEntries, onBack = { historyOpen = false }, onOpen = { snapshotId = it.snapshotId })
        else -> HotListScreen(
            board = board, cacheNote = cacheNote, historyMode = false,
            onBack = onExit, onOpen = { detailId = it.threadId }, onHistory = { historyOpen = true },
        )
    }
}
