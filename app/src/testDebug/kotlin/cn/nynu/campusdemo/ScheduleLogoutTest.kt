package cn.nynu.campusdemo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.common.CallbackCleanup
import cn.nynu.campusdemo.common.ExitFence
import cn.nynu.campusdemo.common.ExitWrites
import cn.nynu.campusdemo.feature.cats.MimiUploadCleanupIo
import cn.nynu.campusdemo.common.clearIdentity
import cn.nynu.campusdemo.feature.cats.clearMimiUploadState

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleLogoutTest {
    @Test fun logoutJournalsAndDrainsBothKindsOfCommitBeforeClearing() = runTest {
        val events = mutableListOf<String>()
        val release = List(2) { CompletableDeferred<Unit>() }
        val writes = release.mapIndexed { i, wait -> launch {
            withContext(NonCancellable) {
                wait.await()
                events += "write$i"
            }
        } }
        runCurrent()
        val logout = launch {
            clearIdentity(writes, { events += "pending=$it"; true },
                { events += "room" }, { events += "widgets" }, { events += "local"; true }, { events += "cookies" })
        }
        runCurrent()
        assertTrue(writes.all { it.isCancelled })
        assertEquals(listOf("pending=true"), events)
        release[1].complete(Unit)
        runCurrent()
        assertEquals(listOf("pending=true", "write1"), events)
        release[0].complete(Unit)
        logout.join()
        assertEquals(listOf("pending=true", "write1", "write0", "room", "widgets", "local", "cookies", "pending=false"), events)
    }

    @Test fun olderOverlappingWritesRemainTrackedUntilCompletion() = runTest {
        val registry = ExitWrites()
        val finished = launch {}
        finished.join()
        registry.track(finished)
        assertTrue(registry.snapshot().isEmpty())
        val older = launch { CompletableDeferred<Unit>().await() }
        val newer = launch { CompletableDeferred<Unit>().await() }
        registry.track(older).start()
        registry.track(newer).start()
        assertEquals(setOf(older, newer), registry.snapshot().toSet())
        newer.cancel()
        newer.join()
        assertEquals(listOf(older), registry.snapshot())
        older.cancel()
        older.join()
        assertTrue(registry.snapshot().isEmpty())
    }

    @Test fun cleanupFailureDoesNotEraseDurableMarker() = runTest {
        for (broken in listOf("marker", "room", "widgets", "local", "cookies")) {
            val events = mutableListOf<String>()
            val result = runCatching {
                clearIdentity(emptyList(), { events += "$it"; !it || broken != "marker" },
                    { events += "room"; check(broken != "room") },
                    { events += "widgets"; check(broken != "widgets") },
                    { events += "local"; broken != "local" },
                    { events += "cookies"; check(broken != "cookies") })
            }
            assertTrue(result.isFailure)
            assertEquals("true", events.first())
            assertFalse("false" in events)
            if (broken == "local") assertTrue("cookies" in events)
            if (broken == "marker") assertEquals(listOf("true"), events)
        }
    }

    @Test fun noDuplicateExitOrStaleCompletionCanReopenCacheWrites() {
        val fence = ExitFence()
        val first = fence.begin()!!
        assertEquals(1L, fence.revision)
        assertNull(fence.begin())
        assertFalse(fence.write({ false }) { error("blocked") })
        fence.finish(first, false)
        assertTrue(fence.blocked { false })
        val second = fence.begin()!!
        assertEquals(2L, fence.revision)
        fence.finish(first, true)
        assertFalse(fence.write({ false }) { error("blocked") })
        fence.finish(second, true)
        assertFalse(fence.write({ true }) { error("persisted marker") })
        assertTrue(fence.write({ false }) { true })
        assertFalse(fence.use(0L, { false }, false) { error("stale service instance") })
        assertTrue(fence.use(2L, { false }, false) { true })
    }

    @Test fun timedOutPlatformClearIsAwaitedByRetryWithoutSecondDeletion() = runTest {
        val cleanup = CallbackCleanup()
        lateinit var complete: () -> Unit
        var calls = 0
        val failure = runCatching {
            withTimeout(50) { cleanup.await { calls++; complete = it } }
        }
        assertTrue(failure.exceptionOrNull() is TimeoutCancellationException)
        var finished = false
        val retry = launch {
            cleanup.await { calls++; error("double clear") }
            finished = true
        }
        runCurrent()
        assertFalse(finished)
        assertEquals(1, calls)
        complete()
        retry.join()
        assertTrue(finished)
        cleanup.await { calls++; it() }
        assertEquals(2, calls)
    }

    private class FakeCleanupIo : MimiUploadCleanupIo {
        var schedulerOk = true
        var targets: List<String>? = listOf("mimi.upload.v1.q1", "mimi.upload.v1.q2")
        val prefData = HashMap<String, Boolean>().apply {
            put("mimi.upload.v1.q1", true)
            put("mimi.upload.v1.q2", true)
        }
        val failClear = mutableSetOf<String>()
        val ignoreClearCommit = mutableSetOf<String>()
        var deleteSucceeds = true
        var imagesExist = true
        val events = mutableListOf<String>()

        override fun cancelScheduler(): Boolean { events += "cancel"; return schedulerOk }
        override fun listPrefTargets(): List<String>? { events += "list"; return targets }
        override fun clearPref(name: String): Boolean {
            events += "clear:$name"
            if (name in failClear) return false
            if (name !in ignoreClearCommit) prefData[name] = false
            return true
        }
        override fun prefResidual(name: String): Boolean = prefData[name] == true
        override fun deleteImageRoot(): Boolean {
            events += "deleteImages"
            if (deleteSucceeds) imagesExist = false
            return deleteSucceeds
        }
        override fun imageResidual(): Boolean = imagesExist
    }

    @Test fun verifiableQueueCleanupHandlesEnumerationCommitDeleteCancelAndRetry() {
        // 原本为空：目标不存在视为成功且幂等。
        val empty = FakeCleanupIo().apply { targets = emptyList(); imagesExist = false }
        val emptyResult = clearMimiUploadState(empty)
        assertTrue(emptyResult.ok)
        assertTrue(emptyResult.failures.isEmpty())
        assertEquals(listOf("cancel", "list", "deleteImages"), empty.events)

        // 枚举失败仍尝试图片清理并汇总错误。
        val enumFail = FakeCleanupIo().apply { targets = null }
        val enumResult = clearMimiUploadState(enumFail)
        assertFalse(enumResult.ok)
        assertTrue(enumResult.failures.contains("prefs:enumerate"))
        assertTrue(enumResult.imagesCleared)
        assertFalse(enumFail.imagesExist)

        // 一个偏好提交失败且仍有数据：其他偏好与图片仍继续清理，重试后成功。
        val partial = FakeCleanupIo().apply {
            failClear += "mimi.upload.v1.q1"
        }
        val first = clearMimiUploadState(partial)
        assertFalse(first.ok)
        assertFalse(first.prefsCleared)
        assertTrue(first.imagesCleared)
        assertTrue(first.failures.contains("prefs:mimi.upload.v1.q1"))
        assertTrue(partial.prefData["mimi.upload.v1.q1"] == true)
        assertFalse(partial.prefData["mimi.upload.v1.q2"] == true)
        partial.failClear.clear()
        partial.imagesExist = true
        val retry = clearMimiUploadState(partial)
        assertTrue(retry.ok)
        assertFalse(partial.prefData.values.any { it })
        assertFalse(partial.imagesExist)

        // commit 返回 true 但实际残留、目录删除返回 false、调度取消失败都不算成功。
        val lying = FakeCleanupIo().apply {
            ignoreClearCommit += "mimi.upload.v1.q2"
            deleteSucceeds = false
            schedulerOk = false
        }
        val bad = clearMimiUploadState(lying)
        assertFalse(bad.ok)
        assertFalse(bad.schedulerCancelled)
        assertFalse(bad.prefsCleared)
        assertFalse(bad.imagesCleared)
        assertTrue(bad.failures.containsAll(listOf("scheduler", "prefs:mimi.upload.v1.q2", "images")))
    }

    @Test fun failedLocalCleanupKeepsPendingMarkerAndRetrySucceedsWithoutRestoringOldAccount() = runTest {
        var pending = false
        val events = mutableListOf<String>()
        var allowLocal = false
        val first = runCatching {
            clearIdentity(emptyList(), mark = { pending = it; events += "mark=$it"; true },
                clearRoom = { events += "room" }, clearWidgets = { events += "widgets" },
                clearLocal = { events += "local"; allowLocal }, clearCookies = { events += "cookies" })
        }
        assertTrue(first.isFailure)
        assertTrue("failure must keep durable pending marker", pending)
        assertFalse(events.contains("mark=false"))

        allowLocal = true
        clearIdentity(emptyList(), mark = { pending = it; events += "retryMark=$it"; true },
            clearRoom = { events += "room" }, clearWidgets = { events += "widgets" },
            clearLocal = { events += "local"; true }, clearCookies = { events += "cookies" })
        assertFalse(pending)
        assertTrue(events.containsAll(listOf("local", "cookies", "retryMark=true", "retryMark=false")))
    }
}
