package cn.nynu.campusdemo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface HotPanelState {
    data object Loading : HotPanelState
    data class Ready(val board: HotBoard, val cacheNote: String?) : HotPanelState
    data object Disabled : HotPanelState
    data object Unavailable : HotPanelState
}

/**
 * 今日热点（0.3.0，接服务端）：GET /v1/hot/topics + /v1/hot/history + /v1/hot/hidden。
 * 离线时展示带抓取时间的本地缓存；无缓存显示「暂无可用热点」；停止展示时清空缓存并隐藏内容。
 */
@Composable
internal fun HotNativePanel(onExit: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    var state by remember { mutableStateOf<HotPanelState>(HotPanelState.Loading) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var forceRefresh by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var historyOpen by rememberSaveable { mutableStateOf(false) }
    var snapshotBoard by remember { mutableStateOf<HotBoard?>(null) }
    var snapshotEntry by remember { mutableStateOf<HotHistoryEntry?>(null) }
    var snapshotLoading by remember { mutableStateOf(false) }
    var snapshotFailed by remember { mutableStateOf(false) }
    var historyEntries by remember { mutableStateOf<List<HotHistoryEntry>>(emptyList()) }
    var historyLoading by remember { mutableStateOf(false) }
    var historyFailed by remember { mutableStateOf(false) }
    var historyLoadingMore by remember { mutableStateOf(false) }
    var historyHasMore by remember { mutableStateOf(false) }
    var historyNextBefore by remember { mutableStateOf(0L) }
    var historyLoaded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun applyDisabled() {
        HotRepository.clearCache(app)
        historyOpen = false
        snapshotBoard = null
        snapshotEntry = null
        snapshotLoading = false
        snapshotFailed = false
        detailId = null
        state = HotPanelState.Disabled
    }

    LaunchedEffect(refreshNonce) {
        val force = forceRefresh
        forceRefresh = false
        // 缓存优先：有效期内进入页面直接展示本地缓存，不向服务端发请求；过期、无缓存或用户点「刷新」才联网。
        if (!force) {
            if (state !is HotPanelState.Ready) {
                val cached = withContext(Dispatchers.IO) { HotRepository.cachedBoardWithHidden(app) }
                if (cached != null) {
                    val fresh = withContext(Dispatchers.IO) { HotRepository.isCacheFresh(app) }
                    state = HotPanelState.Ready(cached, if (fresh) null else hotCacheNote(cached))
                    if (fresh) return@LaunchedEffect
                }
            } else if (withContext(Dispatchers.IO) { HotRepository.isCacheFresh(app) }) {
                return@LaunchedEffect
            }
        }
        refreshing = true
        try {
            val outcome = runCatching { withContext(Dispatchers.IO) { HotRepository.fetchLatest(app) } }
            outcome.onSuccess { res ->
                when (res) {
                    is HotRepository.LatestOutcome.Ok -> {
                        withContext(Dispatchers.IO) {
                            HotRepository.saveCache(app, res.raw, res.hiddenVersion, res.hiddenIds)
                        }
                        state = HotPanelState.Ready(res.board, null)
                    }
                    HotRepository.LatestOutcome.Disabled -> applyDisabled()
                    HotRepository.LatestOutcome.Unavailable -> {
                        if (state !is HotPanelState.Ready) state = HotPanelState.Unavailable
                    }
                }
            }.onFailure {
                // Offline or transient error: keep a cached snapshot if we have one.
                if (state !is HotPanelState.Ready) state = HotPanelState.Unavailable
            }
        } finally {
            refreshing = false
        }
    }

    fun applyHistoryPage(page: HotRepository.HistoryPage, reset: Boolean) {
        val merged = if (reset) page.entries else historyEntries + page.entries
        historyEntries = merged.distinctBy { it.snapshotId }
        historyHasMore = page.hasMore
        historyNextBefore = page.nextBeforeId
        historyFailed = false
    }

    fun loadHistory(reset: Boolean) {
        if (reset) {
            if (historyLoading) return
            historyLoading = true
            historyFailed = false
            historyEntries = emptyList()
            historyHasMore = false
            historyNextBefore = 0L
            historyLoaded = true
        } else {
            if (historyLoading || historyLoadingMore || !historyHasMore) return
            historyLoadingMore = true
        }
        val before = if (reset) 0L else historyNextBefore
        scope.launch {
            var staleFallback: HotRepository.HistoryPage? = null
            if (reset && before <= 0L) {
                // 历史首屏同样缓存优先：有效期内不请求服务端；网络失败时回退旧缓存。
                val cached = withContext(Dispatchers.IO) { HotRepository.cachedHistory(app) }
                if (cached != null) {
                    staleFallback = cached.first
                    if (HotRepository.isFresh(cached.second)) {
                        applyHistoryPage(cached.first, true)
                        historyLoading = false
                        historyLoadingMore = false
                        return@launch
                    }
                }
            }
            val res = runCatching { withContext(Dispatchers.IO) { HotRepository.fetchHistory(app, 20, before) } }
            res.onSuccess { page -> applyHistoryPage(page, reset) }
                .onFailure { e ->
                    when {
                        e is HotDisabledException -> applyDisabled()
                        reset && staleFallback != null -> applyHistoryPage(staleFallback!!, true)
                        reset -> historyFailed = true
                    }
                }
            historyLoading = false
            historyLoadingMore = false
        }
    }

    fun openEntry(entry: HotHistoryEntry) {
        val local = entry.board
        if (local != null) {
            snapshotEntry = entry
            snapshotBoard = local
            snapshotLoading = false
            snapshotFailed = false
            return
        }
        snapshotEntry = entry
        snapshotBoard = null
        snapshotLoading = true
        snapshotFailed = false
        scope.launch {
            val res = runCatching { withContext(Dispatchers.IO) { HotRepository.fetchSnapshot(app, entry.snapshotId) } }
            res.onSuccess { board ->
                if (board != null) snapshotBoard = board else snapshotFailed = true
            }.onFailure { e ->
                if (e is HotDisabledException) applyDisabled() else snapshotFailed = true
            }
            snapshotLoading = false
        }
    }

    fun closeSnapshot() {
        snapshotBoard = null
        snapshotEntry = null
        snapshotLoading = false
        snapshotFailed = false
        detailId = null
    }

    val current = state
    val readyBoard = (current as? HotPanelState.Ready)?.board
    val listBoard = snapshotBoard ?: readyBoard
    val selected = detailId?.let { id -> listBoard?.items?.firstOrNull { it.threadId == id } }
    BackHandler(enabled = selected != null || snapshotBoard != null || snapshotLoading || snapshotFailed || historyOpen) {
        when {
            selected != null -> detailId = null
            snapshotBoard != null || snapshotLoading || snapshotFailed -> closeSnapshot()
            historyOpen -> historyOpen = false
        }
    }
    Surface(Modifier.fillMaxSize().background(CampusServiceBackground()), color = Color.Transparent) {
        when {
            current is HotPanelState.Disabled -> HotUnavailableScreen(
                onExit, "热点内容暂不可用", "运营已关闭热点展示，请稍后再来看看。",
            )
            selected != null && listBoard != null -> key(listBoard.snapshotId, selected.threadId) {
                HotDetailScreen(selected, listBoard, isHistory = snapshotBoard != null) { detailId = null }
            }
            snapshotBoard != null -> HotListScreen(
                board = snapshotBoard!!, cacheNote = null, historyMode = true,
                onBack = { closeSnapshot() }, onOpen = { detailId = it.threadId }, onHistory = null,
            )
            snapshotLoading -> HotLoadingBar("历史热点", { closeSnapshot() })
            snapshotFailed -> HotErrorBar(
                "历史热点", "该期快照暂时无法加载", { closeSnapshot() },
                onRetry = { snapshotEntry?.let { openEntry(it) } },
            )
            historyOpen -> HotHistoryScreen(
                entries = historyEntries, onBack = { historyOpen = false }, onOpen = { openEntry(it) },
                loading = historyLoading, failed = historyFailed, hasMore = historyHasMore,
                loadingMore = historyLoadingMore, onLoadMore = { loadHistory(false) }, onRetry = { loadHistory(true) },
            )
            current is HotPanelState.Ready -> HotListScreen(
                board = current.board, cacheNote = current.cacheNote, historyMode = false,
                onBack = onExit, onOpen = { detailId = it.threadId },
                onRefresh = { forceRefresh = true; refreshNonce++ }, refreshing = refreshing,
                onHistory = {
                    historyOpen = true
                    if (!historyLoaded || historyFailed) loadHistory(true)
                },
            )
            current is HotPanelState.Loading -> HotLoadingBar("今日热点", onExit)
            else -> HotUnavailableScreen(onExit, "暂无可用热点", "热点内容整理中，或当前网络不可用，请稍后再来看看。")
        }
    }
}

@Composable
private fun HotLoadingBar(title: String, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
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
