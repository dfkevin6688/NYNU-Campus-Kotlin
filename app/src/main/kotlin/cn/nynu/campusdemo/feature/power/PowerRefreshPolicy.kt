package cn.nynu.campusdemo.feature.power

/** Pure auto-entry refresh and refresh-issue policy extracted from [PowerNativeFlow]. */
internal object PowerRefreshPolicy {
    const val ENTRY_REFRESH_INTERVAL_MS = 30 * 60 * 1000L

    /**
     * Auto entry refresh is due only when the cached reading and the last auto attempt are both
     * older than 30 minutes (a failed attempt also suppresses retries for the next 30 minutes).
     * A `null` mark keeps the legacy behaviour (always due).
     */
    fun entryRefreshDue(lastAttemptMark: Long?, lastReadingAt: Long, now: Long): Boolean {
        if (lastAttemptMark == null) return true
        val latest = maxOf(lastAttemptMark, lastReadingAt)
        return latest <= 0L || now - latest >= ENTRY_REFRESH_INTERVAL_MS
    }

    /** Entry refreshes stay silent when a previous reading exists; manual/initial refreshes show the issue. */
    fun refreshIssue(entryRefresh: Boolean, hasReading: Boolean, code: String): String? =
        if (entryRefresh && hasReading) null else PowerNativeCopy.readFailure(code, hasReading)
}
