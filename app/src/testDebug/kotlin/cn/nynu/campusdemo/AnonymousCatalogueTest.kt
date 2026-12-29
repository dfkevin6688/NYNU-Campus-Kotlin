package cn.nynu.campusdemo

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.common.AnonymousReadPlan
import cn.nynu.campusdemo.feature.library.CatalogueHttp
import cn.nynu.campusdemo.feature.library.CatalogueRoute
import cn.nynu.campusdemo.common.planAnonymousRead
import cn.nynu.campusdemo.feature.library.validPublicCachePage

class AnonymousCatalogueTest {
    private class FakeConnection : HttpURLConnection(URL("https://synthetic.example.invalid/fixture")) {
        val sent = ByteArrayOutputStream()
        var closed = false
        override fun getResponseCode() = 200
        override fun getInputStream() = ByteArrayInputStream("""{"success":true}""".toByteArray(Charsets.UTF_8))
        override fun getOutputStream() = sent
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun disconnect() { closed = true }
    }

    @Test fun sameFixedReadRoutesUseOnlyAnonymousHeadersAndPreserveBodies() {
        val specs = mutableListOf<AnonymousReadPlan>()
        val wires = mutableListOf<FakeConnection>()
        fun connect(spec: AnonymousReadPlan): HttpURLConnection {
            specs += spec
            return FakeConnection().also(wires::add)
        }
        assertTrue(CatalogueHttp.request(CatalogueRoute.Search.path, "SYNTHETIC", JSONObject().put("q", "fixture"), ::connect)
            .getBoolean("success"))
        CatalogueHttp.request(CatalogueRoute.Locations.path, "SYNTHETIC", null, ::connect)
        assertEquals(listOf("POST", "GET"), specs.map { it.method })
        assertEquals(setOf("Accept", "User-Agent", "Origin", "Referer", "groupcode"), specs[0].headers.keys)
        assertEquals("SYNTHETIC", specs[0].headers["groupcode"])
        assertTrue(specs.none { req -> req.headers.keys.any { it.equals("Cookie", true) || it.equals("Authorization", true) } })
        assertEquals("fixture", JSONObject(wires[0].sent.toString("UTF-8")).getString("q"))
        assertEquals(0, wires[1].sent.size())
        assertTrue(wires.all { it.closed })
    }

    @Test fun routePolicyRejectsAnythingOutsideTheSpecificMethodAndConfiguredOrigin() {
        val origin = "https://synthetic.example.invalid"
        val paths = mapOf("/catalogue" to "GET", "/find" to "POST")
        assertEquals("$origin/catalogue", planAnonymousRead("$origin/", "/catalogue", false, "", paths, "fixture").url)
        assertThrows(IllegalArgumentException::class.java) { planAnonymousRead(origin, "/privileged", false, "", paths, "fixture") }
        assertThrows(IllegalArgumentException::class.java) { planAnonymousRead("$origin/other", "/catalogue", false, "", paths, "fixture") }
        assertThrows(IllegalArgumentException::class.java) { planAnonymousRead(origin, "/find", false, "", paths, "fixture") }
        assertThrows(IllegalArgumentException::class.java) { planAnonymousRead(origin, "/catalogue", true, "", paths, "fixture") }
        assertThrows(IllegalArgumentException::class.java) { planAnonymousRead(origin, "/catalogue", false, "bad\r\nlabel", paths, "fixture") }
    }

    @Test fun onlyExistingGroupInitializationRetriesWithTheSameAnonymousPlan() {
        val seen = mutableListOf<AnonymousReadPlan>()
        val reply = CatalogueHttp.request(CatalogueRoute.Group.path, "", JSONObject().put("mappingPath", "")) { req ->
            seen += req
            if (seen.size == 1) throw SocketTimeoutException()
            FakeConnection()
        }
        assertTrue(reply.getBoolean("success"))
        assertEquals(2, seen.size)
        assertEquals(seen[0], seen[1])
        assertFalse(seen.first().headers.containsKey("groupcode"))
        var searchAttempts = 0
        assertThrows(IOException::class.java) {
            CatalogueHttp.request(CatalogueRoute.Search.path, "SYNTHETIC", JSONObject()) {
                searchAttempts++
                throw IOException("timeout")
            }
        }
        assertEquals(1, searchAttempts)
    }

    @Test fun emptyCacheIsOnlyConfirmedFirstPage() {
        assertTrue(validPublicCachePage(page = 1, rows = 0, total = 0, more = false))
        assertFalse(validPublicCachePage(page = 2, rows = 0, total = 0, more = false))
        assertFalse(validPublicCachePage(page = 1, rows = 0, total = 1, more = false))
        assertFalse(validPublicCachePage(page = 1, rows = 0, total = 0, more = true))
    }

    @Test fun cacheMayRestoreRetainedTailAndNeverTreatPartialMalformedPageAsFull() {
        assertTrue(validPublicCachePage(page = 1, rows = 10, total = 10, more = true))
        assertTrue(validPublicCachePage(page = 2, rows = 10, total = 10, more = false))
        assertTrue(validPublicCachePage(page = 3, rows = 27, total = 27, more = false))
        assertFalse(validPublicCachePage(page = 3, rows = 19, total = 19, more = false))
        assertFalse(validPublicCachePage(page = 2, rows = 19, total = 19, more = true))
    }
}
