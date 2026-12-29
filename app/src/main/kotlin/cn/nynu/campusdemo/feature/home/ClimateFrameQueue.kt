package cn.nynu.campusdemo.feature.home

import java.util.concurrent.CancellationException

internal data class ClimateFrame(val ticket: Long, val state: Climate)

/** Main-thread controller: at most one running send and one newest pending state. */
internal class ClimateFrameQueue(initial: Climate) {
    var desired = initial
        private set
    var confirmed = initial
        private set
    private var pending: Climate? = null
    private var current: ClimateFrame? = null
    private var nextTicket = 0L

    fun edit(change: (Climate) -> Climate): Boolean {
        val next = change(desired)
        if (next == desired) return false
        desired = next
        pending = next
        return true
    }

    fun begin(): ClimateFrame? {
        if (current != null) return null
        val next = pending ?: return null
        return ClimateFrame(++nextTicket, next).also {
            pending = null
            current = it
        }
    }

    /** Returns null for a stale completion and false when a newer intent owns the UI. */
    fun complete(ticket: Long, sent: Boolean): Boolean? {
        val frame = current?.takeIf { it.ticket == ticket } ?: return null
        current = null
        val latest = pending == null
        if (sent) confirmed = frame.state else if (latest) desired = confirmed
        return latest
    }
}

internal enum class ClimateEditOutcome { NO_EMITTER, UNCHANGED, QUEUED }

internal fun offerClimateEdit(supported: Boolean?, frames: ClimateFrameQueue, transform: (Climate) -> Climate) =
    if (supported != true) ClimateEditOutcome.NO_EMITTER
    else if (frames.edit(transform)) ClimateEditOutcome.QUEUED else ClimateEditOutcome.UNCHANGED

internal enum class ClimateSendOutcome(val sent: Boolean) {
    FAILED(false), SENT(true), SENT_NOT_SAVED(true)
}

/** Saving is not hardware acknowledgment; it must not cause resending a successful frame. */
internal fun sendClimateFrame(
    state: Climate,
    transmit: (Climate) -> Unit,
    persist: (Climate) -> Unit,
): ClimateSendOutcome {
    if (!tryClimateEffect { transmit(state) }) return ClimateSendOutcome.FAILED
    return if (tryClimateEffect { persist(state) }) ClimateSendOutcome.SENT
        else ClimateSendOutcome.SENT_NOT_SAVED
}

private inline fun tryClimateEffect(effect: () -> Unit): Boolean = try {
    effect()
    true
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    false
}
