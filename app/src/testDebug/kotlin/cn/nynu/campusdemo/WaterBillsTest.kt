package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.water.waterBills

class WaterBillsTest {
    @Test
    fun mapsCoreBillsAndPreservesIndexes() {
        val bills = JSONArray()
            .put(JSONObject().put("did", 16)
                .put("msg", "水控／直饮机设备（A区01）")
                .put("time", 1_700_000_000L)
                .put("payment", "12.3")
                .put("scoreDiscount", JSONArray().put(2).put("1.5")))
            .put("ignore")
            .put(JSONObject().put("did", 20)
                .put("msg", "水控/直饮机设备(B2)")
                .put("time", 1_700_000_000_001L)
                .put("payment", 0)
                .put("scoreDiscount", JSONArray().put(3)))
        val rows = waterBills(JSONObject().put("bills", bills)).getJSONArray("rows")
        assertEquals(2, rows.length())
        val r0 = rows.getJSONObject(0)
        assertEquals(0, r0.getInt("index"))
        assertEquals("16", r0.getString("did"))
        assertEquals("A区01", r0.getString("location"))
        assertEquals(1_700_000_000_000L, r0.getLong("time"))
        assertEquals("¥12.30", r0.getString("payment"))
        assertEquals("¥3.50", r0.getString("discount"))
        assertEquals("积分抵扣 ¥3.50", r0.getString("tag"))
        val r1 = rows.getJSONObject(1)
        assertEquals(2, r1.getInt("index"))
        assertEquals("B2", r1.getString("location"))
        assertEquals(1_700_000_000_001L, r1.getLong("time"))
        assertEquals("¥0.00", r1.getString("payment"))
        assertEquals("¥3.00", r1.getString("discount"))
        assertEquals("纯积分", r1.getString("tag"))
    }

    @Test
    fun fallsBackForInvalidOrMissingFields() {
        val bills = JSONArray()
            .put(JSONObject().put("did", 7).put("msg", "no location").put("time", -5).put("payment", -1))
            .put(JSONObject().put("did", 8).put("msg", "水控/直饮机设备()").put("time", "bad")
                .put("payment", 10).put("scoreDiscount", JSONArray().put(1).put(-2).put("bad").put("2.5")))
        val rows = waterBills(JSONObject().put("bills", bills)).getJSONArray("rows")
        val r0 = rows.getJSONObject(0)
        assertEquals("", r0.getString("location"))
        assertEquals(0L, r0.getLong("time"))
        assertEquals("未提供", r0.getString("payment"))
        assertEquals("未提供", r0.getString("discount"))
        assertEquals("", r0.getString("tag"))
        val r1 = rows.getJSONObject(1)
        assertEquals("", r1.getString("location"))
        assertEquals(0L, r1.getLong("time"))
        assertEquals("¥10.00", r1.getString("payment"))
        assertEquals("¥3.50", r1.getString("discount"))
        assertEquals("积分抵扣 ¥3.50", r1.getString("tag"))
    }

    @Test
    fun extractsTrimmedLocationFromMatchingMessages() {
        val bills = JSONArray()
            .put(JSONObject().put("did", "a").put("msg", "前缀 水控／直饮机设备（ 东区 1 号 ） 后缀"))
            .put(JSONObject().put("did", "b").put("msg", "水控 / 直饮机设备(西-02)"))
        val rows = waterBills(JSONObject().put("bills", bills)).getJSONArray("rows")
        assertEquals("东区 1 号", rows.getJSONObject(0).getString("location"))
        assertEquals("西-02", rows.getJSONObject(1).getString("location"))
    }

    @Test
    fun treatsBoundaryTimeAsMillisAndSmallerAsSeconds() {
        val bills = JSONArray()
            .put(JSONObject().put("did", "a").put("time", 1_700_000_000L))
            .put(JSONObject().put("did", "b").put("time", 100_000_000_000L))
            .put(JSONObject().put("did", "c").put("time", 1_700_000_000_000L))
            .put(JSONObject().put("did", "d").put("time", 0))
        val rows = waterBills(JSONObject().put("bills", bills)).getJSONArray("rows")
        assertEquals(1_700_000_000_000L, rows.getJSONObject(0).getLong("time"))
        assertEquals(100_000_000_000L, rows.getJSONObject(1).getLong("time"))
        assertEquals(1_700_000_000_000L, rows.getJSONObject(2).getLong("time"))
        assertEquals(0L, rows.getJSONObject(3).getLong("time"))
    }
}
