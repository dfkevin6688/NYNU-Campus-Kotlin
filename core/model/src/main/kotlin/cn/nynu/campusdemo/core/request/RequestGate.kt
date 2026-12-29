package cn.nynu.campusdemo.core.request

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Per-stream request revision. Each logical request stream owns its own instance;
 * there is intentionally no global counter, so unrelated modules never interfere.
 * Thread-safe so tests and background writers can share one stream safely.
 */
class RequestRevision {
    private val counter = AtomicLong(0L)

    val current: Long get() = counter.get()

    /** Starts a new request and returns its ticket. The previous ticket is superseded. */
    fun next(): RequestTicket = RequestTicket(this, counter.incrementAndGet())

    /** Invalidates whatever request is currently active without creating a new one. */
    fun invalidate() {
        counter.incrementAndGet()
    }

    /** Invalidates [ticket] only if it is still the current one (never cancels a newer request). */
    fun invalidateIfCurrent(ticket: RequestTicket): Boolean {
        while (true) {
            val now = counter.get()
            if (now != ticket.version) return false
            if (counter.compareAndSet(now, now + 1)) return true
        }
    }

    fun isCurrent(ticket: RequestTicket): Boolean = counter.get() == ticket.version
}

/** Ownership proof for one request. Results may only be written while [isActive]. */
class RequestTicket internal constructor(
    private val owner: RequestRevision,
    val version: Long,
) {
    val isActive: Boolean get() = owner.isCurrent(this)
    fun invalidateIfCurrent(): Boolean = owner.invalidateIfCurrent(this)
}

/**
 * Monotonic generation for account/session shutdown and whole-page invalidation.
 * Advancing it rejects every in-flight callback that captured an older value.
 */
class OperationEpoch(initial: Long = 0L) {
    private val value = AtomicLong(initial)
    val current: Long get() = value.get()
    fun advance(): Long = value.incrementAndGet()
    fun isCurrent(captured: Long): Boolean = value.get() == captured
}

/**
 * Owner-scoped lifetime: tickets become inactive after [close], and [ticket]
 * returns null once closed. Closing is idempotent. Use one owner per page/session.
 */
class ScopedRequestOwner {
    private val closed = AtomicBoolean(false)
    private val revision = RequestRevision()

    val isClosed: Boolean get() = closed.get()

    /** Starts a request, or returns null when the owner is already closed. */
    fun ticket(): RequestTicket? = if (closed.get()) null else revision.next()

    fun isActive(ticket: RequestTicket): Boolean = !closed.get() && revision.isCurrent(ticket)

    /** Invalidates all in-flight requests without closing the owner (e.g. navigation/back). */
    fun invalidate() {
        revision.invalidate()
    }

    fun close() {
        if (closed.compareAndSet(false, true)) revision.invalidate()
    }
}

/**
 * Latest-request-wins helper for read-only or replaceable UI queries.
 * A new [launchLatest] cancels the previous job and supersedes its ticket.
 * Callers must check [isActive] before writing shared state, including in `finally`,
 * because an old job's cancellation is asynchronous.
 *
 * NOT for payments/orders/renewals/uploads: cancelling a coroutine does not undo
 * a server-side write. Write operations keep explicit idempotency/confirmation.
 */
class LatestRequestGate(private val scope: CoroutineScope) {
    private val lock = Any()
    private val owner = ScopedRequestOwner()
    private var job: Job? = null

    val isClosed: Boolean get() = owner.isClosed

    fun launchLatest(block: suspend (RequestTicket) -> Unit): RequestTicket? {
        val ticket: RequestTicket
        val newJob: Job
        synchronized(lock) {
            ticket = owner.ticket() ?: return null
            val previous = job
            newJob = scope.launch(start = CoroutineStart.LAZY) { block(ticket) }
            job = newJob
            previous?.cancel()
        }
        newJob.start()
        return ticket
    }

    fun isActive(ticket: RequestTicket): Boolean = owner.isActive(ticket)

    /** Supersedes the current request and cancels it, keeping the gate usable. */
    fun cancel() {
        synchronized(lock) {
            owner.invalidate()
            job?.cancel()
            job = null
        }
    }

    /** Permanently closes the gate; no further launches are accepted. */
    fun close() {
        synchronized(lock) {
            owner.close()
            job?.cancel()
            job = null
        }
    }
}

/**
 * Runs a suspending read and converts only non-cancellation failures to `Result.failure`.
 * CancellationException is always rethrown so structured concurrency is preserved.
 */
suspend fun <T> attemptRequest(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        Result.failure(failure)
    }

/**
 * UI-side duplicate-submit protection for write actions (upload, submit, renew).
 * Unlike [LatestRequestGate], a second click while the first request is in flight
 * is ignored rather than cancelling/restarting: cancelling a coroutine never undoes
 * a server-side write. Callers still keep server idempotency keys and receipts.
 */
class SubmissionGuard {
    private val active = AtomicBoolean(false)
    val isActive: Boolean get() = active.get()

    /** Returns true only for the single caller that acquired the in-flight slot. */
    fun tryStart(): Boolean = active.compareAndSet(false, true)

    /** Releases the slot; safe to call repeatedly and from a guarded finally. */
    fun finish() {
        active.set(false)
    }
}
