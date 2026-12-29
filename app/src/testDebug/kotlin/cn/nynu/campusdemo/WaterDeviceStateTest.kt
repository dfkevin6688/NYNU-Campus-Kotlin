package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.water.waterDeviceState

class WaterDeviceStateTest {
    private fun state(
        online: Any? = 1,
        out: Any? = 0.0,
        authorized: Boolean = true,
        baseline: Any? = 0.0,
        baselineBeforeStart: Boolean = true,
        flowing: Double = 1.234,
        now: Long = 1000,
        pollUntil: Long = 0
    ): JSONObject = waterDeviceState(JSONObject().apply {
        put("online", online)
        put("out", out)
        put("authorized", authorized)
        put("baseline", baseline)
        put("baselineBeforeStart", baselineBeforeStart)
        put("flowing", flowing)
        put("now", now)
        put("pollUntil", pollUntil)
    })

    @Test fun authorizedFalseAndOnlineString() {
        val s = state(online = "2", out = 0.0, authorized = false)
        assertEquals(2, s.getInt("online"))
        assertEquals(0.0, s.getDouble("reading"), 0.0)
        assertEquals("", s.getString("flow"))
        assertFalse(s.getBoolean("expired"))
    }

    @Test fun baselineNullAndInvalidOnline() {
        val s = state(online = 0, baseline = JSONObject.NULL)
        assertTrue(s.isNull("online"))
        assertEquals("<p class=\"foot\">正在读取初始流量…</p>", s.getString("flow"))
    }

    @Test fun waitingForWaterAndExpiredBoundary() {
        val s = state(flowing = 0.0, now = 5000, pollUntil = 5000)
        assertEquals("<p class=\"foot\">等待出水…</p>", s.getString("flow"))
        assertTrue(s.getBoolean("expired"))
    }

    @Test fun partialReadingUsesThreeDecimalsAndPollUntilZeroNotExpired() {
        val s = state(flowing = 1.234, baselineBeforeStart = false, now = 5000, pollUntil = 0)
        assertEquals("<p class=\"foot\">流量增量 1.234 · 授权后的部分读数</p>", s.getString("flow"))
        assertFalse(s.getBoolean("expired"))
    }

    @Test fun fullReadingUsesTwoDecimalsAndRejectsStringOutAndNegativeOut() {
        val s = state(flowing = 1.234, baselineBeforeStart = true, out = "1.5")
        assertEquals("<p class=\"water-flow\">已接 1.23 L</p>", s.getString("flow"))
        assertTrue(s.isNull("reading"))
        val t = state(out = -1.0)
        assertTrue(t.isNull("reading"))
    }
}
