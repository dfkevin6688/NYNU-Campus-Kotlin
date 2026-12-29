package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.LaundryCatalogue

class LaundryCatalogueTest {
    @Test fun nearbyQueryPreservesBranchRadiusAndBuildingKeyword() {
        val east = LaundryCatalogue.nearbyQuery("east-lat", "east-lon", "450", null)
        assertEquals(listOf("lat", "lont", "scope", "page", "size", "mode"), east.keys.toList())
        assertEquals("east-lon", east["lont"])
        assertEquals("450", east["scope"])
        assertFalse(east.containsKey("keyword"))
        val a = LaundryCatalogue.nearbyQuery("lat", "lon", "2000", "7A")
        val b = LaundryCatalogue.nearbyQuery("lat", "lon", "2000", "7B")
        assertEquals(a.toMutableMap().apply { put("keyword", "7B") }, b)
        assertEquals("7A", a["keyword"])
    }

    @Test fun noPayloadAndUnknownListStayDifferentFromEmptyResults() {
        assertNull(LaundryCatalogue.snapshot(null))
        val partial = JSONObject().put("storeList", JSONObject.NULL)
        assertSame(partial, LaundryCatalogue.snapshot(partial))
        assertEquals(0, LaundryCatalogue.snapshot(JSONObject().put("storeList", JSONArray()))
            ?.getJSONArray("storeList")?.length())
    }

    @Test fun stripsUnknownFieldsAndPreservesUnknownVersusZero() {
        val input = JSONObject("""{"storeList":[null,{"id":null},{"id":7,"name":"7A","internal":"omit","storeInfo":[{"num":2,"access":0}]},{"id":"8","name":"7B","distance":0,"storeInfo":[{"num":1}]}],"unknown":"omit"}""")
        val out = LaundryCatalogue.snapshot(input)!!
        assertFalse(out.has("unknown"))
        val rows = out.getJSONArray("storeList")
        assertEquals(2, rows.length())
        val a = rows.getJSONObject(0)
        val b = rows.getJSONObject(1)
        assertEquals("7", a.getString("id"))
        assertEquals("7A", a.getString("name"))
        assertEquals("", a.getString("distance"))
        assertFalse(a.has("internal"))
        assertEquals(0, a.getJSONArray("storeInfo").getJSONObject(0).getInt("access"))
        assertEquals("7B", b.getString("name"))
        assertEquals("0", b.getString("distance"))
        assertFalse(b.getJSONArray("storeInfo").getJSONObject(0).has("access"))
    }
}
