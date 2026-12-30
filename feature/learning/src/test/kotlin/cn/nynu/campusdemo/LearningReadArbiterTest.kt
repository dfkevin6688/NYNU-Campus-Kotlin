package cn.nynu.campusdemo

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.LearningReadArbiter

class LearningReadArbiterTest {
    @Test fun manualWaitsForCancelledReaderCleanupAndSkipsBackgroundWhileVisible() = runBlocking {
        val gate = LearningReadArbiter()
        val events = mutableListOf<String>()
        val active = CompletableDeferred<Unit>()
        val userEntered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val auto = launch {
            gate.optional {
                active.complete(Unit)
                try { awaitCancellation() }
                finally { withContext(NonCancellable) { yield(); events += "reader-closed" } }
            }
        }
        active.await()
        val user = launch {
            gate.manual { events += "manual"; userEntered.complete(Unit); finish.await() }
        }
        userEntered.await()
        gate.optional { error("must not open another reader") }
        finish.complete(Unit)
        auto.join(); user.join()
        gate.optional { events += "auto-after" }
        assertEquals(listOf("reader-closed","manual","auto-after"), events)
    }
}
