package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.water.waterFavoriteShelf
import cn.nynu.campusdemo.feature.home.utilityProjection

class WaterFavoriteShelfTest {
    private fun shelf(vararg settings: Pair<String, Any>): JSONArray {
        val input = JSONObject().put("devices", JSONObject()
            .put("000001", JSONObject().put("favorite", true).put("label", "东门"))
            .put("000002", JSONObject().put("favorite", true).put("label", "东门"))
            .put("000003", JSONObject().put("favorite", false))
            .put("bad", JSONObject().put("favorite", true))
            .put("000004", JSONObject().put("favorite", "true")))
        for ((key,value) in settings) input.put(key,value)
        return waterFavoriteShelf(input).getJSONArray("rows")
    }

    @Test fun sameDisplayNameRetainsIndependentIdsAndCurrentMark() {
        val rows = shelf("current" to "000002")
        assertEquals(2,rows.length())
        val byId = (0 until rows.length()).associate { rows.getJSONObject(it).let { row -> row.getString("id") to row } }
        assertEquals("东门",byId.getValue("000001").getString("label"))
        assertEquals("东门",byId.getValue("000002").getString("label"))
        assertTrue(byId.getValue("000001").getBoolean("selectable"))
        assertFalse(byId.getValue("000002").getBoolean("selectable"))
        assertEquals("当前设备",byId.getValue("000002").getString("detail"))
    }

    @Test fun lockedSelectionDoesNotDistortLocalBookmarkInventory() {
        val rows = shelf("selectionUnavailable" to true)
        assertEquals(2,rows.length())
        for (i in 0 until rows.length()) assertFalse(rows.getJSONObject(i).getBoolean("selectable"))
    }

    @Test fun existingLabelFallbackAndWaterOnlyScope() {
        val input = JSONObject().put("devices", JSONObject().put("000001",JSONObject().put("favorite",true)))
        val row = utilityProjection("water","favoriteShelf",input)!!.getJSONArray("rows").getJSONObject(0)
        assertEquals("000001", row.getString("label"))
        assertNull(utilityProjection("ujing","favoriteShelf",input))
    }
}
