package cn.nynu.campusdemo.feature.hot

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * HOT-01 UI 回归：自动复查（进入/回前台/持续可见）、手动刷新、详情保留，以及
 * 今日榜/历史目录/历史期榜单的滚动定位（顶部返回、系统返回、切换历史期从顶部开始）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HotPanelNavigationUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private class FakeHotSource : HotSource {
        var cachedBoardValue: HotBoard? = null
        var cacheFresh = false
        var latest: suspend () -> HotRepository.LatestOutcome = {
            HotRepository.LatestOutcome.Ok(uiBoard(10, "t10"), "{}", "1", emptyList())
        }
        var history = HotRepository.HistoryPage(emptyList(), 0, false)
        var snapshots: Map<Long, HotBoard> = emptyMap()
        var latestCalls = 0
        override suspend fun cachedBoardWithHidden(): HotBoard? = cachedBoardValue
        override suspend fun isCacheFresh(): Boolean = cacheFresh
        override suspend fun fetchLatest(): HotRepository.LatestOutcome {
            latestCalls++
            return latest()
        }
        override suspend fun saveCache(raw: String, hiddenVersion: String, hiddenIds: List<String>) =
            HotCacheChange(false, false)
        override suspend fun fetchHistory(limit: Int, beforeId: Long): HotRepository.HistoryPage = history
        override suspend fun cachedHistory(): Pair<HotRepository.HistoryPage, Long>? = null
        override fun isFresh(savedAt: Long): Boolean = false
        override suspend fun fetchSnapshot(snapshotId: Long): HotBoard? = snapshots[snapshotId]
        override suspend fun clearCache() = Unit
    }

    private fun setPanel(source: HotSource, intervalMs: Long = 60_000L) {
        compose.setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                HotNavigationHarness(source, intervalMs)
            }
        }
    }

    @Composable
    private fun HotNavigationHarness(source: HotSource, intervalMs: Long) {
        val scope = rememberCoroutineScope()
        val controller = androidx.compose.runtime.remember(source, scope) {
            HotController(source, scope, autoRefreshIntervalMs = intervalMs)
        }
        HotPanel(controller = controller, onExit = {})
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

    private fun scrollValue(tag: String): Float =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun longBoard(snapshotId: Long, prefix: String, count: Int): HotBoard =
        uiBoard(snapshotId, *Array(count) { i -> "$prefix${(i + 1).toString().padStart(2, '0')}" })

    @Test
    fun freshCachedBoardIsReplacedByServerBoardWhenReturningToForeground() {
        val a = uiBoard(1, "a1", "a2")
        val b = uiBoard(2, "b1", "b2")
        val c = uiBoard(3, "c1", "c2")
        val source = FakeHotSource().apply {
            cachedBoardValue = a
            cacheFresh = true
            latest = { HotRepository.LatestOutcome.Ok(b, "b", "1", emptyList()) }
        }
        setPanel(source)
        waitForText("Synthetic topic b1")
        assertEquals(1, source.latestCalls)
        assertEquals(0, compose.onAllNodesWithText("Synthetic topic a1").fetchSemanticsNodes().size)

        // 切到后台再回前台：榜单可见时立即复查并显示 C，不需要等定时周期。
        source.latest = { HotRepository.LatestOutcome.Ok(c, "c", "1", emptyList()) }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.waitForIdle()
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitForText("Synthetic topic c1")
        assertEquals(2, source.latestCalls)
        assertEquals(0, compose.onAllNodesWithText("Synthetic topic b1").fetchSemanticsNodes().size)
    }

    @Test
    fun unavailableWithoutCacheRechecksImmediatelyWhenReturningToForeground() {
        val source = FakeHotSource().apply {
            latest = { throw java.io.IOException("synthetic offline before first board") }
        }
        // 用默认 60 秒周期：回前台应立即复查，不依赖定时器到点。
        setPanel(source)
        waitForText("暂无可用热点")
        val callsAfterFailure = source.latestCalls
        assertEquals(1, callsAfterFailure)

        source.latest = { HotRepository.LatestOutcome.Ok(uiBoard(21, "recovered"), "recovered", "1", emptyList()) }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.waitForIdle()
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        // 不点击「重试」：回前台自动恢复并显示榜单。
        waitForTag("hot-list")
        waitForText("Synthetic topic recovered")
        assertTrue("foreground return must recheck unavailable page", source.latestCalls >= callsAfterFailure + 1)
        assertEquals(0, compose.onAllNodesWithText("暂无可用热点").fetchSemanticsNodes().size)
    }

    @Test
    fun manualRefreshButtonFetchesImmediatelyAndUpdatesList() {
        val source = FakeHotSource().apply {
            latest = { HotRepository.LatestOutcome.Ok(uiBoard(10, "t10"), "t10", "1", emptyList()) }
        }
        setPanel(source)
        waitForText("Synthetic topic t10")
        source.latest = { HotRepository.LatestOutcome.Ok(uiBoard(11, "t11"), "t11", "1", emptyList()) }
        compose.onNodeWithText("刷新").performClick()
        waitForText("Synthetic topic t11")
        assertTrue(source.latestCalls >= 2)
    }

    @Test
    fun inFlightAutomaticUpdateDoesNotKickReaderOutOfDetail() {
        val gate = CompletableDeferred<HotRepository.LatestOutcome>()
        val a = uiBoard(1, "a1", "a2")
        val b = uiBoard(2, "b1", "b2")
        val source = FakeHotSource().apply {
            cachedBoardValue = a
            cacheFresh = true
            latest = { gate.await() }
        }
        setPanel(source)
        waitForTag("hot-list")
        compose.onNodeWithTag("hot-row-a2").performClick()
        waitForTag("hot-detail")
        compose.onNodeWithText("Synthetic body a2").assertIsDisplayed()

        // 自动复查在打开详情前已在途；返回的新榜不含 a2，读者仍停留在详情。
        gate.complete(HotRepository.LatestOutcome.Ok(b, "b", "1", emptyList()))
        compose.waitForIdle()
        waitForTag("hot-detail")
        compose.onNodeWithText("Synthetic body a2").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag("hot-list").fetchSemanticsNodes().size)

        // 返回列表后看到的是新榜 B。
        compose.onNodeWithContentDescription("返回").performClick()
        waitForTag("hot-list")
        waitForText("Synthetic topic b1")
    }

    @Test
    fun periodicRecheckShowsServerBoardWhileListStaysVisible() {
        val source = FakeHotSource().apply {
            latest = { HotRepository.LatestOutcome.Ok(uiBoard(10, "t10"), "t10", "1", emptyList()) }
        }
        setPanel(source, intervalMs = 120L)
        waitForText("Synthetic topic t10")
        val before = source.latestCalls
        source.latest = { HotRepository.LatestOutcome.Ok(uiBoard(11, "t11"), "t11", "1", emptyList()) }
        val startedNs = System.nanoTime()
        waitForText("Synthetic topic t11")
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000.0
        assertTrue("periodic recheck should issue another request", source.latestCalls > before)
        println("HOT_UI_LOCAL_FAKE_REFRESH_LATENCY_MS=%.1f intervalMs=120".format(elapsedMs))
        assertEquals(0, compose.onAllNodesWithText("Synthetic topic t10").fetchSemanticsNodes().size)
    }

    @Test
    fun todayListRestoresFirstVisiblePostAndOffsetAfterTopAndSystemBack() {
        val long = longBoard(1, "t", 30)
        val source = FakeHotSource().apply {
            latest = { HotRepository.LatestOutcome.Ok(long, "t", "1", emptyList()) }
        }
        setPanel(source)
        waitForTag("hot-list")
        // 0=hero, 1=heading, 2=t01 … 22=t21
        compose.onNodeWithTag("hot-list-rows").performScrollToIndex(22)
        compose.waitForIdle()
        // 制造非零像素偏移（向下滚约 40px），使首个可见条目仍为 t21 但带偏移。
        compose.onNodeWithTag("hot-list-rows").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 40f) }
        compose.waitForIdle()
        val before = scrollValue("hot-list-rows")
        assertTrue("scroll value should carry pixel offset: $before", before > 22.0f)
        compose.onNodeWithTag("hot-row-t21").performClick()
        waitForTag("hot-detail")
        compose.onNodeWithText("Synthetic body t21").assertIsDisplayed()

        // 顶部返回
        compose.onNodeWithContentDescription("返回").performClick()
        waitForTag("hot-list")
        compose.waitForIdle()
        compose.onNodeWithTag("hot-row-t21").assertIsDisplayed()
        assertEquals(before, scrollValue("hot-list-rows"), 0.01f)

        // 系统返回
        compose.onNodeWithTag("hot-row-t21").performClick()
        waitForTag("hot-detail")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitForTag("hot-list")
        compose.waitForIdle()
        compose.onNodeWithTag("hot-row-t21").assertIsDisplayed()
        assertEquals(before, scrollValue("hot-list-rows"), 0.01f)
    }

    @Test
    fun historyDirectoryAndSnapshotRestoreTheirOwnScrollAndAnotherPeriodStartsAtTop() {
        val firstEntries = (0 until 18).map { index ->
            val id = 200L - index
            HotHistoryEntry(
                snapshotId = id, date = "2026-12-${(28 - index / 2).toString().padStart(2, '0')}",
                slot = if (index % 2 == 0) "morning" else "evening",
                capturedAt = "2026-12-28T09:00:00+08:00",
                top = listOf(HotTopItem(1, "History top $id", "1k", 3)),
                board = longBoard(id, "p$id-", 24),
            )
        }
        val source = FakeHotSource().apply {
            latest = { HotRepository.LatestOutcome.Ok(uiBoard(10, "t10"), "t10", "1", emptyList()) }
            history = HotRepository.HistoryPage(firstEntries, 0, false)
            snapshots = firstEntries.associate { it.snapshotId to it.board!! }
        }
        setPanel(source)
        waitForTag("hot-list")
        compose.onNodeWithText("历史").performClick()
        waitForTag("hot-history")

        val firstTarget = firstEntries[7]
        compose.onNodeWithTag("hot-history-rows").performScrollToNode(hasTestTag("hot-history-entry-${firstTarget.snapshotId}"))
        compose.waitForIdle()
        val historyScroll = scrollValue("hot-history-rows")
        assertTrue("history directory should be scrolled: $historyScroll", historyScroll > 3f)

        // 历史目录 → 某期榜单：从顶部开始
        compose.onNodeWithTag("hot-history-entry-${firstTarget.snapshotId}").performClick()
        waitForTag("hot-snapshot")
        compose.waitForIdle()
        assertEquals(0f, scrollValue("hot-snapshot-rows"), 0.01f)

        // 在该期榜单内滚动到下部并打开详情、再返回：保持该期自己的滚动位置
        compose.onNodeWithTag("hot-snapshot-rows").performScrollToIndex(14)
        compose.waitForIdle()
        val snapshotScroll = scrollValue("hot-snapshot-rows")
        assertTrue("snapshot should be scrolled: $snapshotScroll", snapshotScroll > 5f)
        compose.onNodeWithTag("hot-row-p${firstTarget.snapshotId}-13").performClick()
        waitForTag("hot-detail")
        compose.onNodeWithContentDescription("返回").performClick()
        waitForTag("hot-snapshot")
        compose.waitForIdle()
        compose.onNodeWithTag("hot-row-p${firstTarget.snapshotId}-13").assertIsDisplayed()
        assertEquals(snapshotScroll, scrollValue("hot-snapshot-rows"), 0.01f)

        // 返回历史目录：目录滚动位置保持
        compose.onNodeWithContentDescription("返回").performClick()
        waitForTag("hot-history")
        compose.waitForIdle()
        assertEquals(historyScroll, scrollValue("hot-history-rows"), 0.01f)

        // 切到另一历史期：从顶部开始，不复用上一期的滚动位置
        compose.onNodeWithTag("hot-history-rows").performScrollToNode(hasTestTag("hot-history-entry-${firstEntries[1].snapshotId}"))
        compose.waitForIdle()
        compose.onNodeWithTag("hot-history-entry-${firstEntries[1].snapshotId}").performClick()
        waitForTag("hot-snapshot")
        compose.waitForIdle()
        assertEquals(0f, scrollValue("hot-snapshot-rows"), 0.01f)
        compose.onNodeWithText("Synthetic topic p${firstEntries[1].snapshotId}-01").assertIsDisplayed()
    }
}

private fun uiEntry(id: String, rank: Int): HotEntry = HotEntry(
    rank = rank, rankShow = rank.toString().padStart(2, '0'), threadId = id,
    title = "Synthetic topic $id", excerpt = "Synthetic excerpt $id", cate = "test",
    hotText = "1.0k", hotVal = 1000, likes = 3, commentsCount = 1, views = 20,
    postTime = "18:00", thumb = "", nickname = "synthetic", isAnon = false,
    authorAvatar = "", authorLevel = "", content = "Synthetic body $id",
    images = emptyList(), detailPostTime = "18:00", shortUrl = "",
    detailViews = 20, detailLikes = 3, commentTotal = 1,
    comments = listOf(HotComment("c1", "synthetic", "", "Synthetic comment", "18:01", 1, false, false, emptyList())),
)

private fun uiBoard(snapshotId: Long, vararg ids: String): HotBoard = HotBoard(
    updatedAt = "2026-12-27 18:00", source = "synthetic", date = "2026-12-27", slot = "evening",
    capturedAt = "2026-12-27T18:00:00+08:00", contentScope = "full", snapshotId = snapshotId,
    items = ids.mapIndexed { index, id -> uiEntry(id, index + 1) },
)
