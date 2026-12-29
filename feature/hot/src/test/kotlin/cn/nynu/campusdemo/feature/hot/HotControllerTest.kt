package cn.nynu.campusdemo.feature.hot

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun hotEntry(threadId: String, rank: Int = 1, content: String = "body-$threadId") = HotEntry(
    rank = rank, rankShow = rank.toString().padStart(2, '0'), threadId = threadId,
    title = "Title $threadId", excerpt = "excerpt-$threadId", cate = "cate", hotText = "hot",
    hotVal = 1, likes = 1, commentsCount = 0, views = 1, postTime = "18:00", thumb = "",
    nickname = "n", isAnon = false, authorAvatar = "", authorLevel = "", content = content,
    images = emptyList(), detailPostTime = "18:00", shortUrl = "", detailViews = 1,
    detailLikes = 1, commentTotal = 0, comments = emptyList<HotComment>(),
)

private fun board(snapshotId: Long, vararg threadIds: String, contentScope: String = "full") = HotBoard(
    updatedAt = "2026-12-27 18:00", source = "test", date = "2026-12-27", slot = "evening",
    capturedAt = "2026-12-27T18:00:00+08:00", contentScope = contentScope, snapshotId = snapshotId,
    items = threadIds.mapIndexed { index, id ->
        hotEntry(id, index + 1, if (contentScope == "summary") "" else "body-$id")
    },
)

private fun historyEntry(snapshotId: Long, vararg threadIds: String) = HotHistoryEntry(
    snapshotId = snapshotId, date = "2026-12-27", slot = "evening",
    capturedAt = "2026-12-27T18:00:00+08:00",
    top = threadIds.mapIndexed { index, id ->
        HotTopItem(index + 1, "Title $id", "hot", 0)
    },
    board = null,
)

private fun historyPage(ids: List<Long>, nextBefore: Long, hasMore: Boolean) =
    HotRepository.HistoryPage(ids.map { historyEntry(it, "t$it") }, nextBefore, hasMore)

/**
 * 热点页面异步状态回归：可控假数据源 + coroutines-test，不使用 Thread.sleep/真实网络。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HotControllerTest {

    private class FakeSource : HotSource {
        var cachedBoardValue: HotBoard? = null
        var cacheFresh = false
        var latestHandler: suspend () -> HotRepository.LatestOutcome = {
            HotRepository.LatestOutcome.Ok(board(8, "t8"), "{}", "1", emptyList())
        }
        var saveChange = HotCacheChange(false, false)
        var historyHandler: suspend (Int, Long) -> HotRepository.HistoryPage = { _, _ ->
            HotRepository.HistoryPage(emptyList(), 0, false)
        }
        var cachedHistoryValue: Pair<HotRepository.HistoryPage, Long>? = null
        var historyFresh = true
        var autoSnapshot: (suspend (Long) -> HotBoard?)? = null
        var snapshotChange: HotCacheChange = HotCacheChange(false, false)
        val snapshotQueues = mutableMapOf<Long, ArrayDeque<CompletableDeferred<Result<HotBoard?>>>>()
        val snapshotCalls = mutableListOf<Long>()
        val historyCalls = mutableListOf<Pair<Int, Long>>()
        var latestCalls = 0
        var clearCalls = 0
        val savedRaws = mutableListOf<String>()

        override suspend fun cachedBoardWithHidden(): HotBoard? = cachedBoardValue
        override suspend fun isCacheFresh(): Boolean = cacheFresh
        override suspend fun fetchLatest(): HotRepository.LatestOutcome {
            latestCalls++
            return latestHandler()
        }
        override suspend fun saveCache(raw: String, hiddenVersion: String, hiddenIds: List<String>): HotCacheChange {
            savedRaws += raw
            return saveChange
        }
        override suspend fun fetchHistory(limit: Int, beforeId: Long): HotRepository.HistoryPage {
            historyCalls += limit to beforeId
            return historyHandler(limit, beforeId)
        }
        override suspend fun cachedHistory(): Pair<HotRepository.HistoryPage, Long>? = cachedHistoryValue
        override fun isFresh(savedAt: Long): Boolean = historyFresh
        override suspend fun fetchSnapshot(snapshotId: Long): HotBoard? {
            snapshotCalls += snapshotId
            val auto = autoSnapshot
            if (auto != null) return auto(snapshotId)
            val deferred = CompletableDeferred<Result<HotBoard?>>()
            snapshotQueues.getOrPut(snapshotId) { ArrayDeque() }.addLast(deferred)
            return withContext(NonCancellable) { deferred.await() }.getOrThrow()
        }
        override suspend fun fetchSnapshotWithChange(snapshotId: Long): HotSnapshotOutcome =
            HotSnapshotOutcome(fetchSnapshot(snapshotId), snapshotChange)
        override suspend fun clearCache() {
            clearCalls++
        }

        fun completeSnapshot(id: Long, result: Result<HotBoard?>) {
            val queue = snapshotQueues[id] ?: error("no pending snapshot request for $id")
            queue.removeFirst().complete(result)
        }

        fun abortPendingSnapshots() {
            snapshotQueues.values.forEach { queue ->
                while (queue.isNotEmpty()) {
                    queue.removeFirst().complete(Result.failure(RuntimeException("test aborted")))
                }
            }
        }
    }

    private fun controllerTest(body: suspend TestScope.(FakeSource, HotController) -> Unit) = runTest {
        val source = FakeSource()
        val controller = HotController(source, this)
        try {
            body(source, controller)
        } finally {
            source.abortPendingSnapshots()
            controller.close()
        }
    }

    @Test
    fun slowAThenFastBOnlyShowsBEvenWhenLateAReturnsLater() = controllerTest { source, controller ->
        controller.openSnapshot(historyEntry(1, "t1"))
        runCurrent()
        controller.openSnapshot(historyEntry(2, "t2"))
        runCurrent()
        assertEquals(listOf(1L, 2L), source.snapshotCalls)

        source.completeSnapshot(2, Result.success(board(2, "t2")))
        runCurrent()
        assertEquals(2L, controller.state.value.snapshotBoard?.snapshotId)

        source.completeSnapshot(1, Result.success(board(1, "t1")))
        runCurrent()
        val state = controller.state.value
        assertEquals(2L, state.snapshotId)
        assertEquals(2L, state.snapshotBoard?.snapshotId)
        assertEquals(listOf("t2"), state.snapshotBoard?.items?.map { it.threadId })
        assertFalse(state.snapshotFailed)
        assertFalse(state.snapshotLoading)
    }

    @Test
    fun oldRequestFailureCannotOverwriteSuccessfulB() = controllerTest { source, controller ->
        controller.openSnapshot(historyEntry(1, "t1"))
        runCurrent()
        controller.openSnapshot(historyEntry(2, "t2"))
        runCurrent()
        source.completeSnapshot(2, Result.success(board(2, "t2")))
        runCurrent()

        source.completeSnapshot(1, Result.failure(RuntimeException("old failed")))
        runCurrent()
        val state = controller.state.value
        assertEquals(2L, state.snapshotBoard?.snapshotId)
        assertFalse("old failure must not show B error", state.snapshotFailed)
        assertFalse(state.snapshotLoading)
    }

    @Test
    fun oldRequestCompletionCannotClearLoadingOfNewRequest() = controllerTest { source, controller ->
        controller.openSnapshot(historyEntry(1, "t1"))
        runCurrent()
        controller.openSnapshot(historyEntry(2, "t2"))
        runCurrent()
        source.completeSnapshot(1, Result.success(board(1, "t1")))
        runCurrent()
        assertTrue("B must still be loading after old A returns", controller.state.value.snapshotLoading)
        assertNull(controller.state.value.snapshotBoard)

        source.completeSnapshot(2, Result.success(board(2, "t2")))
        runCurrent()
        assertFalse(controller.state.value.snapshotLoading)
        assertEquals(2L, controller.state.value.snapshotBoard?.snapshotId)
    }

    @Test
    fun returningThenLateSuccessDoesNotReopenSnapshot() = controllerTest { source, controller ->
        controller.openSnapshot(historyEntry(1, "t1"))
        runCurrent()
        controller.closeSnapshot()
        runCurrent()
        source.completeSnapshot(1, Result.success(board(1, "t1")))
        runCurrent()
        val state = controller.state.value
        assertNull(state.snapshotId)
        assertNull(state.snapshotBoard)
        assertFalse(state.snapshotLoading)
        assertFalse(state.snapshotFailed)
    }

    @Test
    fun returningThenLateFailureDoesNotShowError() = controllerTest { source, controller ->
        controller.openSnapshot(historyEntry(1, "t1"))
        runCurrent()
        controller.closeSnapshot()
        runCurrent()
        source.completeSnapshot(1, Result.failure(RuntimeException("late failure")))
        runCurrent()
        val state = controller.state.value
        assertNull(state.snapshotId)
        assertNull(state.snapshotBoard)
        assertFalse(state.snapshotFailed)
        assertFalse(state.snapshotLoading)
    }

    @Test
    fun sameSnapshotRepeatedTapIssuesSingleRequest() = controllerTest { source, controller ->
        val entry = historyEntry(5, "t5")
        controller.openSnapshot(entry)
        controller.openSnapshot(entry)
        runCurrent()
        assertEquals(listOf(5L), source.snapshotCalls)
        assertTrue(controller.state.value.snapshotLoading)

        source.completeSnapshot(5, Result.success(board(5, "t5")))
        runCurrent()
        assertEquals(5L, controller.state.value.snapshotBoard?.snapshotId)
        controller.openSnapshot(entry)
        runCurrent()
        assertEquals(listOf(5L), source.snapshotCalls)
    }

    @Test
    fun sameSnapshotCanRetryImmediatelyAfterFailure() = controllerTest { source, controller ->
        val entry = historyEntry(6, "t6")
        controller.openSnapshot(entry)
        runCurrent()
        source.completeSnapshot(6, Result.failure(RuntimeException("first failed")))
        runCurrent()
        assertTrue(controller.state.value.snapshotFailed)
        assertFalse(controller.state.value.snapshotLoading)

        controller.openSnapshot(entry)
        runCurrent()
        assertEquals(listOf(6L, 6L), source.snapshotCalls)
        assertTrue(controller.state.value.snapshotLoading)
        assertFalse(controller.state.value.snapshotFailed)
        source.completeSnapshot(6, Result.success(board(6, "t6")))
        runCurrent()
        assertEquals(6L, controller.state.value.snapshotBoard?.snapshotId)
        assertFalse(controller.state.value.snapshotFailed)
    }

    @Test
    fun duplicateLoadMoreStartsOnlyOneRequest() = controllerTest { source, controller ->
        source.historyHandler = { _, before ->
            if (before == 0L) historyPage(listOf(10, 9), 9, true)
            else error("unexpected")
        }
        controller.openHistory()
        runCurrent()
        assertEquals(1, source.historyCalls.size)
        assertTrue(controller.state.value.historyHasMore)

        val moreGate = CompletableDeferred<Result<HotRepository.HistoryPage>>()
        source.historyHandler = { _, _ ->
            withContext(NonCancellable) { moreGate.await() }.getOrThrow()
        }
        controller.loadHistory(false)
        controller.loadHistory(false)
        runCurrent()
        assertEquals(2, source.historyCalls.size)
        assertTrue(controller.state.value.historyLoadingMore)
        assertFalse(controller.state.value.historyLoading)

        moreGate.complete(Result.success(historyPage(listOf(8), 0, false)))
        runCurrent()
        assertEquals(listOf(10L, 9L, 8L), controller.state.value.historyEntries.map { it.snapshotId })
        assertFalse(controller.state.value.historyLoadingMore)
    }

    @Test
    fun historyResetWhilePaginationInFlightDiscardsOldPage() = controllerTest { source, controller ->
        source.historyHandler = { _, before ->
            if (before == 0L) historyPage(listOf(10, 9), 9, true)
            else error("unexpected")
        }
        controller.openHistory()
        runCurrent()

        val moreGate = CompletableDeferred<Result<HotRepository.HistoryPage>>()
        source.historyHandler = { _, _ ->
            withContext(NonCancellable) { moreGate.await() }.getOrThrow()
        }
        controller.loadHistory(false)
        runCurrent()
        assertEquals(2, source.historyCalls.size)

        val resetGate = CompletableDeferred<Result<HotRepository.HistoryPage>>()
        source.historyHandler = { _, _ ->
            withContext(NonCancellable) { resetGate.await() }.getOrThrow()
        }
        controller.loadHistory(true)
        runCurrent()
        assertEquals(3, source.historyCalls.size)
        assertTrue(controller.state.value.historyLoading)
        assertFalse(controller.state.value.historyLoadingMore)
        assertTrue(controller.state.value.historyEntries.isEmpty())

        // 首屏刷新在途时不能启动分页。
        controller.loadHistory(false)
        runCurrent()
        assertEquals(3, source.historyCalls.size)

        // 旧分页先返回：必须被丢弃，且不结束/污染首屏刷新。
        moreGate.complete(Result.success(historyPage(listOf(8), 0, false)))
        runCurrent()
        assertTrue(controller.state.value.historyEntries.isEmpty())
        assertTrue(controller.state.value.historyLoading)

        resetGate.complete(Result.success(historyPage(listOf(20, 19), 19, true)))
        runCurrent()
        val state = controller.state.value
        assertEquals(listOf(20L, 19L), state.historyEntries.map { it.snapshotId })
        assertFalse(state.historyLoading)
        assertFalse(state.historyLoadingMore)
        assertTrue(state.historyHasMore)
    }

    @Test
    fun closingHistoryDuringLoadCancelsAndReopenReloads() = controllerTest { source, controller ->
        val gate = CompletableDeferred<Result<HotRepository.HistoryPage>>()
        source.historyHandler = { _, _ ->
            withContext(NonCancellable) { gate.await() }.getOrThrow()
        }
        controller.openHistory()
        runCurrent()
        assertTrue(controller.state.value.historyOpen)
        assertTrue(controller.state.value.historyLoading)

        controller.closeHistory()
        runCurrent()
        val closed = controller.state.value
        assertFalse(closed.historyOpen)
        assertFalse(closed.historyLoading)
        assertFalse(closed.historyLoaded)

        gate.complete(Result.success(historyPage(listOf(10), 0, false)))
        runCurrent()
        assertTrue(controller.state.value.historyEntries.isEmpty())
        assertFalse(controller.state.value.historyLoading)

        val secondGate = CompletableDeferred<Result<HotRepository.HistoryPage>>()
        source.historyHandler = { _, _ ->
            withContext(NonCancellable) { secondGate.await() }.getOrThrow()
        }
        controller.openHistory()
        runCurrent()
        assertEquals(2, source.historyCalls.size)
        secondGate.complete(Result.success(historyPage(listOf(11), 0, false)))
        runCurrent()
        assertEquals(listOf(11L), controller.state.value.historyEntries.map { it.snapshotId })
    }

    @Test
    fun rebuildRestoresHistorySnapshotAndDetailState() = controllerTest { source, controller ->
        val page = historyPage(listOf(7, 6), 0, false)
        source.cachedBoardValue = board(8, "t8")
        source.cacheFresh = true
        source.historyHandler = { _, _ -> page }
        source.autoSnapshot = { id -> if (id == 7L) board(7, "t1", "t2") else null }
        controller.start()
        runCurrent()
        assertTrue(controller.state.value.panel is HotPanelState.Ready)
        controller.openHistory()
        runCurrent()
        controller.openSnapshot(historyEntry(7, "t1", "t2"))
        runCurrent()
        controller.openDetail("t1")
        val saved = controller.state.value.navigation()
        assertEquals(HotNavigation(historyOpen = true, detailId = "t1", snapshotId = 7L), saved)
        controller.close()

        val restoredSource = FakeSource().apply {
            cachedBoardValue = board(8, "t8")
            cacheFresh = true
            cachedHistoryValue = page to 123L
            historyFresh = true
            autoSnapshot = { id -> if (id == 7L) board(7, "t1", "t2") else null }
        }
        val restored = HotController(restoredSource, this)
        try {
            restored.restore(saved)
            restored.start()
            runCurrent()
            val state = restored.state.value
            assertTrue(state.panel is HotPanelState.Ready)
            assertTrue(state.historyOpen)
            assertEquals(listOf(7L, 6L), state.historyEntries.map { it.snapshotId })
            assertTrue(state.historyLoaded)
            assertEquals(7L, state.snapshotId)
            assertEquals(7L, state.snapshotBoard?.snapshotId)
            assertEquals("t1", state.detailId)
            assertFalse(state.snapshotLoading)
            assertEquals("restored cached latest must not hit network", 0, restoredSource.latestCalls)
            assertTrue("restored history uses cache", restoredSource.historyCalls.isEmpty())
            assertEquals(listOf(7L), restoredSource.snapshotCalls)
        } finally {
            restored.close()
        }
    }

    @Test
    fun disabledServerClearsStateAndIgnoresLateResponses() = controllerTest { source, controller ->
        val latestGate = CompletableDeferred<Result<HotRepository.LatestOutcome>>()
        source.latestHandler = {
            withContext(NonCancellable) { latestGate.await() }.getOrThrow()
        }
        val historyGate = CompletableDeferred<Result<HotRepository.HistoryPage>>()
        source.historyHandler = { _, _ ->
            withContext(NonCancellable) { historyGate.await() }.getOrThrow()
        }
        val snapshotGate = CompletableDeferred<Result<HotBoard?>>()
        source.autoSnapshot = {
            withContext(NonCancellable) { snapshotGate.await() }.getOrThrow()
        }
        controller.refresh()
        runCurrent()
        controller.openHistory()
        runCurrent()
        controller.openSnapshot(historyEntry(7, "t1"))
        runCurrent()

        latestGate.complete(Result.success(HotRepository.LatestOutcome.Disabled))
        runCurrent()
        val disabled = controller.state.value
        assertTrue(disabled.panel is HotPanelState.Disabled)
        assertFalse(disabled.refreshing)
        assertNull(disabled.snapshotId)
        assertNull(disabled.snapshotBoard)
        assertFalse(disabled.snapshotLoading)
        assertFalse(disabled.historyOpen)
        assertTrue(disabled.historyEntries.isEmpty())
        assertFalse(disabled.historyLoading)
        assertTrue(source.clearCalls >= 1)

        historyGate.complete(Result.success(historyPage(listOf(10), 0, false)))
        snapshotGate.complete(Result.success(board(7, "t1")))
        runCurrent()
        val after = controller.state.value
        assertTrue("late responses must not restore disabled state", after.panel is HotPanelState.Disabled)
        assertNull(after.snapshotBoard)
        assertNull(after.snapshotId)
        assertTrue(after.historyEntries.isEmpty())
        assertFalse(after.historyOpen)
        assertFalse(after.snapshotFailed)
        assertFalse(after.historyFailed)
    }

    @Test
    fun closedControllerDiscardsAllLateResults() = controllerTest { source, controller ->
        val latestGate = CompletableDeferred<Result<HotRepository.LatestOutcome>>()
        source.latestHandler = {
            withContext(NonCancellable) { latestGate.await() }.getOrThrow()
        }
        controller.refresh()
        runCurrent()
        controller.openSnapshot(historyEntry(7, "t1"))
        runCurrent()
        val beforeClose = controller.state.value
        controller.close()

        latestGate.complete(Result.success(HotRepository.LatestOutcome.Ok(board(8, "t8"), "{}", "1", emptyList())))
        source.completeSnapshot(7, Result.success(board(7, "t1")))
        runCurrent()
        assertEquals(beforeClose, controller.state.value)
    }

    @Test
    fun freshCacheShowsReadyWithoutNetworkAndStaleCacheStillRefreshes() = controllerTest { source, controller ->
        source.cachedBoardValue = board(8, "t8")
        source.cacheFresh = true
        controller.start()
        runCurrent()
        val ready = controller.state.value.panel as HotPanelState.Ready
        assertEquals(8L, ready.board.snapshotId)
        assertNull(ready.cacheNote)
        assertEquals(0, source.latestCalls)
    }

    @Test
    fun staleCacheShowsNoteThenRefreshes() = controllerTest { source, controller ->
        source.cachedBoardValue = board(8, "old")
        source.cacheFresh = false
        source.latestHandler = { HotRepository.LatestOutcome.Ok(board(8, "new"), "{}", "1", emptyList()) }
        controller.start()
        runCurrent()
        val ready = controller.state.value.panel as HotPanelState.Ready
        assertEquals(listOf("new"), ready.board.items.map { it.threadId })
        assertNull(ready.cacheNote)
        assertFalse(controller.state.value.refreshing)
        assertEquals(1, source.latestCalls)
    }


    private fun assertRestoredHistoricalDetailRetained(cachedBoard: HotBoard?, latestFirst: Boolean) =
        controllerTest { source, controller ->
            val latestGate = CompletableDeferred<Result<HotRepository.LatestOutcome>>()
            source.cachedBoardValue = cachedBoard
            source.cacheFresh = false
            source.latestHandler = {
                withContext(NonCancellable) { latestGate.await() }.getOrThrow()
            }
            controller.restore(HotNavigation(historyOpen = false, detailId = "old-post", snapshotId = 7L))
            controller.start()
            runCurrent()
            assertEquals("old-post", controller.state.value.detailId)
            assertEquals(listOf(7L), source.snapshotCalls)
            assertEquals(1, source.latestCalls)

            val latest = Result.success(
                HotRepository.LatestOutcome.Ok(board(9, "new-post"), "{}", "1", emptyList())
            )
            try {
                if (latestFirst) {
                    if (!latestGate.isCompleted) latestGate.complete(latest)
                    runCurrent()
                    assertEquals("old-post", controller.state.value.detailId)
                    source.completeSnapshot(7, Result.success(board(7, "old-post")))
                    runCurrent()
                } else {
                    source.completeSnapshot(7, Result.success(board(7, "old-post")))
                    runCurrent()
                    assertEquals("old-post", controller.state.value.detailId)
                    if (!latestGate.isCompleted) latestGate.complete(latest)
                    runCurrent()
                }
                val state = controller.state.value
                assertEquals("old-post", state.detailId)
                assertEquals(listOf("old-post"), state.snapshotBoard?.items?.map { it.threadId })
                assertEquals(9L, (state.panel as HotPanelState.Ready).board.snapshotId)
            } finally {
                if (!latestGate.isCompleted) latestGate.complete(Result.failure(RuntimeException("test aborted")))
                source.abortPendingSnapshots()
            }
        }

    @Test
    fun restoredHistoricalDetailSurvivesLatestFirstWithoutHomepageCache() =
        assertRestoredHistoricalDetailRetained(cachedBoard = null, latestFirst = true)

    @Test
    fun restoredHistoricalDetailSurvivesHistoryFirstWithoutHomepageCache() =
        assertRestoredHistoricalDetailRetained(cachedBoard = null, latestFirst = false)

    @Test
    fun restoredHistoricalDetailSurvivesLatestFirstWithExpiredHomepageCache() =
        assertRestoredHistoricalDetailRetained(cachedBoard = board(8, "old"), latestFirst = true)

    @Test
    fun restoredHistoricalDetailSurvivesHistoryFirstWithExpiredHomepageCache() =
        assertRestoredHistoricalDetailRetained(cachedBoard = board(8, "old"), latestFirst = false)

    @Test
    fun historicalDetailClearsWhenSnapshotDoesNotContainPost() = controllerTest { source, controller ->
        source.cachedBoardValue = board(9, "new-post")
        source.cacheFresh = true
        controller.restore(HotNavigation(historyOpen = false, detailId = "old-post", snapshotId = 7L))
        controller.start()
        runCurrent()
        source.completeSnapshot(7, Result.success(board(7, "other-post")))
        runCurrent()
        val state = controller.state.value
        assertNull(state.detailId)
        assertEquals(7L, state.snapshotBoard?.snapshotId)
        assertFalse(state.snapshotLoading)
        assertFalse(state.snapshotFailed)
    }

    @Test
    fun historicalDetailClearsWhenSnapshotIsMissing() = controllerTest { source, controller ->
        source.cachedBoardValue = board(9, "new-post")
        source.cacheFresh = true
        controller.restore(HotNavigation(historyOpen = false, detailId = "old-post", snapshotId = 7L))
        controller.start()
        runCurrent()
        source.completeSnapshot(7, Result.success(null))
        runCurrent()
        val state = controller.state.value
        assertNull(state.detailId)
        assertNull(state.snapshotBoard)
        assertTrue(state.snapshotFailed)
        assertFalse(state.snapshotLoading)
    }

    @Test
    fun hiddenInvalidationReloadsOpenSnapshotAndClearsRemovedHistoricalDetail() =
        controllerTest { source, controller ->
            val latestGate = CompletableDeferred<Result<HotRepository.LatestOutcome>>()
            source.cachedBoardValue = null
            source.cacheFresh = false
            source.saveChange = HotCacheChange(hiddenChanged = true, scopeChanged = false)
            source.latestHandler = {
                withContext(NonCancellable) { latestGate.await() }.getOrThrow()
            }
            controller.restore(HotNavigation(historyOpen = false, detailId = "old-post", snapshotId = 7L))
            controller.start()
            runCurrent()
            source.completeSnapshot(7, Result.success(board(7, "old-post")))
            runCurrent()
            assertEquals("old-post", controller.state.value.detailId)

            latestGate.complete(
                Result.success(
                    HotRepository.LatestOutcome.Ok(board(9, "new-post"), "{}", "2", listOf("old-post"))
                )
            )
            runCurrent()
            assertEquals("old-post", controller.state.value.detailId)
            assertEquals(listOf(7L, 7L), source.snapshotCalls)
            assertNull(controller.state.value.snapshotBoard)
            assertTrue(controller.state.value.snapshotLoading)

            source.completeSnapshot(7, Result.success(board(7, "other-post")))
            runCurrent()
            val state = controller.state.value
            assertNull(state.detailId)
            assertEquals(listOf("other-post"), state.snapshotBoard?.items?.map { it.threadId })
            assertFalse(state.snapshotLoading)
        }

    @Test
    fun disabledStateClearsHistoricalDetailAndLateSnapshotCannotReopen() =
        controllerTest { source, controller ->
            val latestGate = CompletableDeferred<Result<HotRepository.LatestOutcome>>()
            source.cachedBoardValue = null
            source.cacheFresh = false
            source.latestHandler = {
                withContext(NonCancellable) { latestGate.await() }.getOrThrow()
            }
            controller.restore(HotNavigation(historyOpen = false, detailId = "old-post", snapshotId = 7L))
            controller.start()
            runCurrent()
            latestGate.complete(Result.success(HotRepository.LatestOutcome.Disabled))
            runCurrent()
            val disabled = controller.state.value
            assertTrue(disabled.panel is HotPanelState.Disabled)
            assertNull(disabled.detailId)
            assertNull(disabled.snapshotId)
            assertNull(disabled.snapshotBoard)

            source.completeSnapshot(7, Result.success(board(7, "old-post")))
            runCurrent()
            val after = controller.state.value
            assertTrue(after.panel is HotPanelState.Disabled)
            assertNull(after.detailId)
            assertNull(after.snapshotId)
            assertNull(after.snapshotBoard)
        }

    @Test
    fun switchingSnapshotDropsDetailAndOldCallbackCannotReopenIt() = controllerTest { source, controller ->
        source.cachedBoardValue = board(9, "new-post")
        source.cacheFresh = true
        controller.restore(HotNavigation(historyOpen = false, detailId = "old-post", snapshotId = 7L))
        controller.start()
        runCurrent()
        controller.openSnapshot(historyEntry(8, "new-post"))
        runCurrent()
        assertNull(controller.state.value.detailId)
        assertEquals(8L, controller.state.value.snapshotId)
        assertEquals(listOf(7L, 8L), source.snapshotCalls)

        source.completeSnapshot(7, Result.success(board(7, "old-post")))
        runCurrent()
        assertEquals(8L, controller.state.value.snapshotId)
        assertNull(controller.state.value.detailId)
        assertNull(controller.state.value.snapshotBoard)

        source.completeSnapshot(8, Result.success(board(8, "new-post")))
        runCurrent()
        assertEquals(8L, controller.state.value.snapshotBoard?.snapshotId)
        assertNull(controller.state.value.detailId)
    }

    @Test
    fun closingDetailOrSnapshotIgnoresLateCallbackForDetail() = controllerTest { source, controller ->
        source.cachedBoardValue = board(9, "new-post")
        source.cacheFresh = true
        controller.restore(HotNavigation(historyOpen = false, detailId = "old-post", snapshotId = 7L))
        controller.start()
        runCurrent()
        controller.closeDetail()
        runCurrent()
        assertNull(controller.state.value.detailId)
        source.completeSnapshot(7, Result.success(board(7, "old-post")))
        runCurrent()
        assertNull(controller.state.value.detailId)
        assertEquals(7L, controller.state.value.snapshotBoard?.snapshotId)

        controller.closeSnapshot()
        runCurrent()
        assertNull(controller.state.value.detailId)
        assertNull(controller.state.value.snapshotId)
        assertNull(controller.state.value.snapshotBoard)
    }

    @Test
    fun restoredSummaryScopeHistoricalDetailRemainsWhenListed() = controllerTest { source, controller ->
        source.cachedBoardValue = board(9, "new-post", contentScope = "summary")
        source.cacheFresh = true
        source.autoSnapshot = { id ->
            if (id == 7L) board(7, "old-post", contentScope = "summary") else null
        }
        controller.restore(HotNavigation(historyOpen = false, detailId = "old-post", snapshotId = 7L))
        controller.start()
        runCurrent()
        val state = controller.state.value
        assertEquals("old-post", state.detailId)
        assertEquals("summary", state.snapshotBoard?.contentScope)
        assertEquals("summary", (state.panel as HotPanelState.Ready).board.contentScope)
        assertEquals(0, source.latestCalls)
    }

    @Test
    fun latestDetailIsStillValidatedAgainstNewLatestBoard() = controllerTest { source, controller ->
        source.cachedBoardValue = board(8, "t8")
        source.cacheFresh = true
        controller.start()
        runCurrent()
        controller.openDetail("t8")
        source.latestHandler = {
            HotRepository.LatestOutcome.Ok(board(9, "new-post"), "{}", "1", emptyList())
        }
        controller.refresh()
        runCurrent()
        assertNull(controller.state.value.detailId)
        assertEquals(9L, (controller.state.value.panel as HotPanelState.Ready).board.snapshotId)
    }


    @Test
    fun snapshotHiddenChangeFiltersDisplayedLatestBoard() = controllerTest { source, controller ->
        source.cachedBoardValue = board(7, "t1")
        source.cacheFresh = true
        controller.start()
        runCurrent()
        assertEquals(listOf("t1"),
            (controller.state.value.panel as HotPanelState.Ready).board.items.map { it.threadId })

        source.snapshotChange = HotCacheChange(hiddenChanged = true, scopeChanged = false)
        source.autoSnapshot = { id ->
            // 模拟仓库在读取历史快照成功后共享了下架名单，并过滤缓存的最新榜单。
            if (id == 8L) {
                source.cachedBoardValue = board(7, "t2")
                board(8, "t3")
            } else null
        }
        controller.openSnapshot(historyEntry(8, "t3"))
        runCurrent()
        val state = controller.state.value
        assertEquals(listOf("t3"), state.snapshotBoard?.items?.map { it.threadId })
        assertEquals("displayed latest board must obey newly learned hidden list",
            listOf("t2"), (state.panel as HotPanelState.Ready).board.items.map { it.threadId })
    }


    @Test
    fun cancelledRefreshDoesNotSaveOrOverwriteNewerBoard() = controllerTest { source, controller ->
        val firstGate = CompletableDeferred<Result<HotRepository.LatestOutcome>>()
        val secondGate = CompletableDeferred<Result<HotRepository.LatestOutcome>>()
        var call = 0
        source.latestHandler = {
            call++
            val gate = if (call == 1) firstGate else secondGate
            withContext(NonCancellable) { gate.await() }.getOrThrow()
        }
        try {
            controller.refresh()
            runCurrent()
            controller.refresh()
            runCurrent()
            secondGate.complete(
                Result.success(HotRepository.LatestOutcome.Ok(board(9, "new-post"), "new", "2", emptyList()))
            )
            runCurrent()
            assertEquals(listOf("new-post"),
                (controller.state.value.panel as HotPanelState.Ready).board.items.map { it.threadId })
            assertEquals(listOf("new"), source.savedRaws)

            firstGate.complete(
                Result.success(HotRepository.LatestOutcome.Ok(board(8, "old"), "old", "1", emptyList()))
            )
            runCurrent()
            assertEquals(listOf("new-post"),
                (controller.state.value.panel as HotPanelState.Ready).board.items.map { it.threadId })
            assertEquals("cancelled older refresh must not save", listOf("new"), source.savedRaws)
        } finally {
            if (!firstGate.isCompleted) firstGate.complete(Result.failure(RuntimeException("test aborted")))
            if (!secondGate.isCompleted) secondGate.complete(Result.failure(RuntimeException("test aborted")))
        }
    }
}
