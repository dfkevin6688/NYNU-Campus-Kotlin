package cn.nynu.campusdemo.feature.hot

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * P2-03 第一批热点 UI 回归：Robolectric + Compose UI Test + 合成 HotSource。
 * 不读取真实缓存、不访问网络、不依赖固定像素坐标或 sleep；异步等待使用语义节点轮询。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HotPanelUiTest {
    @get:Rule
    val compose = createComposeRule()

    private class FakeHotSource : HotSource {
        var cachedBoardValue: HotBoard? = null
        var cacheFresh = false
        var latest: HotRepository.LatestOutcome = HotRepository.LatestOutcome.Ok(sampleBoard(8, "t8"), "{}", "1", emptyList())
        var latestFailures = 0
        var latestCalls = 0
        var history = HotRepository.HistoryPage(emptyList(), 0, false)
        var snapshot: HotBoard? = null
        override suspend fun cachedBoardWithHidden(): HotBoard? = cachedBoardValue
        override suspend fun isCacheFresh(): Boolean = cacheFresh
        override suspend fun fetchLatest(): HotRepository.LatestOutcome {
            latestCalls++
            if (latestFailures > 0) {
                latestFailures--
                throw java.io.IOException("synthetic network failure")
            }
            return latest
        }
        override suspend fun saveCache(raw: String, hiddenVersion: String, hiddenIds: List<String>) =
            HotCacheChange(false, false)
        override suspend fun fetchHistory(limit: Int, beforeId: Long): HotRepository.HistoryPage = history
        override suspend fun cachedHistory(): Pair<HotRepository.HistoryPage, Long>? = null
        override fun isFresh(savedAt: Long): Boolean = false
        override suspend fun fetchSnapshot(snapshotId: Long): HotBoard? = snapshot
        override suspend fun clearCache() = Unit
    }

    private fun setPanel(
        source: FakeHotSource,
        dark: Boolean = false,
        onExit: () -> Unit = {},
        intervalMs: Long = HOT_AUTO_REFRESH_INTERVAL_MS,
    ) {
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                HotTestHarness(source, onExit, intervalMs)
            }
        }
    }

    @Composable
    private fun HotTestHarness(source: HotSource, onExit: () -> Unit, intervalMs: Long) {
        val scope = rememberCoroutineScope()
        val controller = androidx.compose.runtime.remember(source, scope) {
            HotController(source, scope, autoRefreshIntervalMs = intervalMs)
        }
        HotPanel(controller = controller, onExit = onExit)
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun latestBoard_opensDetail_andBackReturnsToList() {
        val source = FakeHotSource()
        setPanel(source)
        waitForTag("hot-list")
        compose.onNodeWithText("Synthetic topic t8").assertIsDisplayed()
        compose.onNodeWithTag("hot-row-t8").performClick()
        waitForTag("hot-detail")
        compose.onNodeWithText("Synthetic body t8").assertExists()
        compose.onNodeWithContentDescription("返回").performClick()
        waitForTag("hot-list")
        compose.onNodeWithTag("hot-list").assertIsDisplayed()
    }

    @Test
    fun summaryMode_detailHidesBodyAndShowsSummaryNotice() {
        val summary = sampleBoard(9, "s1", scope = "summary")
        val source = FakeHotSource().apply {
            latest = HotRepository.LatestOutcome.Ok(summary, "{}", "1", emptyList())
        }
        setPanel(source)
        waitForTag("hot-list")
        compose.onNodeWithTag("hot-row-s1").performClick()
        waitForTag("hot-detail")
        compose.onNodeWithText("仅展示榜单摘要").assertExists()
        assertEquals(0, compose.onAllNodesWithText("Synthetic body s1").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Synthetic comment").fetchSemanticsNodes().size)
    }

    @Test
    fun history_switchesSnapshots_andShowsHistoricalNotice() {
        val oldBoard = sampleBoard(102, "old").copy(date = "2026-12-25", slot = "morning")
        val oldEntry = HotHistoryEntry(
            snapshotId = 102, date = "2026-12-25", slot = "morning", capturedAt = "2026-12-25T09:00:00+08:00",
            top = listOf(HotTopItem(1, "Old topic old", "100", 3)), board = oldBoard,
        )
        val source = FakeHotSource().apply {
            history = HotRepository.HistoryPage(listOf(oldEntry), 0, false)
            snapshot = oldBoard
        }
        setPanel(source)
        waitForTag("hot-list")
        compose.onNodeWithText("历史").performClick()
        waitForTag("hot-history")
        compose.onNodeWithText("Old topic old").assertExists()
        compose.onNodeWithTag("hot-history-entry-102").performClick()
        waitForTag("hot-snapshot")
        compose.onNodeWithTag("hot-snapshot").assertIsDisplayed()
        compose.onNodeWithText("Synthetic topic old").assertExists()
        compose.onAllNodesWithText("历史快照", substring = true).fetchSemanticsNodes().isNotEmpty().let(::assert)
        assertEquals(0, compose.onAllNodesWithText("Synthetic topic t8").fetchSemanticsNodes().size)
    }

    @Test
    fun disabledState_hidesContent() {
        val source = FakeHotSource().apply { latest = HotRepository.LatestOutcome.Disabled }
        setPanel(source)
        waitForTag("hot-unavailable")
        compose.onNodeWithText("热点内容暂不可用").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag("hot-list").fetchSemanticsNodes().size)
    }

    @Test
    fun networkFailure_showsRecovery_andRetryLoadsBoard() {
        val source = FakeHotSource().apply { latestFailures = 1 }
        setPanel(source)
        waitForText("暂无可用热点")
        compose.onAllNodesWithText("重试")[0].performClick()
        waitForTag("hot-list")
        compose.onNodeWithText("Synthetic topic t8").assertIsDisplayed()
    }

    @Test
    fun networkFailureWithoutCache_recoversAutomaticallyWhileStayingOnPage() {
        val source = FakeHotSource().apply { latestFailures = 1 }
        setPanel(source, intervalMs = 120L)
        waitForText("暂无可用热点")
        // 不点击「重试」：停留在本页，按自动复查节奏静默恢复并显示榜单。
        waitForTag("hot-list")
        compose.onNodeWithText("Synthetic topic t8").assertIsDisplayed()
        assertTrue("automatic recovery should fetch again", source.latestCalls >= 2)
        assertEquals(0, compose.onAllNodesWithText("暂无可用热点").fetchSemanticsNodes().size)
    }

    @Test
    fun cachedBoard_isShownWithOfflineNote_whenServerUnavailable() {
        val cached = sampleBoard(7, "cached")
        val source = FakeHotSource().apply {
            cachedBoardValue = cached
            cacheFresh = false
            latest = HotRepository.LatestOutcome.Unavailable
        }
        setPanel(source)
        waitForTag("hot-list")
        compose.onNodeWithText("Synthetic topic cached").assertIsDisplayed()
        waitForText("离线缓存")
    }

    @Test
    fun darkTheme_rendersSameSemanticContent() {
        val source = FakeHotSource()
        setPanel(source, dark = true)
        waitForTag("hot-list")
        compose.onNodeWithText("Synthetic topic t8").assertIsDisplayed()
    }

    @Test
    fun freshCachedBoardAIsReplacedByServerBoardBOnEntry() {
        val source = FakeHotSource().apply {
            cachedBoardValue = sampleBoard(7, "a1", "a2")
            cacheFresh = true
            latest = HotRepository.LatestOutcome.Ok(sampleBoard(8, "b1", "b2"), "b", "1", emptyList())
        }
        setPanel(source)
        waitForText("Synthetic topic b1")
        assertEquals(0, compose.onAllNodesWithText("Synthetic topic a1").fetchSemanticsNodes().size)
        assertEquals(
            "fresh cache must not show offline note",
            0,
            compose.onAllNodesWithText("离线缓存", substring = true).fetchSemanticsNodes().size,
        )
    }
}

private fun sampleEntry(id: String, rank: Int, scope: String): HotEntry = HotEntry(
    rank = rank, rankShow = rank.toString().padStart(2, '0'), threadId = id,
    title = "Synthetic topic $id", excerpt = "Synthetic excerpt $id", cate = "test",
    hotText = "1.0k", hotVal = 1000, likes = 3, commentsCount = 1, views = 20,
    postTime = "18:00", thumb = "", nickname = "synthetic", isAnon = false,
    authorAvatar = "", authorLevel = "", content = if (scope == "summary") "" else "Synthetic body $id",
    images = emptyList(), detailPostTime = "18:00", shortUrl = "",
    detailViews = 20, detailLikes = 3, commentTotal = 1,
    comments = if (scope == "summary") emptyList() else listOf(
        HotComment("c1", "synthetic", "", "Synthetic comment", "18:01", 1, false, false, emptyList()),
    ),
)

private fun sampleBoard(snapshotId: Long, vararg ids: String, scope: String = "full"): HotBoard = HotBoard(
    updatedAt = "2026-12-27 18:00", source = "synthetic", date = "2026-12-27", slot = "evening",
    capturedAt = "2026-12-27T18:00:00+08:00", contentScope = scope, snapshotId = snapshotId,
    items = ids.mapIndexed { index, id -> sampleEntry(id, index + 1, scope) },
)
