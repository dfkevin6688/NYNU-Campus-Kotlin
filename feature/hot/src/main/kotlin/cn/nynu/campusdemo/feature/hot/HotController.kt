package cn.nynu.campusdemo.feature.hot

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import cn.nynu.campusdemo.core.request.OperationEpoch
import cn.nynu.campusdemo.core.request.RequestRevision
import cn.nynu.campusdemo.core.request.attemptRequest

/** 最新榜单在列表持续可见时的自动复查周期。 */
internal const val HOT_AUTO_REFRESH_INTERVAL_MS = 60_000L

/**
 * 热点页面状态控制器（纯 Kotlin + Coroutines，可在 JVM 合成测试中注入数据源）。
 *
 * 并发约定：
 * - 最新一期/历史首屏/历史分页/历史快照各自持有独立 Job 与请求票据；
 * - 新请求、返回、关闭、关闭展示或控制器销毁都会递增票据/代次并取消旧 Job；
 * - 每个回包（成功、失败、清理）写入前都校验票据与代次，旧回包不得修改新页面状态；
 * - 底层阻塞 HTTP 即使无法立即中断，返回后也会因票据失效被丢弃；
 * - CancellationException 始终向上传播，不会被当作普通失败展示错误。
 */
internal class HotController(
    private val source: HotSource,
    private val scope: CoroutineScope,
    private val autoRefreshIntervalMs: Long = HOT_AUTO_REFRESH_INTERVAL_MS,
) {
    private val mutable = MutableStateFlow(HotUiState())
    val state = mutable.asStateFlow()

    private var current: HotUiState
        get() = mutable.value
        set(value) { mutable.value = value }

    private var started = false
    private var closed = false
    private val epoch = OperationEpoch()
    private val loadStream = RequestRevision()
    private val historyResetStream = RequestRevision()
    private val historyMoreStream = RequestRevision()
    private val snapshotStream = RequestRevision()

    private var loadJob: Job? = null
    private var historyResetJob: Job? = null
    private var historyMoreJob: Job? = null
    private var snapshotJob: Job? = null
    private var visibleJob: Job? = null
    private var listVisible = false
    private var listEverVisible = false

    private fun update(transform: (HotUiState) -> HotUiState) {
        if (closed) return
        mutable.value = transform(mutable.value)
    }

    private fun loadValid(epoch: Long, revision: Long): Boolean =
        !closed && this.epoch.isCurrent(epoch) && loadStream.current == revision &&
            current.panel !is HotPanelState.Disabled

    private fun historyResetValid(epoch: Long, revision: Long): Boolean =
        !closed && this.epoch.isCurrent(epoch) && historyResetStream.current == revision &&
            current.panel !is HotPanelState.Disabled

    private fun historyMoreValid(epoch: Long, resetRevision: Long, revision: Long): Boolean =
        !closed && this.epoch.isCurrent(epoch) && resetRevision == historyResetStream.current &&
            revision == historyMoreStream.current && current.panel !is HotPanelState.Disabled

    private fun snapshotValid(epoch: Long, revision: Long, id: Long): Boolean =
        !closed && this.epoch.isCurrent(epoch) && snapshotStream.current == revision &&
            current.panel !is HotPanelState.Disabled && current.snapshotId == id

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = attemptRequest(block)

    private suspend fun clearSourceCache() {
        try {
            source.clearCache()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Compose 重建时先恢复保存的导航位置，再调用 [start]。 */
    fun restore(navigation: HotNavigation) {
        if (closed || started) return
        current = current.copy(
            historyOpen = navigation.historyOpen,
            detailId = navigation.detailId,
            snapshotId = navigation.snapshotId,
        )
    }

    /** 幂等启动：恢复的导航需要数据时重新加载，先展示本地缓存，再在后台自动核对最新榜单。 */
    fun start() {
        if (closed || started) return
        started = true
        val restored = current
        if (restored.snapshotId != null) {
            loadSnapshot(restored.snapshotId, resetDetail = false, force = true)
        }
        if (restored.historyOpen && (!restored.historyLoaded || restored.historyFailed)) {
            loadHistory(reset = true)
        }
        // 本地 3 天缓存只决定离线兜底与历史缓存，不再阻止联网核对最新榜。
        loadLatest(force = false, automatic = true)
    }

    /** 页面顶部手动刷新：强制联网并取消仍在途的旧首屏请求。 */
    fun refresh() {
        if (closed || current.panel is HotPanelState.Disabled) return
        loadLatest(force = true, automatic = false)
    }

    /**
     * 最新榜单顶层页面是否正处于前台可见（加载中/已就绪/无缓存暂时不可用；已挂载、应用 RESUMED
     * 且没有进入详情/历史）。无缓存首读失败落到「暂无可用热点」后仍保持可见，因此也能自动恢复。
     *
     * 可见期间按 [autoRefreshIntervalMs]（默认 60 秒）静默复查最新榜；每次从不可见回到可见
     * （回前台、从详情/历史返回列表）立即复查一次。首次显示页面不重复触发，因为 [start]
     * 已主动核对过。复查在途时重复触发直接合并，不会并发多个最新榜请求；手动 [refresh]
     * 不受此限，仍可立即发起并取消在途请求。停止展示（Disabled）不参与复查。
     */
    fun setListVisible(visible: Boolean) {
        if (closed || listVisible == visible) return
        listVisible = visible
        visibleJob?.cancel()
        visibleJob = null
        if (!visible) return
        if (current.panel is HotPanelState.Disabled) return
        val firstVisibility = !listEverVisible
        listEverVisible = true
        val startEpoch = epoch.current
        visibleJob = scope.launch {
            if (!firstVisibility) loadLatest(force = false, automatic = true)
            while (isActive && listVisible && !closed && startEpoch == this@HotController.epoch.current) {
                delay(autoRefreshIntervalMs)
                if (!listVisible || closed) break
                loadLatest(force = false, automatic = true)
            }
        }
    }

    /**
     * @param automatic true 表示初始/定时/回前台的静默复查：不显示刷新中，不闪空，不因失败
     * 覆盖已有列表，在途时合并触发，且详情打开期间保留详情不被普通榜单更新踢回列表。
     */
    private fun loadLatest(force: Boolean, automatic: Boolean) {
        if (closed) return
        if (current.panel is HotPanelState.Disabled) return
        if (automatic && loadJob?.isActive == true) return
        val epoch = this.epoch.current
        val revision = loadStream.next().version
        loadJob?.cancel()
        loadJob = scope.launch {
            try {
                if (!force) {
                    if (current.panel !is HotPanelState.Ready) {
                        publishLatest({ loadValid(epoch, revision) }) { read ->
                            read.board?.let { board ->
                                update { state ->
                                    if (state.panel is HotPanelState.Disabled || state.panel is HotPanelState.Ready) state
                                    else state.copy(panel = HotPanelState.Ready(board, read.cacheNote))
                                }
                            }
                        }
                        if (!loadValid(epoch, revision)) return@launch
                    }
                } else {
                    update { if (it.panel is HotPanelState.Disabled) it else it.copy(refreshing = true) }
                }
                val outcome = attempt { source.fetchLatest() }
                if (!loadValid(epoch, revision)) return@launch
                outcome.fold(
                    onSuccess = { res ->
                        when (res) {
                            is HotRepository.LatestOutcome.Ok -> {
                                val change = attempt { source.saveLatest(res) }.getOrNull()
                                if (!loadValid(epoch, revision)) return@launch
                                val hiddenChanged = change?.hiddenChanged == true || res.hiddenChanged
                                val preserveDetail = automatic && !hiddenChanged
                                val published = publishLatest({ loadValid(epoch, revision) }, res, change) { read ->
                                    update { it.finishLatest(read, preserveOpenDetail = preserveDetail) }
                                }
                                if (!loadValid(epoch, revision)) return@launch
                                if (published == null) update { it.finishLatest(null) }
                                if (change?.changed == true) onCacheInvalidated(change)
                            }
                            HotRepository.LatestOutcome.Disabled -> {
                                clearSourceCache()
                                if (closed) return@launch
                                applyDisabledState()
                            }
                            HotRepository.LatestOutcome.Unavailable -> update { it.finishLatest(null) }
                        }
                    },
                    onFailure = { error ->
                        if (error is HotDisabledException) {
                            clearSourceCache()
                            if (closed) return@launch
                            applyDisabledState()
                        } else {
                            update { it.finishLatest(null) }
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    private suspend fun publishLatest(
        valid: () -> Boolean,
        outcome: HotRepository.LatestOutcome.Ok? = null,
        change: HotCacheChange? = null,
        publish: (HotLatestRead) -> Unit,
    ): HotLatestRead? {
        while (valid()) {
            val read = attempt { source.readLatestForDisplay(outcome, change) }.getOrNull() ?: return null
            if (!valid()) return null
            if (read.publishIfCurrent { publish(read) }) return read
            // 只有仓库在这次读取后确实变化，才重读本地视图。
        }
        return null
    }

    private fun clearHistoryForHiddenChange() {
        historyResetStream.invalidate()
        historyMoreStream.invalidate()
        historyResetJob?.cancel()
        historyMoreJob?.cancel()
        update { it.copy(historyEntries = emptyList(), historyLoading = false, historyFailed = false,
            historyLoadingMore = false, historyHasMore = false, historyNextBefore = 0L, historyLoaded = false) }
        if (current.historyOpen) loadHistory(reset = true)
    }

    private fun onCacheInvalidated(change: HotCacheChange) {
        if (change.hiddenChanged) clearHistoryForHiddenChange()
        current.snapshotId?.let { loadSnapshot(it, resetDetail = false, force = true) }
    }

    fun openHistory() {
        if (closed) return
        update { it.copy(historyOpen = true) }
        if (!current.historyLoaded || current.historyFailed) loadHistory(reset = true)
    }

    fun closeHistory() {
        if (closed || !current.historyOpen) return
        historyResetStream.invalidate()
        historyMoreStream.invalidate()
        historyResetJob?.cancel()
        historyMoreJob?.cancel()
        update {
            it.copy(
                historyOpen = false,
                historyLoading = false,
                historyLoadingMore = false,
                historyFailed = false,
            )
        }
    }

    fun loadHistory(reset: Boolean) {
        if (reset) loadHistoryReset() else loadHistoryMore()
    }

    private fun loadHistoryReset() {
        if (closed) return
        if (current.historyLoading) return
        val epoch = this.epoch.current
        val revision = historyResetStream.next().version
        historyMoreStream.invalidate()
        historyMoreJob?.cancel()
        historyResetJob?.cancel()
        update {
            it.copy(
                historyLoading = true,
                historyFailed = false,
                historyEntries = emptyList(),
                historyHasMore = false,
                historyNextBefore = 0L,
                historyLoadingMore = false,
                historyLoaded = false,
            )
        }
        historyResetJob = scope.launch {
            try {
                var staleFallback: HotRepository.HistoryPage? = null
                val cached = attempt { source.cachedHistory() }.getOrNull()
                if (!historyResetValid(epoch, revision)) return@launch
                if (cached != null) {
                    staleFallback = cached.first
                    if (source.isFresh(cached.second)) {
                        applyHistoryPage(cached.first, reset = true, loadingMore = false, epoch = epoch, revision = revision)
                        return@launch
                    }
                }
                val result = attempt { source.fetchHistory(20, 0) }
                if (!historyResetValid(epoch, revision)) return@launch
                result.fold(
                    onSuccess = { page ->
                        applyHistoryPage(page, reset = true, loadingMore = false, epoch = epoch, revision = revision)
                    },
                    onFailure = { error ->
                        if (error is HotDisabledException) {
                            clearSourceCache()
                            if (!closed) applyDisabledState()
                        } else if (staleFallback != null) {
                            applyHistoryPage(staleFallback, reset = true, loadingMore = false, epoch = epoch, revision = revision)
                        } else {
                            update {
                                it.copy(historyLoading = false, historyLoadingMore = false,
                                    historyFailed = true, historyLoaded = false)
                            }
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    private fun applyHistoryPage(
        page: HotRepository.HistoryPage,
        reset: Boolean,
        loadingMore: Boolean,
        epoch: Long,
        revision: Long,
    ) {
        if (!historyResetValid(epoch, revision)) return
        update { state ->
            val merged = if (reset) page.entries else state.historyEntries + page.entries
            state.copy(
                historyEntries = merged.distinctBy { it.snapshotId },
                historyHasMore = page.hasMore,
                historyNextBefore = page.nextBeforeId,
                historyFailed = false,
                historyLoaded = true,
                historyLoading = if (reset) false else state.historyLoading,
                historyLoadingMore = if (loadingMore) false else state.historyLoadingMore,
            )
        }
    }

    private fun loadHistoryMore() {
        if (closed) return
        if (current.historyLoading || current.historyLoadingMore || !current.historyHasMore) return
        val epoch = this.epoch.current
        val resetRevision = historyResetStream.current
        val revision = historyMoreStream.next().version
        val before = current.historyNextBefore
        historyMoreJob?.cancel()
        update { it.copy(historyLoadingMore = true) }
        historyMoreJob = scope.launch {
            try {
                val result = attempt { source.fetchHistory(20, before) }
                if (!historyMoreValid(epoch, resetRevision, revision)) return@launch
                result.fold(
                    onSuccess = { page ->
                        update { state ->
                            val merged = (state.historyEntries + page.entries).distinctBy { it.snapshotId }
                            state.copy(
                                historyEntries = merged,
                                historyHasMore = page.hasMore,
                                historyNextBefore = page.nextBeforeId,
                                historyFailed = false,
                                historyLoadingMore = false,
                            )
                        }
                    },
                    onFailure = { error ->
                        if (error is HotDisabledException) {
                            clearSourceCache()
                            if (!closed) applyDisabledState()
                        } else {
                            update { it.copy(historyLoadingMore = false) }
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    fun openSnapshot(entry: HotHistoryEntry) {
        if (closed) return
        val id = entry.snapshotId
        if (current.snapshotId == id && (current.snapshotLoading || current.snapshotBoard != null)) {
            // 同一期在途/已展示时忽略重复点击，避免重复请求与状态抖动。
            return
        }
        val local = entry.board
        if (local != null) {
            snapshotStream.invalidate()
            snapshotJob?.cancel()
            update {
                it.copy(
                    snapshotId = id,
                    snapshotBoard = local,
                    snapshotLoading = false,
                    snapshotFailed = false,
                    detailId = null,
                    detailEntry = null,
                )
            }
            return
        }
        loadSnapshot(id, resetDetail = true, force = true)
    }

    fun retrySnapshot() {
        if (closed) return
        val id = current.snapshotId ?: return
        if (current.snapshotLoading) return
        loadSnapshot(id, resetDetail = false, force = true)
    }

    /** 历史快照读取发现新下架名单后，同步约束当前可见的最新榜单与历史列表。 */
    private suspend fun refreshVisibleContentAfterSnapshotHiddenChange(epoch: Long, revision: Long, id: Long) {
        if (current.panel is HotPanelState.Ready) {
            publishLatest({ snapshotValid(epoch, revision, id) }) { read ->
                read.board?.let { board -> update { it.replaceDisplayedLatest(board) } }
            }
        }
        if (!snapshotValid(epoch, revision, id)) return
        clearHistoryForHiddenChange()
    }

    private fun markSnapshotFailed() {
        update { it.copy(snapshotBoard = null, snapshotLoading = false, snapshotFailed = true, detailId = null) }
    }

    private fun loadSnapshot(id: Long, resetDetail: Boolean, force: Boolean) {
        if (closed) return
        if (!force && current.snapshotId == id && (current.snapshotLoading || current.snapshotBoard != null)) return
        val epoch = this.epoch.current
        val revision = snapshotStream.next().version
        snapshotJob?.cancel()
        update { state ->
            state.copy(
                snapshotId = id,
                snapshotBoard = null,
                snapshotLoading = true,
                snapshotFailed = false,
                detailId = if (resetDetail) null else state.detailId,
                detailEntry = if (resetDetail) null else state.detailEntry,
            )
        }
        snapshotJob = scope.launch {
            try {
                val result = attempt { source.fetchSnapshotWithChange(id) }
                if (!snapshotValid(epoch, revision, id)) return@launch
                result.fold(
                    onSuccess = { outcome ->
                        val board = outcome.board
                        if (board != null) {
                            val published = outcome.publishIfCurrent { update { it.withSnapshot(board) } }
                            if (!published) markSnapshotFailed()
                            if (outcome.change.hiddenChanged) {
                                refreshVisibleContentAfterSnapshotHiddenChange(epoch, revision, id)
                            }
                        } else {
                            markSnapshotFailed()
                        }
                    },
                    onFailure = { error ->
                        if (error is HotDisabledException) {
                            clearSourceCache()
                            if (!closed) applyDisabledState()
                        } else {
                            markSnapshotFailed()
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    fun closeSnapshot() {
        if (closed) return
        snapshotStream.invalidate()
        snapshotJob?.cancel()
        update {
            it.copy(
                snapshotId = null,
                snapshotBoard = null,
                snapshotLoading = false,
                snapshotFailed = false,
                detailId = null,
                detailEntry = null,
            )
        }
    }

    fun openDetail(threadId: String) {
        if (closed) return
        update { state ->
            val board = if (state.snapshotId != null) state.snapshotBoard else (state.panel as? HotPanelState.Ready)?.board
            val entry = board?.items?.firstOrNull { it.threadId == threadId }
                ?: state.detailEntry?.takeIf { it.threadId == threadId }
            state.copy(detailId = threadId, detailEntry = entry)
        }
    }

    fun closeDetail() {
        if (closed) return
        update { it.copy(detailId = null, detailEntry = null) }
    }

    /** 服务端关闭展示是全局状态：清空页面数据并使所有在途/未来旧回包失效。 */
    private fun applyDisabledState() {
        if (closed) return
        epoch.advance()
        loadStream.invalidate()
        historyResetStream.invalidate()
        historyMoreStream.invalidate()
        snapshotStream.invalidate()
        loadJob?.cancel()
        snapshotJob?.cancel()
        historyResetJob?.cancel()
        historyMoreJob?.cancel()
        visibleJob?.cancel()
        visibleJob = null
        update {
            it.copy(
                panel = HotPanelState.Disabled,
                refreshing = false,
                historyOpen = false,
                detailId = null,
                detailEntry = null,
                snapshotId = null,
                snapshotBoard = null,
                snapshotLoading = false,
                snapshotFailed = false,
                historyEntries = emptyList(),
                historyLoading = false,
                historyFailed = false,
                historyLoadingMore = false,
                historyHasMore = false,
                historyNextBefore = 0L,
                historyLoaded = false,
            )
        }
    }

    /** 页面销毁时调用：之后所有回包（成功/失败）都不得再写入状态。 */
    fun close() {
        if (closed) return
        closed = true
        epoch.advance()
        loadStream.invalidate()
        historyResetStream.invalidate()
        historyMoreStream.invalidate()
        snapshotStream.invalidate()
        loadJob?.cancel()
        historyResetJob?.cancel()
        historyMoreJob?.cancel()
        snapshotJob?.cancel()
        visibleJob?.cancel()
        visibleJob = null
        listVisible = false
    }
}
