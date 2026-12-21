package cn.nynu.campusdemo

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.job

/**
 * Page-scoped cancellation. Actions are idempotent (run at most once) and registering after
 * cancellation invokes the action immediately, so a connection opened during teardown is closed.
 * Unregistering a finished request removes its action so the set never grows unboundedly.
 */
internal class CallScope {
    private val lock = Any()
    private val actions = LinkedHashSet<() -> Unit>()
    @Volatile private var cancelled = false

    fun isCancelled(): Boolean = cancelled

    /** Returns an idempotent unregister function; the action runs immediately if already cancelled. */
    fun register(action: () -> Unit): () -> Unit {
        val runNow = synchronized(lock) {
            if (cancelled) true else { actions.add(action); false }
        }
        if (runNow) {
            runCatching(action)
            return {}
        }
        return {
            synchronized(lock) { actions.remove(action) }
        }
    }

    /** Cancels once. Repeated calls (or concurrent calls) never invoke an action twice. */
    fun cancel() {
        val pending = synchronized(lock) {
            if (cancelled) return
            cancelled = true
            val copy = actions.toList()
            actions.clear()
            copy
        }
        for (action in pending) runCatching(action)
    }
}

/** Guards a close action (socket disconnect, stream close) against duplicate invocation. */
internal class OnceClose<T : Any>(private val target: T, private val close: (T) -> Unit) {
    private val closed = AtomicBoolean(false)
    fun close() {
        if (closed.compareAndSet(false, true)) runCatching { close(target) }
    }
    val isClosed: Boolean get() = closed.get()
}

/**
 * Coalesces concurrent identical read-only work inside [scope]. The first caller starts the
 * block; later callers with the same key await the same result. A cancelled waiter only cancels
 * the shared job when it was the last subscriber, so a still-visible page never loses its request.
 * A completed or failed flight is removed immediately, so failures never block later requests
 * and the map cannot grow beyond the number of currently running distinct requests.
 *
 * Design notes:
 * - The shared job lives in a child [SupervisorJob], so a failing read never cancels the
 *   caller's scope; the failure is delivered only as this call's [Result].
 * - Bookkeeping uses a plain monitor instead of a suspending mutex, because waiter cancellation
 *   and the job's `finally` cleanup must run even when the coroutine is already cancelled.
 * - Every removal is identity-checked (`flights[key] === flight`), so a stale flight finishing
 *   after the same key restarted never evicts the new flight.
 */
internal class SingleFlight<K : Any, V>(scope: CoroutineScope) {
    private class Flight<V>(val deferred: Deferred<V>) {
        var subscribers = 0
        var finished = false
    }

    private val lock = Any()
    private val flights = HashMap<K, Flight<V>>()

    // Child supervisor: independent failure isolation, still cancelled with the owner scope.
    private val shared = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))

    suspend fun run(key: K, block: suspend () -> V): Result<V> {
        var created: Flight<V>? = null
        val flight: Flight<V> = synchronized(lock) {
            val existing = flights[key]
            if (existing != null && !existing.finished &&
                !existing.deferred.isCompleted && !existing.deferred.isCancelled) {
                existing.subscribers++
                existing
            } else {
                lateinit var flightRef: Flight<V>
                val deferred = shared.async(start = CoroutineStart.LAZY) {
                    try {
                        block()
                    } finally {
                        finish(key, flightRef)
                    }
                }
                flightRef = Flight(deferred).also {
                    it.subscribers = 1
                    flights[key] = it
                }
                created = flightRef
                flightRef
            }
        }
        created?.let { flightToStart ->
            // Starts outside the monitor. If the shared scope was cancelled meanwhile the
            // deferred completes as cancelled and the waiter below observes CancellationException.
            flightToStart.deferred.start()
        }
        return try {
            Result.success(flight.deferred.await())
        } catch (e: CancellationException) {
            abandon(key, flight)
            throw e
        } catch (e: Throwable) {
            // Failure is already removed by the deferred's finally (finish); nothing else to do.
            Result.failure(e)
        }
    }

    private fun finish(key: K, flight: Flight<V>) {
        synchronized(lock) {
            flight.finished = true
            if (flights[key] === flight) flights.remove(key)
        }
    }

    private fun abandon(key: K, flight: Flight<V>) {
        var cancelOwner = false
        synchronized(lock) {
            if (flight.subscribers > 0) flight.subscribers--
            if (flight.subscribers == 0 && !flight.finished) {
                if (flights[key] === flight) flights.remove(key)
                cancelOwner = true
            }
        }
        // Only cancel the shared job when no waiter remains; the owner scope stays untouched.
        if (cancelOwner) flight.deferred.cancel()
    }

    /** Test/diagnostic view: number of distinct requests currently shared. */
    suspend fun activeCount(): Int = synchronized(lock) { flights.size }
}
