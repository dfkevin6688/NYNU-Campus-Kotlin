package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.water.waterSessions

class WaterSessionsTest {
    private fun s(at: Long, did: String?, l: Double) = JSONObject().apply { put("at", at); if (did != null) put("did", did); put("liters", l) }
    private fun b(t: Long, did: String?) = JSONObject().apply { put("time", t); if (did != null) put("did", did) }
    private fun arr(vararg x: JSONObject) = JSONArray().also { a -> x.forEach { a.put(it) } }
    private fun input(s: Array<JSONObject>, a: JSONObject? = null, b: Array<JSONObject>? = null) =
        JSONObject().apply { put("sessions", arr(*s)); if (a != null) put("append", a); if (b != null) put("bills", arr(*b)) }

    @Test
    fun filtersInvalidAndAppendsValid() {
        val ss = arrayOf(s(1000, "a", 1.0), s(0, "a", 2.0), s(2000, "a", 0.0), s(3000, "b", -1.0), s(4000, null, 2.0), s(5000, "c", 1.0))
        val rs = waterSessions(input(ss, s(6000, "d", 3.5))).getJSONArray("sessions")
        assertEquals(3, rs.length())
        assertEquals(1000L, rs.getJSONObject(0).getLong("at"))
        assertEquals("d", rs.getJSONObject(2).getString("did"))
        assertEquals(3.5, rs.getJSONObject(2).getDouble("liters"), 0.0)
        assertEquals(3, rs.getJSONObject(2).length())
    }

    @Test
    fun keepsLast80() {
        val ss = (1..85).map { s(it.toLong(), "d", it.toDouble()) }.toTypedArray()
        val rs = waterSessions(input(ss, s(86, "d", 86.0))).getJSONArray("sessions")
        assertEquals(80, rs.length())
        assertEquals(7L, rs.getJSONObject(0).getLong("at"))
        assertEquals(86L, rs.getJSONObject(79).getLong("at"))
    }

    @Test
    fun matchesBillsByDeviceClosestWithin15Minutes() {
        val base = 1_600_000_000_000L
        val ss = arrayOf(s(base, "a", 1.0), s(base + 5L * 60_000, "a", 2.0), s(base + 10L * 60_000, "a", 3.0), s(base + 5L * 60_000, "b", 9.0))
        val bs = arrayOf(b(base / 1000 + 4L * 60, "a"), b(base / 1000 + 7L * 60 + 30, "a"), b(base + 26L * 60_000, "a"), b(base, null), b(base + 5L * 60_000, "b"))
        val m = waterSessions(input(ss, b = bs)).getJSONArray("matched")
        assertEquals(5, m.length())
        assertEquals(2.0, m.getDouble(0), 0.0)
        assertEquals(2.0, m.getDouble(1), 0.0)
        assertTrue(m.isNull(2)); assertTrue(m.isNull(3))
        assertEquals(9.0, m.getDouble(4), 0.0)
    }

    @Test
    fun ignoresInvalidAppendAndHonors15MinuteBoundary() {
        val base = 1_700_000_000_000L
        val out = waterSessions(input(arrayOf(s(base, "x", 5.0)), s(base + 1000, "x", 0.0), arrayOf(b(base + 15L * 60_000, "x"), b(base + 15L * 60_000 + 1, "x"))))
        assertEquals(1, out.getJSONArray("sessions").length())
        assertEquals(5.0, out.getJSONArray("matched").getDouble(0), 0.0)
        assertTrue(out.getJSONArray("matched").isNull(1))
    }
}
