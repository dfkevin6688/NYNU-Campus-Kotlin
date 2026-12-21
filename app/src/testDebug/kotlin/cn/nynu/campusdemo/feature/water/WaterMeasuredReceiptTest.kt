package cn.nynu.campusdemo.feature.water

import org.junit.Assert.*
import org.junit.Test

class WaterMeasuredReceiptTest {
    private fun bill(id: String, did: String, time: Long) =
        WaterBillRow(id, "¥0.00", "", "水控/直饮机设备(一号)消费", time, did = did)

    @Test fun matchesOnlyUniqueExactDeviceAndTimeInBothDirections() {
        val one = WaterMeasuredPour("did-1", 100_000L, 120_000L, 420)
        val correct = bill("a", "did-1", 120_000L)
        val wrong = bill("b", "did-2", 120_000L)
        assertEquals(mapOf("a" to 420), matchWaterVolumes(listOf(correct, wrong), listOf(one)))
        assertTrue(matchWaterVolumes(listOf(correct, correct.copy(id = "c")), listOf(one)).isEmpty())
        assertTrue(matchWaterVolumes(listOf(correct), listOf(one, one.copy(startedAt = 101_000L))).isEmpty())
        assertTrue(matchWaterVolumes(listOf(correct.copy(millis = 150_001L)), listOf(one)).isEmpty())
        assertTrue(matchWaterVolumes(listOf(correct.copy(did = "")), listOf(one)).isEmpty())
        assertTrue(matchWaterVolumes(listOf(correct.copy(msg = "设备押金")), listOf(one)).isEmpty())
    }

    @Test fun doesNotGuessWhenProviderPageMayHideCompetingBills() {
        val one = WaterMeasuredPour("did-1", 100_000L, 120_000L, 420)
        val bills = listOf(bill("a", "did-1", 110_000L), bill("b", "did-2", 105_000L), bill("c", "did-2", 100_000L))
        assertTrue(matchWaterVolumes(bills, listOf(one)).isEmpty())
        assertEquals(mapOf("a" to 420), matchWaterVolumes(bills.dropLast(1) + bill("c", "did-2", 99_999L), listOf(one)))
    }

    @Test fun calibratedContinuousObservationCompletesAndCannotBeReused() {
        assertNull(verifiedWaterMeterUnit("unknown"))
        val meter = WaterMeterObservation("did-1", WaterMeterUnit.LITRE, 100.0, 100_000)
        assertNull(meter.observe(100.0, 99, 102_000).volumeMl)
        assertEquals(250, meter.observe(100.25, 1, 104_000).volumeMl)
        val complete = meter.observe(100.42, 99, 106_000)
        assertEquals(WaterMeasuredPour("did-1", 100_000, 106_000, 420), complete.completed)
        assertNull(meter.observe(100.42, 99, 108_000).completed)
    }

    @Test fun droppingOrMissingMeterReadingAndStatusGapsAreNotFinalVolumes() {
        fun meter() = WaterMeterObservation("did-1", WaterMeterUnit.MILLILITRE, 1_000.0, 100_000)
        for ((out, end) in listOf(null to 104_000L, 1_100.0 to 104_000L, 1_250.0 to 109_001L)) {
            val stream = meter()
            assertEquals(200, stream.observe(1_200.0, 1, 102_000).volumeMl)
            assertNull(stream.observe(out, 99, end).completed)
        }
        assertNull(meter().observe(1_500.0, 99, 102_000).completed)
    }
}
