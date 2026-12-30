package cn.nynu.campusdemo.feature.hot

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.hot.HotBoard
import cn.nynu.campusdemo.feature.hot.HotSeedController
import cn.nynu.campusdemo.feature.hot.HotSeedSource
import cn.nynu.campusdemo.feature.hot.HotSeedState

@OptIn(ExperimentalCoroutinesApi::class)
class HotSeedControllerTest {
    private fun board(snapshotId: Long) = HotBoard(
        updatedAt = "2026-12-27 18:00", source = "test", date = "2026-12-27", slot = "evening",
        capturedAt = "2026-12-27T18:00:00+08:00", contentScope = "full", snapshotId = snapshotId,
        items = emptyList(),
    )

    private class FakeSource : HotSeedSource {
        var calls = 0
        val responses = ArrayDeque<CompletableDeferred<Result<HotBoard>>>()
        override suspend fun load(): HotBoard {
            calls++
            val next = responses.removeFirstOrNull() ?: CompletableDeferred(Result.success(
                HotBoard("", "", "", "", "", "full", 1, emptyList()),
            ))
            return next.await().getOrThrow()
        }
    }

    @Test fun normalLoadBecomesReady() = runTest {
        val source = FakeSource()
        val response = CompletableDeferred<Result<HotBoard>>()
        source.responses.addLast(response)
        val controller = HotSeedController(source, backgroundScope)
        assertEquals(HotSeedState.Loading, controller.state.value)
        controller.start()
        runCurrent()
        assertEquals(1, source.calls)
        response.complete(Result.success(board(7)))
        runCurrent()
        assertEquals(HotSeedState.Ready(board(7)), controller.state.value)
        // start() is idempotent after ready
        controller.start()
        runCurrent()
        assertEquals(1, source.calls)
    }

    @Test fun failureCanBeRetriedAndSucceeds() = runTest {
        val source = FakeSource()
        source.responses.addLast(CompletableDeferred(Result.failure(IllegalStateException("bad seed"))))
        source.responses.addLast(CompletableDeferred(Result.success(board(9))))
        val controller = HotSeedController(source, backgroundScope)
        controller.start()
        runCurrent()
        assertEquals(HotSeedState.Failed, controller.state.value)
        controller.retry()
        runCurrent()
        assertEquals(2, source.calls)
        assertEquals(HotSeedState.Ready(board(9)), controller.state.value)
    }

    @Test fun responseAfterDisposeIsIgnored() = runTest {
        val source = FakeSource()
        val response = CompletableDeferred<Result<HotBoard>>()
        source.responses.addLast(response)
        val controller = HotSeedController(source, backgroundScope)
        controller.start()
        runCurrent()
        controller.close()
        response.complete(Result.success(board(11)))
        runCurrent()
        assertEquals(HotSeedState.Loading, controller.state.value)
        controller.retry()
        runCurrent()
        assertEquals(1, source.calls)
    }

    @Test fun duplicateStartDoesNotDoubleLoad() = runTest {
        val source = FakeSource()
        val response = CompletableDeferred<Result<HotBoard>>()
        source.responses.addLast(response)
        val controller = HotSeedController(source, backgroundScope)
        controller.start()
        controller.start()
        runCurrent()
        assertEquals(1, source.calls)
        response.complete(Result.success(board(3)))
        runCurrent()
        assertTrue(controller.state.value is HotSeedState.Ready)
    }
}
