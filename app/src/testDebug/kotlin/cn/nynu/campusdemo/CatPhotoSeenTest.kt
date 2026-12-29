package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.catPhotoSeen

class CatPhotoSeenTest {
    @Test fun oldAndCurrentRecordsUseTheSameBaseline() {
        val items = JSONArray()
        for (id in listOf("a", "b", "c", "d", "e")) items.put(JSONObject().put("id", id).put("total", 5))
        val seen = JSONObject().put("a", 2).put("b", JSONObject().put("total", 1))
            .put("c", 7).put("d", "1")
        val out = catPhotoSeen(JSONObject().put("items", items).put("seen", seen)).getJSONArray("added")
        assertEquals(listOf(3,4,0,0,0), (0 until out.length()).map { out.getInt(it) })
    }

    @Test fun badTotalsDoNotInventNewPhotosOrChangeIndexes() {
        val items = JSONArray().put(JSONObject.NULL)
        for (n in listOf(-1, 0.1, 1L shl 53, "2", 3)) items.put(JSONObject().put("id", "a").put("total", n))
        val input = JSONObject().put("items", items).put("seen", JSONObject().put("a", 0))
        val result = catPhotoSeen(input).getJSONArray("added")
        assertEquals(listOf(0,0,0,0,0,3), (0 until result.length()).map { result.getInt(it) })
    }
}
