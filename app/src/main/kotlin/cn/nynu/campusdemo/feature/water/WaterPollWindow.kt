package cn.nynu.campusdemo.feature.water

/** Monotonic deadline is independent of successful network responses. Only one read at a time. */
internal class WaterPollWindow(private val now: () -> Long) {
    private var until: Long? = null
    private var generation = 0L
    private var active: Long? = null
    private var foreground = false

    @Synchronized fun begin() { generation++; until = now() + 120_000L }
    @Synchronized fun stop() { generation++; until = null }
    @Synchronized fun visible(value: Boolean) { if (foreground != value) generation++; foreground = value }
    @Synchronized fun expire(): Boolean {
        if (until?.let { now() >= it } != true) return false
        stop()
        return true
    }
    @Synchronized fun acquire(): Long? {
        if (!foreground || active != null || until?.let { now() < it } != true) return null
        return generation.also { active = it }
    }
    @Synchronized fun current(ticket: Long) =
        foreground && generation == ticket && active == ticket && until?.let { now() < it } == true
    @Synchronized fun release(ticket: Long) { if (active == ticket) active = null }
}

internal fun waterDeadline(ms: Long, tick: Long = android.os.SystemClock.elapsedRealtime()): Long =
    if (ms <= 0L) 0L else tick + ms.coerceAtMost(86_400_000L)

internal fun waterRemainingMinutes(deadline: Long, tick: Long): Long =
    ((deadline - tick).coerceAtLeast(0L) + 59_999L) / 60_000L
