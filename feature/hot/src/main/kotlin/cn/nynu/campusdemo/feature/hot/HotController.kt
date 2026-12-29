package cn.nynu.campusdemo.feature.hot

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cn.nynu.campusdemo.core.request.OperationEpoch
import cn.nynu.campusdemo.core.request.RequestRevision
import cn.nynu.campusdemo.core.request.attemptRequest

/** 热点页面依赖的数据源接口；生产实现走 HotRepository，测试注入可控假实现。 */
internal interface HotSource {
    suspend fun cachedBoardWithHidden(): HotBoard?
    suspend fun isCacheFresh(): Boolean
    suspend fun fetchLatest(): HotRepository.LatestOutcome
    suspend fun saveCache(raw: String, hiddenVersion: String, hiddenIds: List<String>): HotCacheChange
    suspend fun saveLatest(outcome: HotRepository.LatestOutcome.Ok): HotCacheChange =
        saveCache(outcome.raw, outcome.hiddenVersion, outcome.hiddenIds)
    suspend fun fetchHistory(limit: Int = 20, beforeId: Long = 0): HotRepository.HistoryPage
    suspend fun cachedHistory(): Pair<HotRepository.HistoryPage, Long>?
    fun isFresh(savedAt: Long): Boolean
    suspend fun fetchSnapshot(snapshotId: Long): HotBoard?
    suspend fun fetchSnapshotWithChange(snapshotId: Long): HotSnapshotOutcome =
        HotSnapshotOutcome(fetchSnapshot(snapshotId), HotCacheChange(false, false))
    suspend fun readLatestForDisplay(
        outcome: HotRepository.LatestOutcome.Ok? = null,
        save: HotCacheChange? = null,
    ): HotLatestRead {
        // 合成数据源没有仓库票据时可直接返回其成功响应。
        if (outcome != null && outcome.writeToken == null && save?.applied != false) {
            return HotLatestRead(outcome.board, fresh = true)
        }
        val cached = cachedBoardWithHidden()
        return HotLatestRead(cached, fresh = cached != null && isCacheFresh())
    }
    suspend fun clearCache()
}

internal class HotRepositorySource(
    private val app: Context,
    private val environment: HotEnvironment,
) : HotSource {
    override suspend fun cachedBoardWithHidden(): HotBoard? =
        withContext(Dispatchers.IO) { HotRepository.cachedBoardWithHidden(app) }
    override suspend fun isCacheFresh(): Boolean =
        withContext(Dispatchers.IO) { HotRepository.isCacheFresh(app) }
    override suspend fun fetchLatest(): HotRepository.LatestOutcome =
        withContext(Dispatchers.IO) { HotRepository.fetchLatest(app, environment) }
    override suspend fun saveCache(raw: String, hiddenVersion: String, hiddenIds: List<String>): HotCacheChange =
        withContext(Dispatchers.IO) { HotRepository.saveCache(app, raw, hiddenVersion, hiddenIds) }
    override suspend fun saveLatest(outcome: HotRepository.LatestOutcome.Ok): HotCacheChange =
        withContext(Dispatchers.IO) { HotRepository.saveLatest(app, outcome) }
    override suspend fun fetchHistory(limit: Int, beforeId: Long): HotRepository.HistoryPage =
        withContext(Dispatchers.IO) { HotRepository.fetchHistory(app, environment, limit, beforeId) }
    override suspend fun cachedHistory(): Pair<HotRepository.HistoryPage, Long>? =
        withContext(Dispatchers.IO) { HotRepository.cachedHistory(app) }
    override fun isFresh(savedAt: Long): Boolean = HotRepository.isFresh(savedAt)
    override suspend fun fetchSnapshot(snapshotId: Long): HotBoard? =
        withContext(Dispatchers.IO) { HotRepository.fetchSnapshot(app, environment, snapshotId) }
    override suspend fun fetchSnapshotWithChange(snapshotId: Long): HotSnapshotOutcome =
        withContext(Dispatchers.IO) { HotRepository.fetchSnapshotWithChange(app, environment, snapshotId) }
    override suspend fun readLatestForDisplay(outcome: HotRepository.LatestOutcome.Ok?, save: HotCacheChange?) =
        withContext(Dispatchers.IO) { HotRepository.readLatestForDisplay(app, outcome.takeIf { save == null }) }

    override suspend fun clearCache() {
        withContext(Dispatchers.IO) { HotRepository.clearCache(app) }
    }
}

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

    /** 幂等启动：恢复的导航需要数据时重新加载，并按 TTL 先读缓存再决定是否联网。 */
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
        loadLatest(force = false)
    }

    /** 页面顶部手动刷新：强制联网并取消仍在途的旧首屏请求。 */
    fun refresh() {
        if (closed || current.panel is HotPanelState.Disabled) return
        loadLatest(force = true)
    }

    private fun loadLatest(force: Boolean) {
        if (closed) return
        val epoch = this.epoch.current
        val revision = loadStream.next().version
        loadJob?.cancel()
        loadJob = scope.launch {
            try {
                if (!force) {
                    if (current.panel !is HotPanelState.Ready) {
                        val cached = publishLatest({ loadValid(epoch, revision) }) { read ->
                            read.board?.let { board -> update { it.copy(panel = HotPanelState.Ready(board, read.cacheNote)) } }
                        }
                        if (!loadValid(epoch, revision) || cached?.fresh == true) return@launch
                    } else {
                        val fresh = attempt { source.isCacheFresh() }.getOrDefault(false)
                        if (!loadValid(epoch, revision)) return@launch
                        if (fresh) return@launch
                    }
                }
                update { if (it.panel is HotPanelState.Disabled) it else it.copy(refreshing = true) }
                val outcome = attempt { source.fetchLatest() }
                if (!loadValid(epoch, revision)) return@launch
                outcome.fold(
                    onSuccess = { res ->
                        when (res) {
                            is HotRepository.LatestOutcome.Ok -> {
                                val change = attempt { source.saveLatest(res) }.getOrNull()
                                if (!loadValid(epoch, revision)) return@launch
                                val published = publishLatest({ loadValid(epoch, revision) }, res, change) { read ->
                                    update { it.finishLatest(read) }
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
            )
        }
    }

    fun openDetail(threadId: String) {
        if (closed) return
        update { it.copy(detailId = threadId) }
    }

    fun closeDetail() {
        if (closed) return
        update { it.copy(detailId = null) }
    }

    /** 服务端关闭展示是全局状态：清空页面数据并使所有在途/未来旧回包失效。 */
    private fun applyDisabledState() {
        if (closed) return
        epoch.advance()
        loadStream.invalidate()
        historyResetStream.invalidate()
        historyMoreStream.invalidate()
        snapshotStream.invalidate()
        snapshotJob?.cancel()
        historyResetJob?.cancel()
        historyMoreJob?.cancel()
        update {
            it.copy(
                panel = HotPanelState.Disabled,
                refreshing = false,
                historyOpen = false,
                detailId = null,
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
    }
}
