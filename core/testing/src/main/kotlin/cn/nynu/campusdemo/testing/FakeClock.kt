package cn.nynu.campusdemo.testing

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicReference

/**
 * Deterministic mutable clock for JVM/Robolectric tests. Time only moves when [advance] is called,
 * so freshness windows, daily rollover and request timestamps never depend on wall-clock waits.
 */
class FakeClock(
    private val initial: Instant = Instant.parse("2026-09-07T00:00:00Z"),
    private val zoneId: ZoneId = ZoneId.of("Asia/Shanghai"),
) : Clock() {
    private val current = AtomicReference(initial)

    override fun getZone(): ZoneId = zoneId

    override fun withZone(zone: ZoneId): Clock = FakeClock(current.get(), zone)

    override fun instant(): Instant = current.get()

    fun set(instant: Instant) {
        current.set(instant)
    }

    fun advance(duration: Duration) {
        current.updateAndGet { it.plus(duration) }
    }

    fun advanceMillis(millis: Long) = advance(Duration.ofMillis(millis))

    fun advanceSeconds(seconds: Long) = advance(Duration.ofSeconds(seconds))

    fun advanceDays(days: Long) = advance(Duration.ofDays(days))

    companion object {
        fun at(isoInstant: String, zone: ZoneId = ZoneOffset.UTC): FakeClock =
            FakeClock(Instant.parse(isoInstant), zone)
    }
}
