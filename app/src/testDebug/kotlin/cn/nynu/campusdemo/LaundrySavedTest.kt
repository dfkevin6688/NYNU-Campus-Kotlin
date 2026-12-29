package cn.nynu.campusdemo
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.laundrySaved

class LaundrySavedTest {
    private fun o(vararg p: Pair<String, Any>) = JSONObject().apply { p.forEach { put(it.first, it.second) } }
    private fun a(vararg x: Any) = JSONArray().apply { x.forEach { put(it) } }
    private fun ins(x: JSONArray) = (0 until x.length()).map { x.getInt(it) }
    private fun strs(x: JSONArray) = (0 until x.length()).map { x.getString(it) }
    private fun input(w: JSONArray, s: JSONArray, r: JSONArray = JSONArray(), n: JSONArray = JSONArray()) =
        o("washers" to w, "stores" to s, "recent" to r, "nearby" to n)

    @Test fun visibleFiltersByIdThenUniqueNameFallback() {
        val stores = a(o("id" to "7A", "name" to "S1", "total" to 1), o("id" to "7B", "name" to "S2", "total" to 1),
            o("id" to "9", "name" to "S3", "total" to 1), o("id" to "10", "name" to "S3", "total" to 2),
            o("id" to "", "name" to "Unique", "total" to 1), o("id" to "X", "name" to "Target", "total" to 1))
        val washers = a(o("id" to "w1", "storeId" to "7A", "store" to "Target"), o("id" to "w2", "storeId" to "", "store" to "S2"),
            o("id" to "w3", "storeId" to "", "store" to "S3"), o("id" to "w4", "storeId" to "7B", "store" to "S1"))
        val out = laundrySaved(input(washers, stores))
        assertEquals(listOf(3, 4, 5), ins(out.getJSONArray("visible")))
    }

    @Test fun recentKeepsFirstPlaceAndLaterOverrideControlsFiltering() {
        val washers = a(o("id" to "m1", "storeId" to "7A", "store" to "A"), o("id" to "m2", "storeId" to "", "store" to ""))
        val recent = a(o("id" to "m1", "storeId" to "7B", "store" to "B"), o("id" to "m2", "storeId" to "8", "store" to "Eight"),
            o("id" to "m3", "storeId" to "", "store" to "X"))
        val nearby = a(o("id" to "7B", "name" to "B", "total" to 1))
        val out = laundrySaved(input(washers, a(), recent, nearby))
        assertEquals(listOf("m2", "m3"), strs(out.getJSONArray("recent")))
    }

    @Test fun nearbyMatchingUsesStoreIdOnlyWhenPresentAndDoesNotConfuse7AWith7B() {
        val washers = a(o("id" to "a", "storeId" to "7A", "store" to "Different"), o("id" to "b", "storeId" to "7B", "store" to "Alpha"),
            o("id" to "c", "storeId" to "", "store" to "NoId"), o("id" to "d", "storeId" to "", "store" to "Other"))
        val nearby = a(o("id" to "7A", "name" to "Alpha", "total" to 1), o("id" to "7C", "name" to "NoId", "total" to 1))
        val out = laundrySaved(input(washers, a(), a(), nearby))
        assertEquals(listOf("b", "d"), strs(out.getJSONArray("recent")))
    }

    @Test fun emptyStoreIsRejectedEvenWhenStoreIdExists() {
        val recent = a(o("id" to "e1", "storeId" to "7A", "store" to ""), o("id" to "e2", "storeId" to "", "store" to "Valid"),
            o("id" to "e3", "storeId" to "7C", "store" to "ValidToo"))
        val out = laundrySaved(input(a(), a(), recent, a(o("id" to "7C", "name" to "X", "total" to 1))))
        assertEquals(listOf("e2"), strs(out.getJSONArray("recent")))
    }
}
