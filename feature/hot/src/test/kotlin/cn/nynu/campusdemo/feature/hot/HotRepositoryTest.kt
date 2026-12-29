package cn.nynu.campusdemo.feature.hot

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 热点仓库缓存一致性回归：使用纯 JVM 假存储/假 HTTP，不依赖 Android 运行时与真实网络。
 */
class HotRepositoryTest {

    private class FakeServer {
        var hiddenVersion = "1"
        var hiddenIds: List<String> = emptyList()
        var hiddenError = false
        var disabled = false
        var scope = "full"
        var latestId = 7L
        val snapshots = linkedMapOf(
            7L to listOf("t1", "t2"),
            8L to listOf("t3"),
        )
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())

        private fun boardJson(id: Long, snapshotScope: String, items: List<String>): String {
            val arr = JSONArray()
            items.forEachIndexed { index, tid ->
                val content = if (snapshotScope == "summary") "" else "body-$tid"
                arr.put(
                    JSONObject()
                        .put("rank", index + 1)
                        .put("threadId", tid)
                        .put("title", "Title $tid")
                        .put("detail", JSONObject().put("content", content).put("images", JSONArray()))
                        .put("comments", JSONArray())
                )
            }
            return JSONObject()
                .put("snapshotId", id)
                .put("date", "2026-12-27")
                .put("slot", "evening")
                .put("contentScope", snapshotScope)
                .put("items", arr)
                .toString()
        }

        fun snapshotBody(id: Long, applyHidden: Boolean = true): String {
            val raw = snapshots[id] ?: return JSONObject().put("error", "snapshot_not_found").toString()
            val visible = if (applyHidden) raw.filter { it !in hiddenIds } else raw
            return boardJson(id, scope, visible)
        }

        fun latestBody(): String {
            val raw = snapshots[latestId] ?: emptyList()
            return boardJson(latestId, scope, raw.filter { it !in hiddenIds })
        }

        fun get(path: String): Pair<Int, String> {
            requests.add(path)
            if (disabled) return 404 to """{"error":"hot_disabled"}"""
            return when {
                path == "/v1/hot/hidden" -> if (hiddenError) {
                    503 to """{"error":"hot_unavailable"}"""
                } else {
                    200 to JSONObject().put("version", hiddenVersion).put("threadIds", JSONArray(hiddenIds)).toString()
                }
                path == "/v1/hot/topics" -> 200 to latestBody()
                path.startsWith("/v1/hot/topics?snapshot=") -> {
                    val id = path.substringAfter("snapshot=").toLong()
                    if (snapshots.containsKey(id)) 200 to snapshotBody(id) else 404 to """{"error":"snapshot_not_found"}"""
                }
                path.startsWith("/v1/hot/history") -> {
                    val entries = JSONArray()
                    snapshots.keys.forEach { id ->
                        entries.put(
                            JSONObject()
                                .put("snapshotId", id)
                                .put("date", "2026-12-27")
                                .put("slot", "evening")
                                .put("capturedAt", "2026-12-27T18:00:00+08:00")
                                .put("top", JSONArray().put(
                                    JSONObject().put("rank", 1).put("title", "Title").put("hotText", "1").put("commentsCount", 0)
                                ))
                        )
                    }
                    200 to JSONObject().put("snapshots", entries).put("nextBeforeId", 0).put("hasMore", false).toString()
                }
                else -> 404 to """{"error":"not_found"}"""
            }
        }
    }

    private fun core(capacity: Int = 16): HotRepositoryCore =
        HotRepositoryCore(snapshotCapacity = capacity, now = { 1_000_000L })

    private fun latestOk(core: HotRepositoryCore, store: FakeHotCacheStore, server: FakeServer): HotRepository.LatestOutcome.Ok {
        val outcome = core.fetchLatest(store) { server.get(it) }
        assertTrue("expected Ok but was $outcome", outcome is HotRepository.LatestOutcome.Ok)
        return outcome as HotRepository.LatestOutcome.Ok
    }

    private fun snapshotRequestCount(server: FakeServer, id: Long): Int =
        server.requests.count { it == "/v1/hot/topics?snapshot=$id" }

    @Test
    fun cachedHistorySnapshotDropsHiddenThreadAfterHiddenListUpdate() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()

        val first = core.fetchSnapshot(store, 7) { server.get(it) }!!
        assertEquals(listOf("t1", "t2"), first.items.map { it.threadId })

        // 管理员下架 t1，客户端成功获取最新一期与新版名单并保存缓存。
        server.hiddenVersion = "2"
        server.hiddenIds = listOf("t1")
        val latest = latestOk(core, store, server)
        assertEquals(listOf("t2"), latest.board.items.map { it.threadId })
        val change = core.saveCache(store, latest)
        assertTrue(change.hiddenChanged)
        assertEquals(setOf("t1"), core.cachedHiddenIds(store))
        assertEquals("2", core.cachedHiddenVersion(store))

        val after = core.fetchSnapshot(store, 7) { server.get(it) }!!
        assertEquals(listOf("t2"), after.items.map { it.threadId })
        assertEquals("cache must be invalidated and refetched", 2, snapshotRequestCount(server, 7))
    }

    @Test
    fun hiddenChangeInvalidatesHistoryFirstPageCacheAndLatestCacheUsesNewList() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()

        core.fetchHistory(store) { server.get(it) }
        assertNotNull(core.cachedHistory(store))
        val latest = latestOk(core, store, server)
        core.saveCache(store, latest)
        assertNull("saving latest still refreshes history cache as before", core.cachedHistory(store))

        core.fetchHistory(store) { server.get(it) }
        assertNotNull(core.cachedHistory(store))
        server.hiddenVersion = "2"
        server.hiddenIds = listOf("t1", "t2")
        val updated = latestOk(core, store, server)
        val change = core.saveCache(store, updated)
        assertTrue(change.hiddenChanged)
        assertNull("history first-page cache must be invalidated with hidden change", core.cachedHistory(store))
        val cachedLatest = core.cachedBoardWithHidden(store)!!
        assertTrue("latest cache must also apply the new hidden list", cachedLatest.items.isEmpty())
    }

    @Test
    fun batchHideAndEmptyListUpdateAreAppliedWithoutStaleContent() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        server.snapshots[7L] = listOf("t1", "t2", "t3")
        val core = core()

        val first = core.fetchSnapshot(store, 7) { server.get(it) }!!
        assertEquals(listOf("t1", "t2", "t3"), first.items.map { it.threadId })

        server.hiddenVersion = "2"
        server.hiddenIds = listOf("t1", "t2")
        val batch = latestOk(core, store, server)
        assertTrue(core.saveCache(store, batch).hiddenChanged)
        assertEquals(listOf("t3"),
            core.fetchSnapshot(store, 7) { server.get(it) }!!.items.map { it.threadId })

        server.hiddenVersion = "3"
        server.hiddenIds = emptyList()
        val cleared = latestOk(core, store, server)
        assertEquals(listOf("t1", "t2", "t3"), cleared.board.items.map { it.threadId })
        assertTrue(core.saveCache(store, cleared).hiddenChanged)
        assertEquals(listOf("t1", "t2", "t3"),
            core.fetchSnapshot(store, 7) { server.get(it) }!!.items.map { it.threadId })
    }

    @Test
    fun unhideRefetchesRestoredContentInsteadOfKeepingFilteredMemory() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()

        // 在已下架状态下首次读取：服务端快照本身不含 t1，内存保存的是过滤后的结果。
        server.hiddenVersion = "1"
        server.hiddenIds = listOf("t1")
        val initial = latestOk(core, store, server)
        core.saveCache(store, initial)
        assertEquals(listOf("t2"),
            core.fetchSnapshot(store, 7) { server.get(it) }!!.items.map { it.threadId })

        // 解除下架后重新获取并保存，历史快照必须重新拿到恢复的 t1。
        server.hiddenVersion = "2"
        server.hiddenIds = emptyList()
        val restored = latestOk(core, store, server)
        assertEquals(listOf("t1", "t2"), restored.board.items.map { it.threadId })
        assertTrue(core.saveCache(store, restored).hiddenChanged)
        val after = core.fetchSnapshot(store, 7) { server.get(it) }!!
        assertEquals(listOf("t1", "t2"), after.items.map { it.threadId })
    }

    @Test
    fun hiddenVersionChangeWithSameIdsInvalidatesCache() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()
        val first = latestOk(core, store, server)
        core.saveCache(store, first)
        core.fetchSnapshot(store, 7) { server.get(it) }
        assertEquals(1, snapshotRequestCount(server, 7))

        val second = latestOk(core, store, server) // 同一 hiddenVersion/ids/scope
        val unchanged = core.saveCache(store, second)
        assertFalse(unchanged.changed)
        core.fetchSnapshot(store, 7) { server.get(it) }
        assertEquals("unchanged list keeps snapshot memory hit", 1, snapshotRequestCount(server, 7))

        server.hiddenVersion = "9" // 版本变化，ids 仍为空
        val third = latestOk(core, store, server)
        val changed = core.saveCache(store, third)
        assertTrue(changed.hiddenChanged)
        core.fetchSnapshot(store, 7) { server.get(it) }
        assertEquals("version change must invalidate memory snapshot", 2, snapshotRequestCount(server, 7))
    }

    @Test
    fun hiddenRequestFailureKeepsExistingValidListAndVersion() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()
        server.hiddenVersion = "2"
        server.hiddenIds = listOf("t1")
        val initial = latestOk(core, store, server)
        core.saveCache(store, initial)

        server.hiddenError = true
        val fallback = latestOk(core, store, server)
        assertEquals("2", fallback.hiddenVersion)
        assertEquals(listOf("t1"), fallback.hiddenIds)
        val change = core.saveCache(store, fallback)
        assertFalse(change.hiddenChanged)
        assertEquals(setOf("t1"), core.cachedHiddenIds(store))
        assertEquals("2", core.cachedHiddenVersion(store))

        // 新历史快照读取时下架接口仍失败，但应沿用已保存的有效名单过滤。
        server.snapshots[9L] = listOf("t1", "t2")
        val nine = core.fetchSnapshot(store, 9) { server.get(it) }!!
        assertEquals(listOf("t2"), nine.items.map { it.threadId })
        assertEquals("2", core.cachedHiddenVersion(store))
    }

    @Test
    fun staleSnapshotResponseAfterHiddenSaveIsDiscardedAndDoesNotPolluteCache() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()
        val oldBody = server.snapshotBody(7, applyHidden = false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val getter: (String) -> Pair<Int, String> = { path ->
            if (path == "/v1/hot/topics?snapshot=7") {
                server.requests.add(path)
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                200 to oldBody
            } else {
                server.get(path)
            }
        }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val oldRequest = pool.submit(Callable { core.fetchSnapshot(store, 7, getter) })
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            server.hiddenVersion = "2"
            server.hiddenIds = listOf("t1")
            val latest = latestOk(core, store, server)
            assertTrue(core.saveCache(store, latest).hiddenChanged)
            release.countDown()
            assertNull("stale in-flight result must be discarded", oldRequest.get(5, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(0, core.snapshotMemorySize())
        val next = core.fetchSnapshot(store, 7) { server.get(it) }!!
        assertEquals(listOf("t2"), next.items.map { it.threadId })
    }

    @Test
    fun requestInFlightDuringClearCacheCannotRestoreOldContent() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()
        val oldBody = server.snapshotBody(7, applyHidden = false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val getter: (String) -> Pair<Int, String> = { path ->
            if (path == "/v1/hot/topics?snapshot=7") {
                server.requests.add(path)
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                200 to oldBody
            } else {
                server.get(path)
            }
        }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val oldRequest = pool.submit(Callable { core.fetchSnapshot(store, 7, getter) })
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            core.clearCache(store)
            release.countDown()
            assertNull(oldRequest.get(5, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(0, core.snapshotMemorySize())
        assertTrue("prefs must stay cleared", store.values.isEmpty())
        assertNull(core.cachedHistory(store))
        val fresh = core.fetchSnapshot(store, 7) { server.get(it) }!!
        assertEquals(listOf("t1", "t2"), fresh.items.map { it.threadId })
        assertEquals(2, snapshotRequestCount(server, 7))
    }

    @Test
    fun serviceDisabledClearsAllCachesAndDiscardsLateSnapshot() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        server.snapshots[2L] = listOf("t2")
        val core = core()
        val initial = latestOk(core, store, server)
        core.saveCache(store, initial)
        core.fetchHistory(store) { server.get(it) }
        core.fetchSnapshot(store, 2) { server.get(it) }
        assertNotNull(core.cachedHistory(store))
        assertEquals(1, core.snapshotMemorySize())

        val oldBody = server.snapshotBody(7, applyHidden = false)
        val oldHidden = 200 to """{"version":"1","threadIds":[]}"""
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val getter: (String) -> Pair<Int, String> = { path ->
            when (path) {
                "/v1/hot/topics?snapshot=7" -> {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    200 to oldBody
                }
                "/v1/hot/hidden" -> oldHidden
                else -> server.get(path)
            }
        }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val oldRequest = pool.submit(Callable { core.fetchSnapshot(store, 7, getter) })
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            server.disabled = true
            val outcome = core.fetchLatest(store) { server.get(it) }
            assertTrue(outcome is HotRepository.LatestOutcome.Disabled)
            release.countDown()
            assertNull(oldRequest.get(5, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(0, core.snapshotMemorySize())
        assertTrue(store.values.isEmpty())
        assertNull(core.cachedHistory(store))
        assertNull(core.loadCachedBoard(store))
        assertTrue(core.cachedHiddenIds(store).isEmpty())

        try {
            core.fetchSnapshot(store, 2) { server.get(it) }
            fail("disabled server must throw HotDisabledException")
        } catch (_: HotDisabledException) {
        }
        try {
            core.fetchHistory(store) { server.get(it) }
            fail("disabled server must throw HotDisabledException for history")
        } catch (_: HotDisabledException) {
        }
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun summaryModeSwitchDropsCachedFullSnapshotContent() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()
        val full = latestOk(core, store, server)
        assertFalse(core.saveCache(store, full).scopeChanged)
        val before = core.fetchSnapshot(store, 7) { server.get(it) }!!
        assertEquals("full", before.contentScope)
        assertEquals("body-t1", before.items.first { it.threadId == "t1" }.content)

        server.scope = "summary"
        val summary = latestOk(core, store, server)
        assertEquals("summary", summary.board.contentScope)
        val change = core.saveCache(store, summary)
        assertTrue(change.scopeChanged)
        assertFalse(change.hiddenChanged)

        val after = core.fetchSnapshot(store, 7) { server.get(it) }!!
        assertEquals("summary", after.contentScope)
        assertTrue(after.items.all { it.content.isEmpty() })
        assertEquals("summary", core.cachedBoardWithHidden(store)!!.contentScope)
        assertTrue(core.cachedBoardWithHidden(store)!!.items.all { it.content.isEmpty() })
        assertEquals(2, snapshotRequestCount(server, 7))
    }

    @Test
    fun snapshotMemoryIsBoundedLruWithAccessOrderEviction() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        for (id in 1L..5L) server.snapshots[id] = listOf("t$id")
        val core = core(capacity = 3)

        for (id in 1L..3L) core.fetchSnapshot(store, id) { server.get(it) }
        assertEquals(3, core.snapshotMemorySize())

        // 命中 1 后，最久未访问变为 2。
        core.fetchSnapshot(store, 1) { server.get(it) }
        assertEquals(1, snapshotRequestCount(server, 1))

        core.fetchSnapshot(store, 4) { server.get(it) }
        core.fetchSnapshot(store, 2) { server.get(it) }
        assertEquals("snapshot 2 must have been evicted as LRU", 2, snapshotRequestCount(server, 2))
        assertEquals("snapshot 1 stays cached", 1, snapshotRequestCount(server, 1))
        assertEquals(3, core.snapshotMemorySize())

        // 再次命中 1 刷新新旧顺序（当前最旧为 4）；加载 3 应淘汰 4 而不是 1。
        core.fetchSnapshot(store, 1) { server.get(it) }
        assertEquals(1, snapshotRequestCount(server, 1))
        core.fetchSnapshot(store, 3) { server.get(it) }
        assertEquals(2, snapshotRequestCount(server, 3))
        assertEquals(1, snapshotRequestCount(server, 1))
        core.fetchSnapshot(store, 4) { server.get(it) }
        assertEquals("snapshot 4 must be evicted after 1 was refreshed", 2, snapshotRequestCount(server, 4))
        assertEquals(3, core.snapshotMemorySize())
    }

    @Test
    fun unchangedStateHitsSnapshotCacheWithoutExtraRequests() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()
        val latest = latestOk(core, store, server)
        core.saveCache(store, latest)
        val first = core.fetchSnapshot(store, 7) { server.get(it) }!!
        assertEquals(listOf("t1", "t2"), first.items.map { it.threadId })
        val afterFirst = server.requests.size

        val second = core.fetchSnapshot(store, 7) { server.get(it) }!!
        assertEquals(first, second)
        assertEquals("memory cache hit must not issue network requests", afterFirst, server.requests.size)

        val same = latestOk(core, store, server)
        assertFalse(core.saveCache(store, same).changed)
        val third = core.fetchSnapshot(store, 7) { server.get(it) }!!
        assertEquals(first, third)
        assertEquals("unchanged saveCache must keep snapshot memory cache", afterFirst + 2, server.requests.size)
        // latestOk 本身发起了 topics/hidden 两个请求，之后快照命中不再新增请求。
        core.fetchSnapshot(store, 7) { server.get(it) }
        assertEquals(afterFirst + 2, server.requests.size)
    }


    @Test
    fun openingAnotherSnapshotAppliesNewHiddenListToCachedSnapshotAndLatestWithoutRefreshingLatestTimestamp() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        var clock = 1_000_000L
        val core = HotRepositoryCore(snapshotCapacity = 16, now = { clock })
        server.snapshots[8L] = listOf("t1", "t3")

        val initial = latestOk(core, store, server)
        core.saveCache(store, initial)
        val savedAt = clock
        assertEquals(listOf("t1", "t2"),
            core.fetchSnapshot(store, 7) { server.get(it) }!!.items.map { it.threadId })
        val requestsForSeven = snapshotRequestCount(server, 7)

        // 管理员下架 t1；用户只打开第 8 期，并未刷新首页。
        clock = 2_000_000L
        server.hiddenVersion = "2"
        server.hiddenIds = listOf("t1")
        val eight = core.fetchSnapshot(store, 8) { server.get(it) }!!
        assertEquals(listOf("t3"), eight.items.map { it.threadId })
        assertEquals("2", core.cachedHiddenVersion(store))
        assertEquals(setOf("t1"), core.cachedHiddenIds(store))
        assertEquals("hidden refresh must not rewrite latest savedAt", savedAt, core.cacheSavedAt(store))
        val cachedLatest = core.cachedBoardWithHidden(store)!!
        assertEquals(listOf("t2"), cachedLatest.items.map { it.threadId })

        val revisitSeven = core.fetchSnapshot(store, 7) { server.get(it) }!!
        assertEquals(listOf("t2"), revisitSeven.items.map { it.threadId })
        assertTrue("old snapshot must not be served from memory after hidden change",
            snapshotRequestCount(server, 7) > requestsForSeven)
    }

    @Test
    fun snapshotHiddenReadSharesSuccessfulEmptyListButKeepsStoredListOnFailure() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        server.snapshots[8L] = listOf("t1", "t2", "t3")
        server.snapshots[9L] = listOf("t1", "t2")
        val core = core()

        server.hiddenVersion = "2"
        server.hiddenIds = listOf("t1")
        assertEquals(listOf("t2"),
            core.fetchSnapshot(store, 7) { server.get(it) }!!.items.map { it.threadId })
        assertEquals("2", core.cachedHiddenVersion(store))
        assertEquals(setOf("t1"), core.cachedHiddenIds(store))

        server.hiddenError = true
        assertEquals(listOf("t2", "t3"),
            core.fetchSnapshot(store, 8) { server.get(it) }!!.items.map { it.threadId })
        assertEquals("failed hidden read must keep version", "2", core.cachedHiddenVersion(store))
        assertEquals(setOf("t1"), core.cachedHiddenIds(store))

        // 成功返回的空名单（即使 version 为空串）是有效状态，必须区别于获取失败。
        server.hiddenError = false
        server.hiddenVersion = ""
        server.hiddenIds = emptyList()
        assertEquals(listOf("t1", "t2"),
            core.fetchSnapshot(store, 9) { server.get(it) }!!.items.map { it.threadId })
        assertEquals("", core.cachedHiddenVersion(store))
        assertTrue(core.cachedHiddenIds(store).isEmpty())
        assertEquals(listOf("t1", "t2"),
            core.fetchSnapshot(store, 7) { server.get(it) }!!.items.map { it.threadId })
    }

    @Test
    fun refreshingHiddenViaLatestSharesListWithoutTouchingOldHomepageTimestamp() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        var clock = 1_000_000L
        val core = HotRepositoryCore(snapshotCapacity = 16, now = { clock })
        val initial = latestOk(core, store, server)
        core.saveCache(store, initial)
        val savedAt = clock
        assertEquals(listOf("t1", "t2"),
            core.cachedBoardWithHidden(store)!!.items.map { it.threadId })

        clock = 2_000_000L
        server.hiddenVersion = "2"
        server.hiddenIds = listOf("t1")
        val refreshed = latestOk(core, store, server)
        assertEquals(listOf("t2"), refreshed.board.items.map { it.threadId })
        assertEquals("2", core.cachedHiddenVersion(store))
        assertEquals(setOf("t1"), core.cachedHiddenIds(store))
        assertEquals("refreshing hidden only must keep old latest savedAt", savedAt, core.cacheSavedAt(store))
        assertEquals(listOf("t2"),
            core.cachedBoardWithHidden(store)!!.items.map { it.threadId })
    }

    @Test
    fun delayedOlderLatestOutcomeCannotOverwriteNewerHiddenState() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()
        server.hiddenVersion = "1"
        server.hiddenIds = emptyList()
        val old = latestOk(core, store, server)
        server.hiddenVersion = "2"
        server.hiddenIds = listOf("t1")
        val newer = latestOk(core, store, server)

        assertTrue(core.saveCache(store, newer).applied)
        assertFalse("stale commit must be rejected", core.saveCache(store, old).applied)

        assertEquals("2", core.cachedHiddenVersion(store))
        assertEquals(setOf("t1"), core.cachedHiddenIds(store))
        val visible = core.cachedBoardWithHidden(store)!!.items.map { it.threadId }
        assertFalse("stale commit must not re-expose hidden thread", "t1" in visible)
        assertEquals(listOf("t2"), visible)
    }

    @Test
    fun failedSaveOnlyAllowsPublishingTheStillCurrentResponse() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()
        assertTrue(core.saveCache(store, latestOk(core, store, server)).applied)

        server.latestId = 8L
        val newer = latestOk(core, store, server)
        store.failLatestWrite = true
        val error = runCatching { core.saveCache(store, newer) }.exceptionOrNull()
        assertTrue(error is java.io.IOException)
        val unsaved = core.readLatestForDisplay(store, newer)
        assertEquals(8L, unsaved.board?.snapshotId)
        assertEquals(7L, core.cachedBoardWithHidden(store)?.snapshotId)
        assertTrue(unsaved.publishIfCurrent {})

        server.hiddenVersion = "2"
        server.hiddenIds = listOf("t1")
        core.fetchSnapshotOutcome(store, 7L, server::get)
        assertFalse(unsaved.publishIfCurrent { fail("obsolete response was published") })
        val current = core.readLatestForDisplay(store, newer)
        assertEquals(listOf("t2"), current.board?.items?.map { it.threadId })
        assertTrue(current.publishIfCurrent {})
    }

    @Test
    fun outcomeFetchedBeforeClearCacheCannotRestoreLatestOrHiddenState() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()
        val stale = latestOk(core, store, server)
        core.clearCache(store)

        core.saveCache(store, stale)

        assertNull(core.loadCachedBoard(store))
        assertTrue(core.cachedHiddenIds(store).isEmpty())
        assertEquals("", core.cachedHiddenVersion(store))
        assertEquals(0L, core.cacheSavedAt(store))
    }


    @Test
    fun olderOutcomeCannotCommitOnceNewerSharedCacheRequestHasStarted() {
        val store = FakeHotCacheStore()
        val server = FakeServer()
        val core = core()
        server.hiddenVersion = "1"
        server.hiddenIds = emptyList()
        val old = latestOk(core, store, server)
        server.hiddenVersion = "2"
        server.hiddenIds = listOf("t1")
        val newer = latestOk(core, store, server)

        assertFalse("older result must not commit after a newer request starts", core.saveCache(store, old).applied)
        assertEquals(setOf("t1"), core.cachedHiddenIds(store))
        assertTrue(core.saveCache(store, newer).applied)
        val visible = core.cachedBoardWithHidden(store)!!.items.map { it.threadId }
        assertFalse("t1" in visible)
        assertEquals(listOf("t2"), visible)
    }
}
