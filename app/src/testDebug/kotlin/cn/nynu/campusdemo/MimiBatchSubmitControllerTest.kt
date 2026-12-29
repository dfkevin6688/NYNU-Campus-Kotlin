package cn.nynu.campusdemo

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiBatchSubmitController
import cn.nynu.campusdemo.feature.cats.MimiPanelReceipt
import cn.nynu.campusdemo.feature.cats.MimiQueuedUpload
import cn.nynu.campusdemo.feature.cats.MimiUploadArea
import cn.nynu.campusdemo.feature.cats.MimiUploadEnqueueResult
import cn.nynu.campusdemo.feature.cats.MimiUploadPhotoDraft
import cn.nynu.campusdemo.feature.cats.MimiUploadQueueAccess

@OptIn(ExperimentalCoroutinesApi::class)
class MimiBatchSubmitControllerTest {

    private class FakeQueue : MimiUploadQueueAccess {
        val replies = ArrayDeque<CompletableDeferred<MimiUploadEnqueueResult>>()
        var enqueueCalls = 0
        var throwOnEnqueue: Exception? = null
        override val items: List<MimiQueuedUpload> = emptyList()
        override val idempotencySupported: Boolean = true
        override fun observe(listener: (List<MimiQueuedUpload>) -> Unit): () -> Unit = {}
        override fun setIdempotencyCapability(supported: Boolean) {}
        override fun enqueue(
            drafts: List<MimiUploadPhotoDraft>, catIds: Set<String>, catNames: Map<String, String>, unknownCats: Boolean,
            batchArea: MimiUploadArea?, positionConsent: Boolean, returnResult: (MimiUploadEnqueueResult) -> Unit,
        ) {
            enqueueCalls++
            throwOnEnqueue?.let { throw it }
            val deferred = replies.removeFirstOrNull() ?: CompletableDeferred(
                MimiUploadEnqueueResult.Enqueued(drafts.size, scheduled = true),
            )
            deferred.invokeOnCompletion { cause ->
                if (cause == null) returnResult(deferred.getCompleted())
            }
        }
        override fun cancel(id: String) {}
        override fun retry(id: String) {}
        override fun acknowledge(id: String) {}
        override fun close() {}
        override suspend fun followReceipts(active: () -> Boolean, deliver: (MimiPanelReceipt) -> Unit) {}
    }

    private fun submit(controller: MimiBatchSubmitController, queue: FakeQueue, onResult: (MimiUploadEnqueueResult) -> Unit) =
        controller.submit(queue, emptyList(), setOf("cat-1"), mapOf("cat-1" to "猫"), false, null, false, onResult)

    @Test fun normalSubmitTogglesSubmittingAndDeliversEnqueued() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        val controller = MimiBatchSubmitController(backgroundScope, io)
        val queue = FakeQueue()
        val reply = CompletableDeferred<MimiUploadEnqueueResult>()
        queue.replies.addLast(reply)
        var result: MimiUploadEnqueueResult? = null
        assertTrue(submit(controller, queue) { result = it })
        assertTrue(controller.submitting.value)
        runCurrent()
        assertEquals(1, queue.enqueueCalls)
        reply.complete(MimiUploadEnqueueResult.Enqueued(2, true))
        runCurrent()
        assertFalse(controller.submitting.value)
        assertTrue(result is MimiUploadEnqueueResult.Enqueued)
    }

    @Test fun duplicateSubmitWhileBusyIsIgnored() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        val controller = MimiBatchSubmitController(backgroundScope, io)
        val queue = FakeQueue()
        val reply = CompletableDeferred<MimiUploadEnqueueResult>()
        queue.replies.addLast(reply)
        var calls = 0
        assertTrue(submit(controller, queue) { calls++ })
        assertFalse(submit(controller, queue) { calls++ })
        runCurrent()
        assertEquals(1, queue.enqueueCalls)
        reply.complete(MimiUploadEnqueueResult.Rejected("busy"))
        runCurrent()
        assertEquals(1, calls)
        // Slot is released after completion, so a later retry is accepted.
        assertTrue(submit(controller, queue) { calls++ })
        runCurrent()
        assertEquals(2, calls)
    }

    @Test fun enqueueExceptionBecomesRejectedResult() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        val controller = MimiBatchSubmitController(backgroundScope, io)
        val queue = FakeQueue().apply { throwOnEnqueue = IllegalStateException("队列已损坏") }
        var result: MimiUploadEnqueueResult? = null
        assertTrue(submit(controller, queue) { result = it })
        runCurrent()
        assertEquals("队列已损坏", (result as? MimiUploadEnqueueResult.Rejected)?.message)
        assertFalse(controller.submitting.value)
    }

    @Test fun resultAfterPageCloseIsNotDeliveredButQueueStillAccepted() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        val controller = MimiBatchSubmitController(backgroundScope, io)
        val queue = FakeQueue()
        val reply = CompletableDeferred<MimiUploadEnqueueResult>()
        queue.replies.addLast(reply)
        var delivered = 0
        assertTrue(submit(controller, queue) { delivered++ })
        runCurrent()
        controller.close()
        assertFalse(controller.submitting.value)
        reply.complete(MimiUploadEnqueueResult.Enqueued(1, true))
        runCurrent()
        assertEquals(0, delivered)
        assertFalse(submit(controller, queue) { delivered++ })
        assertEquals(1, queue.enqueueCalls)
    }
}
