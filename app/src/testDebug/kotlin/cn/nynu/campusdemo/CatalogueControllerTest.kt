package cn.nynu.campusdemo

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import cn.nynu.campusdemo.feature.library.BookQuery
import cn.nynu.campusdemo.feature.library.CatalogueAccess
import cn.nynu.campusdemo.feature.library.CatalogueController

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogueControllerTest {
    private fun books(name: String, n: Int = 1, total: Int = n) = JSONObject().put("data",
        JSONObject().put("numFound", total).put("searchResult", JSONArray(List(n) {
            JSONObject().put("recordId", "$name$it").put("title", name)
        })))

    @Test fun guestNeverLoadsOrWritesMemberCacheOrAutomaticallyQueries() = runTest {
        var server = 0
  val guest = CatalogueAccess.Guest.controller(this, { error("must not load member state") },
      { error("must not persist guest data") }) { operation, args ->
    if (operation == "covers") return@controller JSONObject().put("success", true).put("data", JSONObject())
    server++
            assertEquals("search", operation)
            assertEquals("guest request", args.getString("searchFieldContent"))
            books("public result")
        }
        assertFalse(CatalogueAccess.Guest.privateLinks)
        assertEquals("", guest.state.value.query.keyword)
        assertNull(guest.state.value.results)
        runCurrent()
        assertEquals(0, server)
        guest.search(BookQuery("guest request"))
        runCurrent()
        assertEquals(1, server)
        assertEquals("public result", guest.state.value.results!!.rows.single().getString("title"))
        assertFalse(guest.state.value.cached)
    }

    @Test fun memberCatalogueStillUsesItsExistingCachePort() = runTest {
        var reads = 0
        var writes = 0
        val member = CatalogueAccess.Member.controller(this, { reads++; null }, { writes++ }) { _, _ -> books("public") }
        assertTrue(CatalogueAccess.Member.privateLinks)
        assertEquals(1, reads)
        assertEquals(0, writes)
        member.search(BookQuery("member request"))
        runCurrent()
        assertEquals(1, writes)
    }

    @Test fun delayedSearchCannotReplaceNewResultsOrCache() = runTest {
        lateinit var old: Continuation<JSONObject>
        var cache = ""
        val controller = CatalogueController(this, null, { cache = it }) { _, body ->
            if (body.getString("searchFieldContent") == "old") suspendCoroutine { old = it } else books("new")
        }
        controller.search(BookQuery("old"))
        runCurrent()
        controller.search(BookQuery("new"))
        runCurrent()
        old.resume(books("old"))
        runCurrent()
        assertEquals("new", controller.state.value.results!!.rows.single().getString("title"))
        val offline = CatalogueController(this, cache, {}) { _, _ -> error("offline") }
        assertTrue(offline.state.value.cached)
        offline.search(BookQuery("new"))
        runCurrent()
        assertEquals("new", offline.state.value.results!!.rows.single().getString("title"))
        assertTrue(offline.state.value.problem.isNotBlank())
    }

    @Test fun duplicateMoreIsIgnoredAndFailedPageRetriesSameNumber() = runTest {
        val pages = mutableListOf<Int>()
        val controller = CatalogueController(this, null, {}) { _, params ->
            pages += params.getInt("page")
            when (pages.size) {
                1 -> books("first",10,11)
                2 -> books("empty",0,11)
                else -> books("last",1,11)
            }
        }
        controller.search(BookQuery("test"))
        runCurrent()
        controller.more()
        controller.more()
        runCurrent()
        assertEquals(10, controller.state.value.results!!.rows.size)
        assertTrue(controller.state.value.problem.isNotBlank())
        controller.more()
        runCurrent()
        assertEquals(listOf(1,2,2), pages)
        assertEquals(11, controller.state.value.results!!.rows.size)
        assertFalse(controller.state.value.results!!.more)
    }

    @Test fun previousBookCannotSupplyCopiesToNewBook() = runTest {
        lateinit var late: Continuation<JSONObject>
        fun reply(name: String) = JSONObject().put("data", JSONObject().put("totalCount",1)
            .put("list",JSONArray().put(JSONObject().put("locationName",name).put("processType","可借"))))
        val controller = CatalogueController(this, null, {}) { op, body ->
            assertEquals("items",op)
            assertEquals(50,body.getInt("rows"))
            if (body.getString("recordId") == "1") suspendCoroutine { late = it } else reply("second")
        }
        controller.open(JSONObject().put("recordId","1"))
        runCurrent()
        controller.open(JSONObject().put("recordId","2"))
        runCurrent()
        late.resume(reply("first"))
        runCurrent()
        assertEquals("second", controller.state.value.groups.single().location)
        assertTrue(controller.back())
        assertNull(controller.state.value.holdings)
        assertFalse(controller.back())
    }


    @Test fun explicitZeroSearchReplacesOldCacheAndSurvivesAnOfflineFailure() = runTest {
        var cache = ""
        val controller = CatalogueController(this, null, { cache = it }) { _, body ->
            if (body.getString("searchFieldContent") == "empty") books("empty", 0, 0) else books("old")
        }
        controller.search(BookQuery("old"))
        runCurrent()
        assertEquals(1, controller.state.value.results!!.rows.size)
        controller.search(BookQuery("empty"))
        runCurrent()
        assertEquals(0, controller.state.value.results!!.rows.size)
        val emptyCache = cache
        val offline = CatalogueController(this, emptyCache, { cache = it }) { _, _ -> error("offline fixture") }
        assertEquals("empty", offline.state.value.query.keyword)
        assertTrue(offline.state.value.cached)
        assertTrue(offline.state.value.results!!.rows.isEmpty())
        offline.search(BookQuery("empty"))
        runCurrent()
        assertTrue(offline.state.value.problem.isNotBlank())
        assertTrue(offline.state.value.results!!.rows.isEmpty())
        assertEquals(emptyCache, cache)
    }

    @Test fun malformedEmptyReplyCannotOverwriteLatestKnownSearchCache() = runTest {
        var cache = ""
        var malformed = false
        val controller = CatalogueController(this, null, { cache = it }) { _, _ ->
            if (malformed) JSONObject().put("data", JSONObject().put("searchResult", JSONArray())) else books("stable")
        }
        controller.search(BookQuery("same"))
        runCurrent()
        val prior = cache
        malformed = true
        controller.search(BookQuery("same"))
        runCurrent()
        assertEquals("stable", controller.state.value.results!!.rows.single().getString("title"))
        assertTrue(controller.state.value.problem.isNotBlank())
        assertEquals(prior, cache)
    }

    @Test fun cacheKeepsOnlyBookFieldsAndRestoresFiltersAndPaging() = runTest {
        val page = books("saved",10,21)
        page.getJSONObject("data").getJSONArray("searchResult").getJSONObject(0).put("extra","not-stored")
        var saved = ""
        val controller = CatalogueController(this, null, { saved = it }) { _,_ -> page }
        val query = BookQuery("saved","publishYear",5,"N")
        controller.search(query,"北馆")
        runCurrent()
        assertFalse(saved.contains("not-stored"))
        val offline = CatalogueController(this,saved,{}) { _,_ -> error("offline") }
        assertEquals(query,offline.state.value.query)
        assertEquals("北馆",offline.state.value.locationName)
        assertTrue(offline.state.value.results!!.more)
        assertNull(CatalogueController(this,"{",{}) { _,_ -> error("offline") }.state.value.results)
    }
    @Test fun onlyCompleteUnfilteredHoldingsReplaceSearchCountForExactRecord() = runTest {
        var partial = true
        val search = books("same edition title", 2, 2)
        val results = search.getJSONObject("data").getJSONArray("searchResult")
        results.getJSONObject(0).put("onShelfCountI", 3)
        results.getJSONObject(1).put("onShelfCountI", 2)
        val controller = CatalogueController(this, null, {}) { op, params ->
            when (op) {
                "search" -> search
                "covers" -> JSONObject().put("data", JSONObject())
                "items" -> {
                    val first = params.getInt("page") == 1
                    val count = if (partial && first) 3 else if (partial) 2 else 5
                    JSONObject().put("data", JSONObject().put("totalCount", 5).put("list",
                        JSONArray(List(count) { JSONObject().put("processType", "在架可借") })))
                }
                else -> error(op)
            }
        }
        controller.search(BookQuery("match"))
        runCurrent()
        val first = controller.state.value.results!!.rows.first()
        val id = first.getString("recordId")
        controller.open(first)
        runCurrent()
        assertTrue(controller.state.value.holdings!!.more)
        assertTrue(controller.state.value.confirmedStock.isEmpty())
        controller.copies()
        runCurrent()
        assertEquals(5, controller.state.value.groups.sumOf { it.available })
        assertTrue(controller.back())
        assertEquals(mapOf(id to 5), controller.state.value.confirmedStock)
        assertEquals(3, first.getInt("onShelfCountI")) // Source remains the search snapshot.
        partial = false
        controller.search(BookQuery("match", location = "N"))
        runCurrent()
        controller.open(controller.state.value.results!!.rows.first())
        runCurrent()
        assertEquals(5, controller.state.value.groups.sumOf { it.available })
        assertTrue(controller.state.value.confirmedStock.isEmpty())
    }

}
