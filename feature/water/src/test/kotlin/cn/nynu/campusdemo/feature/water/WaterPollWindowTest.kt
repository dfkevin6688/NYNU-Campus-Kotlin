package cn.nynu.campusdemo.feature.water

import org.junit.Assert.*
import org.junit.Test

class WaterPollWindowTest {
    @org.junit.Test fun cooldownUsesOriginalMonotonicDeadlineAcrossForegroundChanges() {
        val end = waterDeadline(61_000L, 300L)
        org.junit.Assert.assertEquals(2L, waterRemainingMinutes(end, 300L))
        org.junit.Assert.assertEquals(1L, waterRemainingMinutes(end, 1300L))
        org.junit.Assert.assertEquals(0L, waterRemainingMinutes(end, 99_000L))
    }

    @Test fun allFailuresStillExpireAndOldPageCannotWrite() {
        var time = 0L
        val window = WaterPollWindow { time }
        window.begin()
        assertNull(window.acquire())
        window.visible(true)
        val old = window.acquire()!!
        assertNull(window.acquire())
        window.visible(false)
        assertFalse(window.current(old))
        window.visible(true)
        window.release(old)
        repeat(15) { time += 2000; val t = window.acquire()!!; window.release(t) }
        val late = window.acquire()!!
        time = 120000
        assertFalse(window.current(late))
        assertTrue(window.expire())
        assertFalse(window.expire())
        window.release(late)
        assertNull(window.acquire())
    }
    @Test fun newAuthorizationCannotConsumeOldReading() {
        val w = WaterPollWindow { 5 }
        w.visible(true); w.begin()
        val old = w.acquire()!!
        w.stop(); w.begin()
        assertFalse(w.current(old))
        w.release(old)
        val current = w.acquire()!!
        assertNotEquals(old, current)
        assertTrue(w.current(current))
    }
}
