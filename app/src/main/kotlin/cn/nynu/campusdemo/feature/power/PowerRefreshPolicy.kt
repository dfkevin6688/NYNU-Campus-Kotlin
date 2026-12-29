package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.core.model.campusZone
import java.time.Instant
import java.time.LocalTime

/** Pure auto-entry refresh and refresh-issue policy extracted from [PowerNativeFlow]. */
internal object PowerRefreshPolicy {
    const val ENTRY_REFRESH_INTERVAL_MS = 30 * 60 * 1000L

    /** Limits automatic entry reads to one successful reading per Beijing calendar day. */
    fun entryRefreshDue(
        lastAttemptMark: Long?, lastReadingAt: Long, now: Long, lastAutomaticSuccess: Long = 0L,
    ): Boolean = PowerDailyRefreshPolicy.due(
        lastAttemptAt = lastAttemptMark ?: 0L,
        lastAutomaticSuccessAt = lastAutomaticSuccess,
        lastReadingAt = lastReadingAt,
        now = now,
    )

    /** Entry refreshes stay silent when a previous reading exists; manual/initial refreshes show the issue. */
    fun refreshIssue(entryRefresh: Boolean, hasReading: Boolean, code: String): String? =
        if (entryRefresh && hasReading) null else PowerNativeCopy.readFailure(code, hasReading)
}

/** One small, independently testable policy shared by the page and persistent background job. */
internal object PowerDailyRefreshPolicy {
    private val settlementStart = LocalTime.of(22, 40)
    private val settlementEnd = LocalTime.of(2, 30)

    fun due(lastAttemptAt: Long, lastAutomaticSuccessAt: Long, lastReadingAt: Long, now: Long): Boolean {
        if (now <= 0L || settling(now)) return false
        val today = Instant.ofEpochMilli(now).atZone(campusZone).toLocalDate()
        if (sameDay(lastAutomaticSuccessAt, today) || sameDay(lastReadingAt, today)) return false
        if (lastAttemptAt <= 0L) return true
        if (lastAttemptAt > now) return false
        return now - lastAttemptAt >= PowerRefreshPolicy.ENTRY_REFRESH_INTERVAL_MS
    }

    /** Earliest useful retry, including the settlement end and tomorrow's first retry. */
    fun nextCheckAt(lastAttemptAt: Long, lastAutomaticSuccessAt: Long, lastReadingAt: Long, now: Long): Long {
        val moment = Instant.ofEpochMilli(now).atZone(campusZone)
        val today = moment.toLocalDate()
        if (sameDay(lastAutomaticSuccessAt, today) || sameDay(lastReadingAt, today)) {
            return today.plusDays(1).atTime(settlementEnd).atZone(campusZone).toInstant().toEpochMilli()
        }
        if (settling(now)) {
            val day = if (moment.toLocalTime().isBefore(settlementEnd)) today else today.plusDays(1)
            return day.atTime(settlementEnd).atZone(campusZone).toInstant().toEpochMilli()
        }
        if (lastAttemptAt > now) return lastAttemptAt
        if (lastAttemptAt > 0L && now - lastAttemptAt < PowerRefreshPolicy.ENTRY_REFRESH_INTERVAL_MS) {
            return lastAttemptAt + PowerRefreshPolicy.ENTRY_REFRESH_INTERVAL_MS
        }
        return now
    }

    fun nextDayWithoutBinding(now: Long): Long = Instant.ofEpochMilli(now).atZone(campusZone)
        .toLocalDate().plusDays(1).atTime(4, 0).atZone(campusZone).toInstant().toEpochMilli()

    private fun settling(now: Long): Boolean {
        val time = Instant.ofEpochMilli(now).atZone(campusZone).toLocalTime()
        return !time.isBefore(settlementStart) || time.isBefore(settlementEnd)
    }

    private fun sameDay(at: Long, date: java.time.LocalDate): Boolean =
        at > 0L && Instant.ofEpochMilli(at).atZone(campusZone).toLocalDate() == date
}
