package cn.nynu.campusdemo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import cn.nynu.campusdemo.core.request.LatestRequestGate
import cn.nynu.campusdemo.core.request.OperationEpoch
import cn.nynu.campusdemo.core.request.RequestRevision
import cn.nynu.campusdemo.core.request.ScopedRequestOwner
import cn.nynu.campusdemo.core.request.SubmissionGuard
import cn.nynu.campusdemo.core.request.attemptRequest

@OptIn(ExperimentalCoroutinesApi::class)
class RequestGateTest {

    @Test fun oldSuccessAfterNewSuccessIsIgnored() = runTest {
        val gate = LatestRequestGate(backgroundScope)
        var state = ""
        val oldGate = CompletableDeferred<Unit>()
        val newGate = CompletableDeferred<Unit>()
        val oldTicket = gate.launchLatest { ticket ->
            withContext(NonCancellable) { oldGate.await() }
            if (gate.isActive(ticket)) state = "old"
        }
        runCurrent()
        val newTicket = gate.launchLatest { ticket ->
            newGate.await()
            if (gate.isActive(ticket)) state = "new"
        }
        runCurrent()
        newGate.complete(Unit)
        runCurrent()
        assertEquals("new", state)
        oldGate.complete(Unit)
        runCurrent()
        assertEquals("new", state)
        assertFalse(gate.isActive(oldTicket!!))
        assertTrue(gate.isActive(newTicket!!))
    }

    @Test fun oldFailureAfterNewSuccessDoesNotOverwriteErrorState() = runTest {
        val gate = LatestRequestGate(backgroundScope)
        var loading = true
        var error = ""
        val oldGate = CompletableDeferred<Unit>()
        val oldTicket = gate.launchLatest { ticket ->
            withContext(NonCancellable) { oldGate.await() }
            if (gate.isActive(ticket)) {
                loading = false
                error = "old failed"
            }
        }
        runCurrent()
        gate.launchLatest { ticket ->
            if (gate.isActive(ticket)) {
                loading = false
                error = ""
            }
        }
        runCurrent()
        assertFalse(loading)
        assertEquals("", error)
        oldGate.complete(Unit)
        runCurrent()
        assertFalse(gate.isActive(oldTicket!!))
        assertEquals("", error)
    }

    @Test fun oldJobFinallyCannotClearNewRequestLoading() = runTest {
        val gate = LatestRequestGate(backgroundScope)
        var loading = true
        val release = CompletableDeferred<Unit>()
        gate.launchLatest { ticket ->
            try {
                withContext(NonCancellable) { release.await() }
            } finally {
                // Only the still-current request may touch shared loading state.
                if (gate.isActive(ticket)) loading = false
            }
        }
        runCurrent()
        val newTicket = gate.launchLatest { _ -> /* new request stays loading */ }
        runCurrent()
        loading = true
        release.complete(Unit)
        runCurrent()
        assertTrue(loading)
        assertTrue(gate.isActive(newTicket!!))
    }

    @Test fun responseAfterPageCloseIsDiscarded() = runTest {
        val gate = LatestRequestGate(backgroundScope)
        var state = ""
        val release = CompletableDeferred<Unit>()
        val ticket = gate.launchLatest { t ->
            withContext(NonCancellable) { release.await() }
            if (gate.isActive(t)) state = "late"
        }
        runCurrent()
        gate.close()
        gate.close()
        assertTrue(gate.isClosed)
        assertFalse(gate.isActive(ticket!!))
        assertNull(gate.launchLatest { state = "never" })
        release.complete(Unit)
        runCurrent()
        assertEquals("", state)
    }

    @Test fun accountSwitchInvalidatesOldOwnerAndKeepsNewOwnerIndependent() = runTest {
        val oldOwner = ScopedRequestOwner()
        val newOwner = ScopedRequestOwner()
        val oldTicket = oldOwner.ticket()!!
        val newTicket = newOwner.ticket()!!
        oldOwner.close() // account logout / switch
        assertFalse(oldOwner.isActive(oldTicket))
        assertNull(oldOwner.ticket())
        assertTrue(newOwner.isActive(newTicket))
        assertNotNull(newOwner.ticket())
    }

    @Test fun operationEpochRejectsCallbacksFromPreviousGeneration() {
        val epoch = OperationEpoch()
        val first = epoch.current
        epoch.advance()
        assertFalse(epoch.isCurrent(first))
        assertTrue(epoch.isCurrent(epoch.current))
    }

    @Test fun staleCacheWriteIsBlockedAfterNewerRequest() = runTest {
        val gate = LatestRequestGate(backgroundScope)
        var cache = ""
        val releaseOld = CompletableDeferred<Unit>()
        gate.launchLatest { ticket ->
            withContext(NonCancellable) { releaseOld.await() }
            if (gate.isActive(ticket)) cache = "old"
        }
        runCurrent()
        gate.launchLatest { ticket ->
            if (gate.isActive(ticket)) cache = "new"
        }
        runCurrent()
        releaseOld.complete(Unit)
        runCurrent()
        assertEquals("new", cache)
    }

    @Test fun independentRequestStreamsDoNotInterfere() {
        val reviews = RequestRevision()
        val copies = RequestRevision()
        val reviewsTicket = reviews.next()
        val copiesTicket = copies.next()
        reviews.invalidate()
        assertFalse(reviews.isCurrent(reviewsTicket))
        assertTrue(copies.isCurrent(copiesTicket))
        // An old ticket cannot cancel a newer request on the same stream.
        val newer = copies.next()
        assertFalse(copiesTicket.invalidateIfCurrent())
        assertTrue(copies.isCurrent(newer))
        assertTrue(newer.invalidateIfCurrent())
        assertFalse(copies.isCurrent(newer))
    }

    @Test fun cancellationExceptionIsPropagatedNotConvertedToFailure() = runTest {
        var caught = false
        try {
            attemptRequest<Unit> { throw CancellationException("cancelled") }
        } catch (expected: CancellationException) {
            caught = true
        }
        assertTrue("CancellationException must be rethrown", caught)
        try {
            val gate = LatestRequestGate(backgroundScope)
            val release = CompletableDeferred<Unit>()
            gate.launchLatest { withContext(NonCancellable) { release.await() } }
            runCurrent()
            gate.cancel()
            // Cancellation is delivered as CancellationException inside the coroutine; the
            // helper must not swallow it as an ordinary error.
            assertFalse(gate.isClosed)
        } catch (_: CancellationException) {
            fail("cancel should not throw from launchLatest")
        }
    }

    @Test fun duplicateSubmitIsIgnoredUntilFirstFinishes() {
        val guard = SubmissionGuard()
        assertTrue(guard.tryStart())
        assertFalse(guard.tryStart())
        assertTrue(guard.isActive)
        guard.finish()
        guard.finish()
        assertFalse(guard.isActive)
        assertTrue(guard.tryStart())
    }
}
