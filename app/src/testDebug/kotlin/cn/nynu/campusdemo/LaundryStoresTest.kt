package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.laundryStores

class LaundryStoresTest {
    private fun store(id: Any?, name: Any?, info: JSONArray, distance: Any? = null) = JSONObject().apply {
        if (id != null) put("id", id); if (name != null) put("name", name)
        put("storeInfo", info); if (distance != null) put("distance", distance)
    }
    private fun type(category: Int, access: Any? = null, num: Any? = null) = JSONObject().apply {
        put("category", category); if (access != null) put("access", access); if (num != null) put("num", num)
    }
    private fun info(vararg types: JSONObject) = JSONArray().apply { types.forEach { put(it) } }
    private fun input(building: String, other: Boolean, stores: JSONArray) =
        JSONObject().put("building", building).put("other", other).put("stores", stores)
    private fun rows(building: String, other: Boolean, stores: JSONArray) =
        laundryStores(input(building, other, stores)).getJSONArray("rows")

    @Test fun exactBuildingAndMapping() {
        val stores = JSONArray()
            .put(store(2, "西区-7B5楼1", info(type(1, 3, 5), type(2, 99, 99)), 0.1234))
            .put(store(1, "西区8-4B1", info(type(1, 8, 9)), 0.5))
            .put(store("bad", "", info(type(1, 1, 1))))
            .put(store(4, "西区-7B5楼2", info(type(1, 2, 4), type(1, 1, 6)), 1))
            .put(store(5, "西区-7B5楼3", info(type(2, 1, 1))))
            .put(store(6, "西区-7B5楼4", info(), -0.1))
        val r = rows("西区 7B", false, stores)
        assertEquals(3, r.length())
        r.getJSONObject(0).also { assertEquals("2", it.getString("id")); assertEquals(3, it.getInt("free")); assertEquals(5, it.getInt("total")); assertEquals(123, it.getInt("distance")) }
        r.getJSONObject(1).also { assertEquals("4", it.getString("id")); assertEquals(3, it.getInt("free")); assertEquals(10, it.getInt("total")); assertEquals(1000, it.getInt("distance")) }
        r.getJSONObject(2).also { assertEquals("6", it.getString("id")); assertTrue(it.isNull("free")); assertTrue(it.isNull("total")); assertTrue(it.isNull("distance")) }
    }

    @Test fun otherKeepsUnknownAreaAndRequiresCategoryOne() {
        val stores = JSONArray()
            .put(store("a", "7B5楼1", info(type(1, 4, 8)), 0.25))
            .put(store("b", "西区-7B5楼1", info(type(1, 1, 1))))
            .put(store("c", "11号楼1楼", info(type(2, 1, 1))))
            .put(store("d", "7B5楼2", info()))
            .put(store("e", "7B5楼3", info(type(1, null, 2))))
        val r = rows("西区 7B", true, stores)
        assertEquals(2, r.length())
        r.getJSONObject(0).also { assertEquals("a", it.getString("id")); assertEquals(4, it.getInt("free")); assertEquals(8, it.getInt("total")); assertEquals(250, it.getInt("distance")) }
        r.getJSONObject(1).also { assertEquals("e", it.getString("id")); assertTrue(it.isNull("free")); assertEquals(2, it.getInt("total")); assertTrue(it.isNull("distance")) }
    }

    @Test fun duplicateIdKeepsFirstPositionAndLastValue() {
        val stores = JSONArray()
            .put(store(7, "西区-7B5楼1", info(type(1, 1, 2)), 0.5))
            .put(store(8, "西区-7B5楼2", info(type(1, 5, 6)), 1))
            .put(store(7, "西区-7B5楼3", info(type(1, 9, 10)), 0.25))
        val r = rows("西区 7B", false, stores)
        assertEquals(2, r.length())
        r.getJSONObject(0).also { assertEquals("7", it.getString("id")); assertEquals("西区-7B5楼3", it.getString("name")); assertEquals(9, it.getInt("free")); assertEquals(10, it.getInt("total")); assertEquals(250, it.getInt("distance")) }
        r.getJSONObject(1).also { assertEquals("8", it.getString("id")); assertEquals(5, it.getInt("free")); assertEquals(6, it.getInt("total")); assertEquals(1000, it.getInt("distance")) }
    }

    @Test fun missingCountsOnlyNullAffectedSums() {
        val stores = JSONArray()
            .put(store("x", "西区-7B5楼1", info(type(1, 1, 2), type(1, null, 3)), 2.5))
            .put(store("y", "西区-7B5楼2", info(type(1, 2, null)), 0.001))
            .put(store("z", "西区-7B5楼3", info()))
        val r = rows("西区 7B", false, stores)
        assertEquals(3, r.length())
        r.getJSONObject(0).also { assertTrue(it.isNull("free")); assertEquals(5, it.getInt("total")); assertEquals(2500, it.getInt("distance")) }
        r.getJSONObject(1).also { assertEquals(2, it.getInt("free")); assertTrue(it.isNull("total")); assertEquals(1, it.getInt("distance")) }
        r.getJSONObject(2).also { assertTrue(it.isNull("free")); assertTrue(it.isNull("total")); assertTrue(it.isNull("distance")) }
    }
}
