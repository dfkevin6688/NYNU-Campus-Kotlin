package cn.nynu.campusdemo.feature.learning

import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Only one official reader per process. User actions supersede optional background reads. */
internal class LearningReadArbiter {
    private val readers = Mutex()
    private val gate = Any()
    private var automatic: Job? = null
    private var manualWaiters = 0
    suspend fun optional(action: suspend () -> Unit) = coroutineScope {
        val me = currentCoroutineContext().job
        val allowed = synchronized(gate) {
            if (manualWaiters > 0 || automatic != null) false
            else { automatic = me; true }
        }
        if (allowed) try {
            readers.withLock { currentCoroutineContext().ensureActive(); action() }
        } finally { synchronized(gate) { if (automatic === me) automatic = null } }
    }
    suspend fun manual(action: suspend () -> Unit) {
        val old = synchronized(gate) { manualWaiters++; automatic }
        try { old?.cancel(); readers.withLock { action() } }
        finally { synchronized(gate) { manualWaiters-- } }
    }
}
internal val appLearningReads = LearningReadArbiter()
