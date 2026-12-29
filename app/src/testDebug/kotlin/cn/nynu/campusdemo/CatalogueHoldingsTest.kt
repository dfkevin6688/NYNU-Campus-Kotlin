package cn.nynu.campusdemo

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException
import cn.nynu.campusdemo.feature.library.BookQuery
import cn.nynu.campusdemo.feature.library.CatalogueClient
import cn.nynu.campusdemo.feature.library.CatalogueController
import cn.nynu.campusdemo.feature.library.CatalogueRoute
import cn.nynu.campusdemo.core.network.Http

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogueHoldingsTest {
    private fun ok(data: Any) = JSONObject().put("success", true).put("errCode", 200).put("data", data)

    private fun book(count: Int?) = JSONObject().put("recordId", 42).put("title", "Fixture")
        .put("duxiuImageUrl", "https://example.test/cover").apply {
            if (count != null) put("physicalCount", count)
        }

    private fun items(rows: JSONArray, count: Int? = null) = ok(JSONObject().put("list", rows).apply {
        if (count != null) put("totalCount", count)
    })

    @Test fun nullPayloadWithZeroPhysicalCopiesOpensEmptyWithoutPublishingLiveStock() = runTest {
        var cache: String? = null
        val client = CatalogueClient { _, _, _ -> error("Expected suspend transport") }
        val fetch: suspend (String, JSONObject) -> JSONObject = { op, body ->
            client.queryAsync(op, body.toString()) { path, group, payload ->
                when (path) {
                    CatalogueRoute.Group.path -> ok(JSONObject().put("groupCode", "G"))
                    CatalogueRoute.Search.path -> ok(JSONObject().put("numFound", 1)
                        .put("searchResult", JSONArray().put(book(0))))
                    CatalogueRoute.Items.path -> {
                        assertEquals("G", group)
                        assertNotNull(payload)
                        val request = requireNotNull(payload)
                        assertEquals("42", request.get("recordId"))
                        assertEquals(1, request.getInt("page"))
                        assertEquals(50, request.getInt("rows"))
                        assertSame(JSONObject.NULL, request.get("entrance"))
                        assertTrue(request.getBoolean("isUnify"))
                        ok(JSONObject.NULL)
                    }
                    else -> error("Unexpected route $path")
                }
            }
        }
        val controller = CatalogueController(this, null, { cache = it }, fetch)
        controller.search(BookQuery("fixture"))
        runCurrent()
        val restored = CatalogueController(this, requireNotNull(cache), null, fetch)
        for (source in listOf(controller, restored)) {
            source.open(source.state.value.results!!.rows.single())
            runCurrent()
            val state = source.state.value
            assertFalse(state.copiesError)
            assertTrue(state.holdings!!.rows.isEmpty())
            assertFalse(state.holdings.more)
            assertNull(state.holdings.confirmedHoldingsTotal)
            assertTrue(state.groups.isEmpty())
            assertTrue(state.confirmedStock.isEmpty())
        }
    }

    @Test fun undeterminedEmptyAndTransportErrorsStayRetryable() = runTest {
        val client = CatalogueClient { _, _, _ -> error("Expected suspend transport") }
        lateinit var response: () -> JSONObject
        val requestedPages = mutableListOf<Int>()
        val controller = CatalogueController(this, null, null) { op, body ->
            client.queryAsync(op, body.toString()) { path, _, request ->
                if (path == CatalogueRoute.Group.path) ok(JSONObject().put("groupCode", "G"))
                else {
                    assertEquals(CatalogueRoute.Items.path, path)
                    requestedPages += requireNotNull(request).getInt("page")
                    response()
                }
            }
        }
        val scenarios: List<Pair<Int?, () -> JSONObject>> = listOf(
            2 to { ok(JSONObject.NULL) },
            null to { ok(JSONObject.NULL) },
            0 to { ok(JSONObject.NULL).put("errCode", 9999) },
            0 to { ok(JSONObject.NULL).put("success", false) },
            0 to { ok(JSONObject.NULL).apply { remove("data") } },
            0 to { items(JSONArray()) },
            0 to { items(JSONArray(), 2) },
            0 to { items(JSONArray().put("bad row"), 1) },
            0 to { throw SocketTimeoutException("fixture") },
            0 to { throw Http.HttpStatusException(503) },
        )
        for ((count, failure) in scenarios) {
            response = failure
            controller.open(book(count))
            runCurrent()
            val failureState = controller.state.value
            assertTrue(failureState.copiesError)
            assertFalse(failureState.loadingCopies)
            assertNull(failureState.holdings)
            assertTrue(failureState.confirmedStock.isEmpty())

            response = { items(JSONArray(), 0) }
            controller.copies()
            runCurrent()
            val retried = controller.state.value
            assertFalse(retried.copiesError)
            assertTrue(retried.holdings!!.rows.isEmpty())
            assertEquals(listOf(1, 1), requestedPages.takeLast(2))
        }
    }

    @Test fun nullLaterPageKeepsLoadedCopiesAndRetriesSamePage() = runTest {
        val first = JSONObject().put("locationName", "A").put("processType", "在架")
        val second = JSONObject().put("locationName", "A").put("processType", "借出")
        val pages = mutableListOf<Int>()
        val controller = CatalogueController(this, null, null) { op, body ->
            assertEquals("items", op)
            pages += body.getInt("page")
            when (pages.size) {
                1 -> items(JSONArray().put(first), 2)
                2 -> ok(JSONObject.NULL)
                else -> items(JSONArray().put(second), 2)
            }
        }
        controller.open(book(0))
        runCurrent()
        assertEquals(1, controller.state.value.groups.single().available)
        controller.copies()
        runCurrent()
        assertTrue(controller.state.value.copiesError)
        assertEquals(1, controller.state.value.holdings!!.rows.size)
        assertEquals(1, controller.state.value.groups.single().available)
        assertTrue(controller.state.value.confirmedStock.isEmpty())
        controller.copies()
        runCurrent()
        assertEquals(listOf(1, 2, 2), pages)
        assertFalse(controller.state.value.copiesError)
        assertEquals(1, controller.state.value.groups.single().loaned)
    }
}
