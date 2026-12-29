package cn.nynu.campusdemo.common

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import cn.nynu.campusdemo.IlifeReadBridge
import cn.nynu.campusdemo.core.model.validOwner

private val LAUNDRY_READS = setOf("washerStatus", "buildingStores", "eastNearbyStores", "storeAvailability", "programs")

/** App-owned scheduling only. Authorization, payments and device-side actions stay on their existing path. */
internal fun scheduledCampusRead(module: String, operation: String): Boolean = when (module) {
    "water" -> IlifeReadBridge.handles(operation)
    "ujing" -> operation in LAUNDRY_READS
    else -> false
}


/** Automatic personal borrowing reads may only use the active campus identity. */
internal fun ownsLibraryReadPrincipal(owner: String, saved: String?): Boolean =
    validOwner(owner) && saved != null && validOwner(saved) && owner.equals(saved, ignoreCase = true)

internal class NativeServiceReadBacklog(
    parallel: Int = 3,
    waiting: Int = 8,
    private val waitLimitNanos: Long = TimeUnit.SECONDS.toNanos(5),
    private val nowNanos: () -> Long = System::nanoTime
) : AutoCloseable {
    private val pool = ThreadPoolExecutor(parallel, parallel, 15, TimeUnit.SECONDS,
        ArrayBlockingQueue(waiting)).apply { allowCoreThreadTimeOut(true) }

    fun submit(eligible: () -> Boolean, task: Runnable, busy: Runnable) {
        if (!eligible()) return
        val startedWaiting = nowNanos()
        try {
            pool.execute {
                if (pool.isShutdown || !eligible()) return@execute
                if (nowNanos() - startedWaiting >= waitLimitNanos) busy.run() else task.run()
            }
        } catch (_: RejectedExecutionException) {
            // A closing window has no recipient; a current crowded window needs a completion.
            if (!pool.isShutdown && eligible()) busy.run()
        }
    }

    override fun close() {
        pool.shutdownNow()
    }
}
