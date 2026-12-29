package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import cn.nynu.campusdemo.feature.library.CatalogueClient

class CatalogueClientTest {
    private fun ok(data: JSONObject? = null): JSONObject =
        JSONObject().put("success", true).apply { if (data != null) put("data", data) }
    private fun group(code: String = "G") = ok(JSONObject().put("groupCode", code))
    @Test fun routesAndParsesParams() {
        val paths = mutableListOf<String>()
        val groups = mutableListOf<String>()
        val bodies = mutableListOf<JSONObject?>()
        val client = CatalogueClient { path, g, body ->
            paths += path; groups += g; bodies += body
            if (path.endsWith("getGroupCode")) group("G") else ok()
        }
        val r = client.query("search", """{"q":"a"}""")
        assertTrue(r.getBoolean("success"))
        client.query("items", """{"page":2}""")
        client.query("covers", "{}")
        assertEquals(listOf(
            "/find/homePage/getGroupCode",
            "/find/unify/search",
            "/find/physical/groupitems",
            "/find/unify/getPItemAndOnShelfCountAndDuxiuImageUrl"
        ), paths)
        assertEquals(listOf("", "G", "G", "G"), groups)
        assertEquals("", bodies[0]!!.getString("mappingPath"))
        assertEquals("a", bodies[1]!!.getString("q"))
        assertEquals(2, bodies[2]!!.getInt("page"))
        assertEquals(0, bodies[3]!!.length())
    }
    @Test fun dictMapsLocationsOnly() {
        val seen = mutableListOf<JSONObject?>()
        val calls = AtomicInteger()
        val client = CatalogueClient { path, _, body ->
            if (path.endsWith("getGroupCode")) group() else {
                assertEquals("/find/groupResource/dict", path)
                seen += body
                if (calls.incrementAndGet() == 1) ok(JSONObject().put("locationId", JSONArray().put(7).put(9)))
                else ok(JSONObject())
            }
        }
        val r1 = client.query("dict", null)
        val r2 = client.query("dict", null)
        assertEquals(1, r1.length())
        assertEquals(7, r1.getJSONArray("locations").getInt(0))
        assertEquals(9, r1.getJSONArray("locations").getInt(1))
        assertEquals(0, r2.getJSONArray("locations").length())
        assertEquals(2, seen.size)
        assertTrue(seen.all { it == null })
    }
    @Test fun nullParamsBecomeEmptyObject() {
        var body: JSONObject? = null
        val client = CatalogueClient { path, _, b ->
            if (path.endsWith("getGroupCode")) group() else { body = b; ok() }
        }
        client.query("search", null)
        assertNotNull(body)
        assertEquals(0, body!!.length())
    }
    @Test(expected = IllegalArgumentException::class)
    fun unknownOpRejectedBeforeRequest() {
        CatalogueClient { _, _, _ -> throw AssertionError("requested") }.query("bad", "{}")
    }
    @Test(expected = IllegalArgumentException::class)
    fun oversizedParamsRejectedBeforeRequest() {
        CatalogueClient { _, _, _ -> throw AssertionError("requested") }
            .query("items", "{\"a\":\"" + "x".repeat(8192) + "\"}")
    }
    @Test(expected = org.json.JSONException::class)
    fun invalidJsonRejectedBeforeRequest() {
        CatalogueClient { _, _, _ -> throw AssertionError("requested") }.query("covers", "{bad")
    }
    @Test fun groupFailureRetries() {
        val groupCalls = AtomicInteger()
        val routeCalls = AtomicInteger()
        val client = CatalogueClient { path, _, _ ->
            if (path.endsWith("getGroupCode")) {
                if (groupCalls.incrementAndGet() == 1) JSONObject().put("success", false) else group()
            } else { routeCalls.incrementAndGet(); ok() }
        }
        try { client.query("search", "{}"); fail("expected IOException") } catch (_: IOException) {}
        assertEquals(1, groupCalls.get())
        assertEquals(0, routeCalls.get())
        client.query("search", "{}")
        assertEquals(2, groupCalls.get())
        assertEquals(1, routeCalls.get())
    }
    @Test(expected = IOException::class)
    fun nonBooleanSuccessRejected() {
        val client = CatalogueClient { path, _, _ ->
            if (path.endsWith("getGroupCode")) group() else JSONObject().put("success", "true")
        }
        client.query("search", "{}")
    }
    @Test fun groupFetchedOnceConcurrently() {
        val groupCalls = AtomicInteger()
        val start = CountDownLatch(1)
        val client = CatalogueClient { path, _, _ ->
            if (path.endsWith("getGroupCode")) {
                groupCalls.incrementAndGet()
                group()
            } else ok()
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val f1 = pool.submit(java.util.concurrent.Callable { start.await(); client.query("search", "{}") })
            val f2 = pool.submit(java.util.concurrent.Callable { start.await(); client.query("items", "{}") })
            start.countDown()
            f1.get(5, TimeUnit.SECONDS)
            f2.get(5, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }
        assertEquals(1, groupCalls.get())
    }
}
