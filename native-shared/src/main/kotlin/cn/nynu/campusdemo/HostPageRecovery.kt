package cn.nynu.campusdemo

import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.LongSupplier
import java.util.function.Supplier

/**
 * App-owned renderer recovery; lifecycle events are serialized by the Android host.
 * Only the read-only restoring flag is observed by the WebView bridge thread.
 */
class HostPageRecovery {
    @Volatile private var restoring = false
    private var interruptedKind = ""
    private var lastOpen = -1L

    fun isRestoring(): Boolean = restoring

    fun noteInterrupted(kind: String) { interruptedKind = kind }

    fun clearInterrupted() { interruptedKind = "" }

    fun clearInterruptedIfMatching(kind: String) {
        if (interruptedKind == kind) clearInterrupted()
    }

    // MainActivity rejects obsolete renderer instances before calling begin.
    fun begin(invalidatePage: Runnable, pendingKind: Supplier<String?>, disposeOldPage: Runnable) {
        restoring = true
        invalidatePage.run()
        pendingKind.get()?.let(::noteInterrupted)
        disposeOldPage.run()
    }

    /** Preserve renderer callback order and defer re-open until other renderer exits can run. */
    fun rendererExited(
        isCurrentPage: BooleanSupplier,
        invalidatePage: Runnable,
        pendingKind: Supplier<String?>,
        disposeOldPage: Runnable,
        recordExit: Runnable,
        post: Consumer<Runnable>,
        canReopen: BooleanSupplier,
        releaseInterruptedReads: Runnable,
        clock: LongSupplier,
        reopenPage: Runnable,
        showManualRetry: Consumer<Runnable>,
    ) {
        if (!isCurrentPage.asBoolean) return
        begin(invalidatePage, pendingKind, disposeOldPage)
        recordExit.run()
        post.accept(Runnable {
            afterPostedExit(canReopen, releaseInterruptedReads, clock, reopenPage, showManualRetry)
        })
    }

    /** An auxiliary renderer may exit just before the main view sharing that renderer. */
    fun siblingRendererExited(
        ownsInterruptedRead: BooleanSupplier,
        kind: String,
        preserveHint: Boolean,
        notifyFailure: Runnable,
        hasActiveRead: BooleanSupplier,
        defer: DelayedRendererWork,
    ) {
        if (!ownsInterruptedRead.asBoolean) return
        noteInterrupted(kind)
        notifyFailure.run()
        if (!preserveHint) {
            defer.post(Runnable {
                if (!restoring && !hasActiveRead.asBoolean) clearInterruptedIfMatching(kind)
            }, SHARED_RENDERER_GRACE_MS)
        }
    }

    fun interface DelayedRendererWork {
        fun post(callback: Runnable, delayMillis: Long)
    }

    /** Null the active read before releasing it, so a reentrant callback cannot release it twice. */
    fun <Read : Any> releasePageReads(
        clearTrajectory: Runnable,
        currentRead: Supplier<Read?>,
        assignRead: Consumer<Read?>,
        release: Consumer<Read>,
    ) {
        clearTrajectory.run()
        val previous = currentRead.get() ?: return
        assignRead.accept(null)
        release.accept(previous)
    }

    /** Called in the already-posted UI callback, after other renderer exit notices can run. */
    fun afterPostedExit(
        canReopen: BooleanSupplier,
        releaseInterruptedReads: Runnable,
        clock: LongSupplier,
        reopenPage: Runnable,
        showManualRetry: Consumer<Runnable>,
    ) {
        if (!canReopen.asBoolean) return
        releaseInterruptedReads.run()
        val now = clock.asLong
        if (lastOpen >= 0L && now - lastOpen < 10_000L) {
            showManualRetry.accept(Runnable {
                lastOpen = clock.asLong
                reopenPage.run()
            })
        } else {
            lastOpen = now
            reopenPage.run()
        }
    }

    /** Null means it wasn't a restore; an empty hint still marks a real restore. */
    fun consumePageReady(): String? {
        if (!restoring) return null
        restoring = false
        val hint = interruptedKind
        clearInterrupted()
        return hint
    }

    private companion object {
        const val SHARED_RENDERER_GRACE_MS = 600L
    }
}
