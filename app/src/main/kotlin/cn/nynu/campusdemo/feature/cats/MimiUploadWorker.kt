package cn.nynu.campusdemo.feature.cats

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.RoomStore
import cn.nynu.campusdemo.services

internal object MimiUploadWorker {
    suspend fun identityCurrent(context: Context, owner: String, scopeKey: String, epoch: String): Boolean =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            if (owner.isBlank() || scopeKey !in mimiUploadScopeKeys || epoch.isBlank()) return@withContext false
            if (NativeExit.blocked(app)) return@withContext false
            if (app.services().getString(scopeKey, null) != epoch) return@withContext false
            runCatching { RoomStore(app).restore().owner == owner }.getOrDefault(false)
        }

    /**
     * Runs one queue pass after identity/origin validation. Returns the bounded re-probe time when a
     * probe is temporarily Unknown; callers schedule it after finishing the system job.
     */
    suspend fun runQueue(
        queue: MimiUploadQueue,
        identityCurrent: suspend () -> Boolean,
        origin: suspend () -> String?,
        probe: suspend () -> MimiUploadCapability,
        send: suspend (MimiQueuedUpload, ByteArray?) -> MimiUploadOutcome,
        schedule: (Long?) -> Boolean,
        now: () -> Long = { System.currentTimeMillis() },
    ): Long? {
        queue.recoverInterrupted(now())
        queue.expire(now())
        when (probe()) {
            MimiUploadCapability.Unsupported -> {
                queue.resetProbeFailures()
                queue.updateCapability(false, schedulePaused = false)
                queue.pauseWithoutCapability()
                return null
            }
            MimiUploadCapability.Unknown -> {
                // Keep rows, photos and idempotency keys untouched; do not downgrade a previously
                // granted capability. Re-probe later with a bounded retry budget.
                return queue.noteProbeUnknown(now())
            }
            MimiUploadCapability.Supported -> {
                queue.resetProbeFailures()
                queue.updateCapability(true, schedulePaused = false)
            }
        }
        while (currentCoroutineContext().isActive && identityCurrent()) {
            val at = now()
            val next = queue.due(at) ?: break
            val currentOrigin = origin() ?: break
            if (next.origin != currentOrigin) {
                queue.markSourceChanged(next.id)
                continue
            }
            if (!identityCurrent()) break
            val item = queue.begin(next.id, at) ?: continue
            val outcome = try {
                val stillCurrent = identityCurrent()
                if (!stillCurrent || origin() != item.origin) {
                    queue.interrupt(item.id, now())
                    if (!stillCurrent) break
                    continue
                }
                send(item, queue.imageBytes(item.id))
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { queue.interrupt(item.id, now()) }
                throw cancelled
            }
            queue.finish(item.id, outcome, now())
        }
        if (currentCoroutineContext().isActive && queue.idempotencySupported && identityCurrent()) {
            queue.nextRunAt(now())?.let { at -> schedule(at) }
        }
        return null
    }
}
