package cn.nynu.campusdemo

/** Compatibility planner's single claim per foreground opening. Uses the original host monitor. */
class LegacyHomeworkForegroundWindow(private val hostMonitor: Any) {
    private var timestamp = 0L
    private var claimed = false

    fun mark(openedAt: Long) {
        synchronized(hostMonitor) {
            timestamp = openedAt
            claimed = false
        }
    }

    fun opened(): Long = synchronized(hostMonitor) {
        if (claimed) 0L else timestamp
    }

    fun claim(openedAt: Long): Boolean = synchronized(hostMonitor) {
        if (openedAt <= 0L || openedAt != timestamp || claimed) {
            false
        } else {
            claimed = true
            true
        }
    }
}
