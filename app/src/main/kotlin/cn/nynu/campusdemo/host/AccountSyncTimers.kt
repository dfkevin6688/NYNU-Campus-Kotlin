package cn.nynu.campusdemo.host

import cn.nynu.campusdemo.*

import android.os.Handler
import java.util.function.BooleanSupplier
import java.util.function.LongSupplier

/** Shared timing and Runnable identity for the existing AccountSync Android host. */
internal class AccountSyncTimers(
    private val queue: Queue,
    private val loginStarted: Long,
    private val now: LongSupplier,
    private val poll: Runnable,
    private val expired: BooleanSupplier,
    private val onActiveTick: Runnable
) {
    interface Queue {
        fun remove(callback: Runnable)
        fun post(callback: Runnable, delay: Long)
    }

    constructor(handler: Handler, loginStarted: Long, now: LongSupplier, poll: Runnable,
                expired: BooleanSupplier, onActiveTick: Runnable) : this(object : Queue {
        override fun remove(callback: Runnable) = handler.removeCallbacks(callback)
        override fun post(callback: Runnable, delay: Long) { handler.postDelayed(callback, delay) }
    }, loginStarted, now, poll, expired, onActiveTick)

    @JvmField var deadline = 0L
    @JvmField var learningStepDeadline = 0L

    private val watchdog = Runnable {
        if (!expired.asBoolean) {
            onActiveTick.run()
            arm()
        }
    }

    fun nextDeadline(): Long =
        if (learningStepDeadline > 0L) minOf(deadline, learningStepDeadline) else deadline

    fun arm() {
        queue.remove(watchdog)
        val due = nextDeadline()
        val remaining = due - now.asLong
        queue.post(watchdog, if (due == 0L) 1_000L else remaining.coerceIn(0L, 1_000L))
    }

    fun pollDelay(): Long = if (now.asLong - loginStarted < 2_500L) 100L else 400L

    fun schedule(delay: Long) {
        stopPolling()
        queue.post(poll, delay)
    }

    fun stopPolling() = queue.remove(poll)
}
