package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.NativeDormBinding
import cn.nynu.campusdemo.campusZone
import java.time.LocalDateTime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerDailyRefreshTest {
    private fun time(value: String) = LocalDateTime.parse(value).atZone(campusZone).toInstant().toEpochMilli()

    @Test fun aSuccessfulManualOrAutomaticReadingSuppressesAnotherAutomaticReadUntilTomorrow() {
        val now = time("2026-01-10T12:00")
        assertFalse(PowerDailyRefreshPolicy.due(0, 0, now, now))
        assertFalse(PowerDailyRefreshPolicy.due(0, now, 0, now))
        assertTrue(PowerDailyRefreshPolicy.due(0, 0, 0, now))
        assertTrue(PowerDailyRefreshPolicy.due(0, now - 86_400_000, 0, now))
    }

    @Test fun failedAutomaticReadCanRetryAfterThirtyMinutes() {
        val now = time("2026-01-10T12:30")
        val lastAttempt = now - PowerRefreshPolicy.ENTRY_REFRESH_INTERVAL_MS
        assertFalse(PowerDailyRefreshPolicy.due(lastAttempt + 1, 0, 0, now))
        assertTrue(PowerDailyRefreshPolicy.due(lastAttempt, 0, 0, now))
        assertFalse(PowerDailyRefreshPolicy.due(now + 1, 0, 0, now))
    }

    @Test fun beijingMidnightAndSettlementWindowUseNaturalLocalDates() {
        val previousDay = time("2026-01-10T23:59")
        val nextDay = time("2026-01-11T00:01")
        assertFalse(PowerDailyRefreshPolicy.due(previousDay - 86_400_000, 0, 0, previousDay))
        assertFalse(PowerDailyRefreshPolicy.due(previousDay, 0, 0, nextDay))
        assertFalse(PowerDailyRefreshPolicy.due(previousDay, 0, 0, time("2026-01-11T00:29")))
        assertFalse(PowerDailyRefreshPolicy.due(previousDay, 0, 0, time("2026-01-11T02:29")))
        assertTrue(PowerDailyRefreshPolicy.due(previousDay, 0, 0, time("2026-01-11T02:30")))
        assertFalse(PowerDailyRefreshPolicy.due(0, 0, 0, time("2026-01-11T02:29")))
        assertTrue(PowerDailyRefreshPolicy.due(0, 0, 0, time("2026-01-11T02:30")))
        assertTrue(PowerDailyRefreshPolicy.due(0, 0, 0, time("2026-01-11T22:39")))
        assertFalse(PowerDailyRefreshPolicy.due(0, 0, 0, time("2026-01-11T22:40")))
        assertEquals(time("2026-01-11T02:30"),
            PowerDailyRefreshPolicy.nextCheckAt(0, 0, 0, time("2026-01-11T01:00")))
        assertEquals(time("2026-01-12T02:30"),
            PowerDailyRefreshPolicy.nextCheckAt(0, 0, 0, time("2026-01-11T23:00")))
    }

    @Test fun dailyMarkersAreStableForOneRoomAndIsolatedByAccountEpochAndRoom() {
        fun binding(roomId: String, selectedAt: Long) = requireNotNull(NativeDormBinding.from(
            JSONObject().put("areaId", "1").put("areaName", "A").put("buildId", "2")
                .put("buildName", "B").put("roomId", roomId).put("roomName", "R")
                .put("compCode", "3").put("savedAt", selectedAt).toString(),
        ))

        val first = requireNotNull(PowerDailyRefreshKeys.forBinding("user-a", "epoch-a", binding("4", 1_000)))
        assertEquals(first, PowerDailyRefreshKeys.forBinding("user-a", "epoch-a", binding("4", 2_000)))
        assertNotEquals(first, PowerDailyRefreshKeys.forBinding("user-b", "epoch-a", binding("4", 1_000)))
        assertNotEquals(first, PowerDailyRefreshKeys.forBinding("user-a", "epoch-b", binding("4", 1_000)))
        assertNotEquals(first, PowerDailyRefreshKeys.forBinding("user-a", "epoch-a", binding("5", 1_000)))
    }

    @Test fun backgroundReaderAcceptsOnlyTheSelectedNumericRoomAndBalance() {
        val valid = """{"code":1,"data":[{"value":"4,12.34","title":"A4"}]}"""
        assertEquals("12.34", requireNotNull(PowerBackgroundReadDecoder.reading(valid, "4", 1_000)).getString("power"))
        assertFalse(PowerBackgroundReadDecoder.reading(valid, "5", 1_000) != null)
        assertFalse(PowerBackgroundReadDecoder.reading("{\"code\":0}", "4", 1_000) != null)
        assertFalse(PowerBackgroundReadDecoder.reading("{\"code\":1,\"data\":[{\"value\":\"4,n/a\"}]}", "4", 1_000) != null)
        assertFalse(PowerBackgroundReadDecoder.reading(" ".repeat(240_001), "4", 1_000) != null)
    }
}
