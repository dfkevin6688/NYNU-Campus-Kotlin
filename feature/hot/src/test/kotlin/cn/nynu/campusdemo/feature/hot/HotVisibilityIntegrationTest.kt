package cn.nynu.campusdemo.feature.hot

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real repository core + real controller. Only storage, responses and hand-off timing are faked. */
class HotVisibilityIntegrationTest {
    @Test fun rejectedOldCommitCannotRepublishHiddenPost() = verifyVisibility(commitFirst = false)

    @Test fun acceptedCommitWithDelayedCallbackCannotRepublishHiddenPost() = verifyVisibility(commitFirst = true)

    @Test
    fun latestViewReadBeforeHiddenChangeIsRecheckedAtPublication() {
        val source = TimedSource(commitFirst = true, delayLatestRead = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = HotController(source, scope)
        fun visibleIds() = (controller.state.value.panel as HotPanelState.Ready).board.items.map { it.threadId }

        try {
            controller.restore(HotNavigation(historyOpen = true, snapshotId = 8L))
            controller.start()
            source.releaseLatest.complete(Unit)
            assertTrue(source.latestReadPending)
            assertEquals(listOf("t1", "t2"), visibleIds())

            source.hideFirstPost = true
            source.releaseSnapshot.complete(Unit)
            assertEquals(listOf("t2"), visibleIds())

            source.releaseLatestRead.complete(Unit)
            assertFalse(controller.state.value.refreshing)
            assertEquals(listOf("t2"), visibleIds())
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    private fun verifyVisibility(commitFirst: Boolean) {
        val source = TimedSource(commitFirst)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = HotController(source, scope)
        fun visibleIds() = (controller.state.value.panel as HotPanelState.Ready).board.items.map { it.threadId }
        try {
            controller.restore(HotNavigation(historyOpen = true, snapshotId = 8L))
            controller.start()
            assertTrue(source.pending)
            assertEquals(listOf("t1", "t2"), visibleIds())

            source.hideFirstPost = true
            source.releaseSnapshot.complete(Unit)
            assertEquals(listOf("t2"), controller.state.value.snapshotBoard?.items?.map { it.threadId })
            assertEquals(listOf("t2"), visibleIds())

            source.releaseLatest.complete(Unit)
            controller.closeSnapshot()
            controller.closeHistory()
            assertEquals(commitFirst, source.accepted)
            assertEquals(listOf("t2"), source.cachedIds())
            assertFalse(controller.state.value.refreshing)
            assertEquals("A delayed callback must not resurrect t1 or drop t2", listOf("t2"), visibleIds())
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    private class TimedSource(
        private val commitFirst: Boolean,
        private val delayLatestRead: Boolean = false,
    ) : HotSource {
        private val core = HotRepositoryCore(now = { 1L })
        private val store = FakeHotCacheStore()
        val releaseSnapshot = CompletableDeferred<Unit>()
        val releaseLatest = CompletableDeferred<Unit>()
        val releaseLatestRead = CompletableDeferred<Unit>()
        var latestReadPending = false
            private set
        var hideFirstPost = false
        var pending = false
        var accepted: Boolean? = null
        private fun get(path: String): Pair<Int, String> {
            val id = path.substringAfter("snapshot=", "9")
            return 200 to when {
                path.endsWith("/hidden") && hideFirstPost -> """{"version":"2","threadIds":["t1"]}"""
                path.endsWith("/hidden") -> """{"version":"1","threadIds":[]}"""
                else -> """{"snapshotId":$id,"items":[{"threadId":"t1","title":"first"},{"threadId":"t2","title":"second"}]}"""
            }
        }

        init {
            val initial = core.fetchLatest(store, ::get) as HotRepository.LatestOutcome.Ok
            check(core.saveCache(store, initial).applied)
        }

        fun cachedIds() = core.cachedBoardWithHidden(store)?.items?.map { it.threadId }
        override suspend fun cachedBoardWithHidden() = core.cachedBoardWithHidden(store)
        override suspend fun isCacheFresh() = false
        override suspend fun readLatestForDisplay(
            outcome: HotRepository.LatestOutcome.Ok?,
            save: HotCacheChange?,
        ): HotLatestRead {
            val read = core.readLatestForDisplay(store, outcome.takeIf { save == null })
            if (delayLatestRead && outcome != null) {
                latestReadPending = true
                releaseLatestRead.await()
            }
            return read
        }
        override suspend fun fetchLatest() = core.fetchLatest(store, ::get)
        override suspend fun saveLatest(outcome: HotRepository.LatestOutcome.Ok): HotCacheChange {
            pending = true
            val result = if (commitFirst) core.saveCache(store, outcome) else null
            releaseLatest.await()
            return (result ?: core.saveCache(store, outcome)).also { accepted = it.applied }
        }

        override suspend fun fetchSnapshotWithChange(snapshotId: Long): HotSnapshotOutcome {
            releaseSnapshot.await()
            return core.fetchSnapshotOutcome(store, snapshotId, ::get)
        }

        override suspend fun saveCache(raw: String, hiddenVersion: String, hiddenIds: List<String>): HotCacheChange =
            error("Use the versioned path")
        override suspend fun fetchSnapshot(snapshotId: Long): HotBoard? = error("Use the versioned path")
        override suspend fun cachedHistory(): Pair<HotRepository.HistoryPage, Long>? = null
        override suspend fun fetchHistory(limit: Int, beforeId: Long) = HotRepository.HistoryPage(emptyList(), 0, false)
        override fun isFresh(savedAt: Long) = false
        override suspend fun clearCache() = core.clearCache(store)
    }

}
