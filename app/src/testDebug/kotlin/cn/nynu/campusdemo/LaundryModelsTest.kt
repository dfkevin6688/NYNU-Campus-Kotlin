package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.laundryModels

class LaundryModelsTest {
    @Test fun coreMappingAndFiltering() {
        val devices = JSONArray()
            .put(JSONObject().put("device", JSONObject().put("deviceTypeName", "洗衣机").put("free", 2).put("total", "5").put("waitTime", 10)))
            .put(JSONObject().put("device", JSONObject().put("deviceTypeName", "烘干机").put("free", 1)))
            .put(JSONObject().put("device", JSONObject().put("deviceTypeName", "").put("free", 1)))
            .put(JSONObject().put("device", JSONObject().put("deviceTypeName", "洗鞋机").put("free", 1)))
        val out = laundryModels(JSONObject().put("devices", devices))
        val rows = out.getJSONArray("rows")
        assertEquals(1, rows.length())
        val r = rows.getJSONObject(0)
        assertEquals("洗衣机", r.getString("name"))
        assertEquals(2, r.getInt("free"))
        assertEquals(5, r.getInt("total"))
        assertEquals(10, r.getInt("wait"))
    }
    @Test fun invalidCountsBecomeNull() {
        val d1 = JSONObject().put("deviceTypeName", "洗衣机").put("free", "").put("total", -1).put("waitTime", "abc")
        val d2 = JSONObject().put("deviceTypeName", "洗衣机").put("total", 3)
        val devices = JSONArray().put(JSONObject().put("device", d1)).put(JSONObject().put("device", d2))
        val rows = laundryModels(JSONObject().put("devices", devices)).getJSONArray("rows")
        assertEquals(2, rows.length())
        val r1 = rows.getJSONObject(0)
        assertTrue(r1.isNull("free"))
        assertTrue(r1.isNull("total"))
        assertTrue(r1.isNull("wait"))
        val r2 = rows.getJSONObject(1)
        assertTrue(r2.isNull("free"))
        assertEquals(3, r2.getInt("total"))
        assertTrue(r2.isNull("wait"))
    }
    @Test fun nonIntegerCountsBecomeNullAndZeroAccepted() {
        val valid = JSONObject().put("deviceTypeName", "洗衣机").put("free", 0).put("total", "0").put("waitTime", 0)
        val invalid = JSONObject().put("deviceTypeName", "洗衣机").put("free", 2.5).put("total", "3.7").put("waitTime", true)
        val devices = JSONArray().put(JSONObject().put("device", valid)).put(JSONObject().put("device", invalid))
        val rows = laundryModels(JSONObject().put("devices", devices)).getJSONArray("rows")
        assertEquals(2, rows.length())
        val r1 = rows.getJSONObject(0)
        assertEquals(0, r1.getInt("free"))
        assertEquals(0, r1.getInt("total"))
        assertEquals(0, r1.getInt("wait"))
        val r2 = rows.getJSONObject(1)
        assertTrue(r2.isNull("free"))
        assertTrue(r2.isNull("total"))
        assertTrue(r2.isNull("wait"))
    }
    @Test fun missingOrNonArrayDevicesYieldEmptyRows() {
        assertEquals(0, laundryModels(JSONObject()).getJSONArray("rows").length())
        assertEquals(0, laundryModels(JSONObject().put("devices", "x")).getJSONArray("rows").length())
    }
    @Test fun skipsEntriesWithoutDeviceAndExcludedNames() {
        val devices = JSONArray()
            .put(JSONObject().put("foo", 1))
            .put(JSONObject().put("device", JSONObject().put("deviceTypeName", "智能烘干机")))
            .put(JSONObject().put("device", JSONObject().put("deviceTypeName", "干衣机")))
            .put(JSONObject().put("device", JSONObject().put("deviceTypeName", "吹风机")))
            .put(JSONObject().put("device", JSONObject().put("deviceTypeName", "洗鞋机")))
            .put(JSONObject().put("device", JSONObject().put("deviceTypeName", "洗衣机").put("free", 1)))
        val rows = laundryModels(JSONObject().put("devices", devices)).getJSONArray("rows")
        assertEquals(1, rows.length())
        assertEquals("洗衣机", rows.getJSONObject(0).getString("name"))
    }
}
