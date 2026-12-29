package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.library.EmptyPage
import cn.nynu.campusdemo.feature.library.searchPage
import cn.nynu.campusdemo.feature.library.classifyEmptyBatch
import cn.nynu.campusdemo.feature.library.shelfPage

class CataloguePageTest {
    private fun book(id: Int) = JSONObject().put("id", id).put("name", "book-$id")
    private fun items(range: IntRange): JSONArray = JSONArray().also { a -> range.forEach { a.put(book(it)) } }
    private fun reply(arrayKey: String, array: JSONArray, totalKey: String? = null, total: Any? = null): JSONObject {
        val data = JSONObject().put(arrayKey, array)
        if (totalKey != null && total != null) data.put(totalKey, total)
        return JSONObject().put("data", data)
    }
    private fun assertIae(block: () -> Unit) {
        try { block() } catch (e: IllegalArgumentException) { return }
        fail("Expected IllegalArgumentException")
    }

    @Test fun searchUsesFullPageAndUnknownTotalForMore() {
        val unknown = searchPage(reply("searchResult", items(0..9)), 1, null)
        assertEquals(10, unknown.rows.size)
        assertEquals(10, unknown.total)
        assertEquals(1, unknown.page)
        assertTrue(unknown.more)

        val known = searchPage(reply("searchResult", items(0..9), "numFound", 10), 1, null)
        assertEquals(10, known.total)
        assertFalse(known.more)
    }

    @Test fun searchContinuationAccumulatesOrderAndStopsAtTotal() {
        val first = searchPage(reply("searchResult", items(0..9), "numFound", 13), 1, null)
        assertTrue(first.more)
        val second = searchPage(reply("searchResult", items(10..12), "numFound", "13"), 2, first)
        assertEquals(2, second.page)
        assertEquals(13, second.total)
        assertEquals(13, second.rows.size)
        assertEquals(0, second.rows.first().getInt("id"))
        assertEquals(12, second.rows.last().getInt("id"))
        assertFalse(second.more)
        assertEquals(10, first.rows.size)
    }

    @Test fun searchRejectsBadPagesAndItemsWithoutChangingPrevious() {
        val previous = searchPage(reply("searchResult", items(0..9), "numFound", 20), 1, null)
        assertIae { searchPage(reply("searchResult", items(20..22), "numFound", 20), 3, previous) }
        assertIae { searchPage(JSONObject().put("data", JSONObject().put("numFound", 20)), 2, previous) }
        assertIae { searchPage(reply("searchResult", JSONArray().put("bad"), "numFound", 20), 2, previous) }
        assertIae { searchPage(reply("searchResult", JSONArray(), "numFound", 20), 2, previous) }
        assertIae { searchPage(reply("searchResult", JSONArray(), "numFound", 5), 1, null) }
        assertEquals(1, previous.page)
        assertEquals(10, previous.rows.size)
        assertEquals(0, previous.rows.first().getInt("id"))
    }


    @Test fun explicitEmptyAndUnknownEmptyDoNotHaveTheSameOutcome() {
        assertEquals(EmptyPage.First, classifyEmptyBatch(1, null, 0))
        assertEquals(EmptyPage.Malformed, classifyEmptyBatch(1, null, null))
        assertEquals(EmptyPage.Malformed, classifyEmptyBatch(1, null, 3))
        assertEquals(EmptyPage.End, classifyEmptyBatch(2, 5, 0))
        assertEquals(EmptyPage.End, classifyEmptyBatch(2, 5, 5))
        assertEquals(EmptyPage.Malformed, classifyEmptyBatch(2, 5, 6))
        assertEquals(EmptyPage.Malformed, classifyEmptyBatch(2, null, 0))
        assertEquals(EmptyPage.Malformed, classifyEmptyBatch(2, 5, -1))
        assertEquals(EmptyPage.Malformed, classifyEmptyBatch(2, 5, null))
    }

    @Test fun explicitEmptySearchTailKeepsEarlierBooksWhenReportedTotalShrank() {
        val first = searchPage(reply("searchResult", items(0..9), "numFound", 12), 1, null)
        val last = searchPage(reply("searchResult", JSONArray(), "numFound", "8"), 2, first)
        assertEquals(first.rows, last.rows)
        assertEquals(10, last.total)
        assertFalse(last.more)
        assertIae { searchPage(reply("searchResult", JSONArray()), 2, first) }
    }

    @Test fun onlyConfirmedFirstEmptyCreatesAnEmptySearchSnapshot() {
        assertIae { searchPage(reply("searchResult", JSONArray()), 1, null) }
        val result = searchPage(reply("searchResult", JSONArray(), "numFound", "0"), 1, null)
        assertTrue(result.rows.isEmpty())
        assertEquals(0, result.total)
        assertFalse(result.more)
    }

    @Test fun shelfUsesStringTotalAndNegativeFallback() {
        val ten = shelfPage(reply("list", items(0..3), "totalCount", "10"), 1, null)
        assertEquals(4, ten.rows.size)
        assertEquals(10, ten.total)
        assertEquals(1, ten.page)
        assertTrue(ten.more)

        val negative = shelfPage(reply("list", items(100..101), "totalCount", -5), 1, null)
        assertEquals(2, negative.rows.size)
        assertEquals(2, negative.total)
        assertFalse(negative.more)
    }

    @Test fun shelfContinuationAccumulatesAndStopsAtPreviousTotal() {
        val first = shelfPage(reply("list", items(0..3), "totalCount", 10), 1, null)
        assertTrue(first.more)
        val second = shelfPage(reply("list", items(4..9)), 2, first)
        assertEquals(2, second.page)
        assertEquals(10, second.total)
        assertEquals(10, second.rows.size)
        assertEquals(0, second.rows.first().getInt("id"))
        assertEquals(9, second.rows.last().getInt("id"))
        assertFalse(second.more)
        assertEquals(4, first.rows.size)
    }

    @Test fun shelfRejectsBadContinuationAndClosedPrevious() {
        val previous = shelfPage(reply("list", items(0..3), "totalCount", 10), 1, null)
        assertIae { shelfPage(reply("list", JSONArray(), "totalCount", 10), 2, previous) }
        assertIae { shelfPage(reply("list", items(4..5), "totalCount", 10), 3, previous) }
        assertIae { shelfPage(JSONObject().put("data", JSONObject().put("totalCount", 10)), 2, previous) }
        assertIae { shelfPage(reply("list", JSONArray().put("bad"), "totalCount", 10), 2, previous) }
        assertEquals(1, previous.page)
        assertEquals(4, previous.rows.size)

        val closed = shelfPage(reply("list", items(20..29), "totalCount", 10), 1, null)
        assertFalse(closed.more)
        assertIae { shelfPage(reply("list", items(30..31), "totalCount", 10), 2, closed) }
    }
}
