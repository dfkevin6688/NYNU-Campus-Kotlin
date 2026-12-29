package cn.nynu.campusdemo

import java.io.IOException
import java.io.InterruptedIOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.LaundryAvailability
import cn.nynu.campusdemo.feature.laundry.laundryModels

class LaundryAvailabilityTest {
    private val failure = JSONObject().put("code", 1614)
    private val expired = JSONObject().put("code", 401)

    private fun reply(key: String, vararg items: Any) = JSONObject().put("code", 200)
        .put("data", JSONObject().put(key, JSONArray(items.toList())))

    @Test fun nearbyChoosesOnlyFavoriteAndWashingMachinesAndPreservesUnknownCounts() {
        val stores = reply("storeList",
            JSONObject("""{"id":"B","storeInfo":[{"category":1,"access":100}]}"""),
            JSONObject("""{"id":"A","storeInfo":[{"category":2},{"category":1,"access":0,"num":3},{"category":1,"deviceTypeName":"滚筒"}]}"""))
        val result = LaundryAvailability.lookup("A", 0, " 7A ", {
            assertEquals("7A", it)
            stores
        }) { _, _ -> error("unnecessary fallback") }
        val rows = laundryModels(result.getJSONObject("data")).getJSONArray("rows")
        assertEquals(2, rows.length())
        assertEquals("洗衣机", rows.getJSONObject(0).getString("name"))
        assertEquals(0, rows.getJSONObject(0).getInt("free"))
        assertEquals(3, rows.getJSONObject(0).getInt("total"))
        assertTrue(rows.getJSONObject(1).isNull("free"))
        assertTrue(rows.getJSONObject(1).isNull("total"))
    }

    @Test fun knownTypeSkipsNearbyAndPreservesOriginalDeviceData() {
        val response = reply("devices", JSONObject().put("waitTime", 15))
        assertSame(response, LaundryAvailability.lookup("A", 8, "7A", { error("unexpected") }) { path, query ->
            assertEquals("devices/reserve", path)
            assertEquals(mapOf("storeId" to "A", "deviceTypeId" to "8"), query)
            response
        })
    }

    @Test fun missingTypeFallsBackInOrderAndDoesNotCopyOtherStoresOrPrivateFields() {
        val calls = mutableListOf<String>()
        val result = LaundryAvailability.lookup("A", 0, "7B", {
            calls += it
            reply("storeList", JSONObject("""{"id":"B","storeInfo":[{"category":1}]}"""))
        }) { path, query ->
            calls += path
            assertEquals(mapOf("storeId" to "A"), query)
            if (path == "devices/reserve") failure else reply("deviceTags",
                JSONObject("""{"deviceTypeName":"普通","idleNum":2,"totalNum":4,"other":"ignored"}"""))
        }
        assertEquals(listOf("7B", "devices/reserve", "app/washer/store/info"), calls)
        val device = result.getJSONObject("data").getJSONArray("devices").getJSONObject(0).getJSONObject("device")
        assertEquals(2, device.getInt("free"))
        assertEquals(4, device.getInt("total"))
        assertFalse(device.has("other"))
    }

    @Test fun authenticationFailureStopsAtEveryStage() {
        for (stop in 1..3) {
            var calls = 0
            fun next() = if (++calls == stop) expired else failure
            assertSame(expired, LaundryAvailability.lookup("A", 0, "7A", { next() }) { _, _ -> next() })
            assertEquals(stop, calls)
        }
    }

    @Test fun emptyOrMalformedTagsDoNotTurnFailureIntoSuccess() {
        for (bad in listOf(failure, reply("deviceTags"), reply("deviceTags", "bad"))) {
            assertSame(failure, LaundryAvailability.lookup("A", 0, null, { error("unexpected") }) { path, _ ->
                if (path == "devices/reserve") failure else bad
            })
        }
    }

    @Test fun exceptionsAndCancellationDoNotTriggerMoreRequests() {
        assertThrows(IOException::class.java) {
            LaundryAvailability.lookup("A", 0, "7A", { throw IOException() }) { _, _ -> error("unexpected") }
        }
        try {
            assertThrows(InterruptedIOException::class.java) {
                LaundryAvailability.lookup("A", 0, "7A", {
                    Thread.currentThread().interrupt()
                    failure
                }) { _, _ -> error("cancelled") }
            }
        } finally { Thread.interrupted() }
    }
}
