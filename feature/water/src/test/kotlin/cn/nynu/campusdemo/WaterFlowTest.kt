package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.water.waterFlow

class WaterFlowTest {
    private fun input(
        b: Double?, r: Double?, f: Double, p: Double, rp: Double,
        lc: Long, n: Long, a: Boolean, t: Int, tn: Boolean
    ): JSONObject = JSONObject().apply {
        put("baseline", b ?: JSONObject.NULL); put("reading", r ?: JSONObject.NULL)
        put("flowing", f); put("peak", p); put("recordedPeak", rp)
        put("lastChange", lc); put("now", n); put("authorized", a)
        put("targetMl", t); put("targetNotified", tn)
    }

    @Test fun baselineInitializesAndIgnoresPreviousFlow() {
        val o = waterFlow(input(null, 1.2, 0.7, 0.7, 0.7, 1000L, 2000L, true, 0, false))
        assertEquals(1.2, o.getDouble("baseline"), 1e-9); assertEquals(0.0, o.getDouble("flowing"), 1e-9)
        assertEquals(0.7, o.getDouble("peak"), 1e-9); assertEquals(0.7, o.getDouble("recordedPeak"), 1e-9)
        assertEquals(1000L, o.getLong("lastChange")); assertEquals(0.0, o.getDouble("increment"), 1e-9)
        assertFalse(o.getBoolean("notify")); assertFalse(o.getBoolean("settled"))
    }

    @Test fun flowAccumulatesAndNotifiesAtTargetBoundary() {
        val o = waterFlow(input(1.0, 1.25, 0.1, 0.1, 0.05, 0L, 10000L, true, 250, false))
        assertEquals(1.0, o.getDouble("baseline"), 1e-9); assertEquals(0.25, o.getDouble("flowing"), 1e-9)
        assertEquals(0.25, o.getDouble("peak"), 1e-9); assertEquals(0.25, o.getDouble("recordedPeak"), 1e-9)
        assertEquals(10000L, o.getLong("lastChange")); assertEquals(0.20, o.getDouble("increment"), 1e-9)
        assertTrue(o.getBoolean("notify")); assertFalse(o.getBoolean("settled"))
    }

    @Test fun repeatedPeakDoesNotAccumulateAgain() {
        val o = waterFlow(input(0.0, 0.5, 0.5, 0.5, 0.5, 1000L, 2000L, true, 0, false))
        assertEquals(0.5, o.getDouble("flowing"), 1e-9); assertEquals(0.5, o.getDouble("peak"), 1e-9)
        assertEquals(0.5, o.getDouble("recordedPeak"), 1e-9); assertEquals(1000L, o.getLong("lastChange"))
        assertEquals(0.0, o.getDouble("increment"), 1e-9)
        assertFalse(o.getBoolean("notify")); assertFalse(o.getBoolean("settled"))
    }

    @Test fun belowBaselineIsIgnoredAndDoesNotEndObservation() {
        val o = waterFlow(input(2.0, 1.9, 0.3, 0.4, 0.4, 1000L, 20000L, true, 1000, false))
        assertEquals(2.0, o.getDouble("baseline"), 1e-9); assertEquals(0.3, o.getDouble("flowing"), 1e-9)
        assertEquals(0.4, o.getDouble("peak"), 1e-9); assertEquals(0.4, o.getDouble("recordedPeak"), 1e-9)
        assertEquals(1000L, o.getLong("lastChange")); assertEquals(0.0, o.getDouble("increment"), 1e-9)
        assertFalse(o.getBoolean("notify")); assertFalse(o.getBoolean("settled"))
    }


    @Test fun stableConsecutiveReadingsStopOnlyLocalObservationAfterEightSeconds() {
        var prev = 1000L
        var quiet = 1000L
        for (now in listOf(3000L, 5000L, 7000L, 9000L, 9001L)) {
            val out = waterFlow(input(1.0, 1.2, 0.2, 0.2, 0.2, 1000L, now, true, 0, false)
                .put("lastSampleAt", prev).put("quietSince", quiet))
            quiet = out.getLong("quietSince")
            prev = out.getLong("lastSampleAt")
            assertEquals(1000L, quiet)
            assertEquals(now, prev)
            assertEquals(now > 9000L, out.getBoolean("settled"))
        }
    }

    @Test fun gapOrClockRollbackRequiresFreshStableEvidence() {
        for (previous in listOf(1000L, 20001L)) {
            val out = waterFlow(input(1.0, 1.2, 0.2, 0.2, 0.2, 1000L, 20000L, true, 0, false)
                .put("lastSampleAt", previous).put("quietSince", 1000L))
            assertEquals(20000L, out.getLong("quietSince"))
            assertFalse(out.getBoolean("settled"))
        }
    }

    @Test fun renewedFlowRestartsQuietWindowAndRecordsOnlyNewPeak() {
        val out = waterFlow(input(1.0, 1.5, 0.2, 0.2, 0.2, 1000L, 9000L, true, 500, false)
            .put("lastSampleAt", 8000L).put("quietSince", 1000L))
        assertEquals(9000L, out.getLong("quietSince"))
        assertEquals(0.3, out.getDouble("increment"), 1e-9)
        assertTrue(out.getBoolean("notify"))
        assertFalse(out.getBoolean("settled"))
    }

    @Test fun missingReadNeverNotifiesOrEndsObservationEvenAfterTheTarget() {
        val out = waterFlow(input(1.0, null, 0.6, 0.6, 0.6, 1000L, 20000L, true, 250, false)
            .put("lastSampleAt", 19000L).put("quietSince", 1000L))
        assertFalse(out.getBoolean("notify"))
        assertFalse(out.getBoolean("settled"))
        assertEquals(0L, out.getLong("lastSampleAt"))
        assertEquals(0L, out.getLong("quietSince"))
    }

    @Test fun negativeReadingIsTreatedAsMissing() {
        val o = waterFlow(input(null, -0.1, 0.2, 0.2, 0.1, 1000L, 12000L, true, 0, false))
        assertTrue(o.isNull("baseline")); assertEquals(0.2, o.getDouble("flowing"), 1e-9)
        assertEquals(0.2, o.getDouble("peak"), 1e-9); assertEquals(0.1, o.getDouble("recordedPeak"), 1e-9)
        assertEquals(1000L, o.getLong("lastChange")); assertEquals(0.0, o.getDouble("increment"), 1e-9)
        assertFalse(o.getBoolean("notify")); assertFalse(o.getBoolean("settled"))
    }
}
