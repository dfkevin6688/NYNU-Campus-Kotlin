package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.library.BookQuery

class BookQueryTest {
    @Test fun requestBuildsAllFieldsFromContract() {
        val r = BookQuery("  量子计算  ", sort = "publishYear", years = 5, location = "N01").request(2, 2024)
        assertTrue(r.getJSONArray("docCode").isNull(0))
        assertEmptyArray(r, "litCode")
        assertEquals("量子计算", r.getString("searchFieldContent"))
        assertEquals("keyWord", r.getString("searchField"))
        assertEquals("2", r.getString("matchMode"))
        assertEmptyArray(r, "resourceType")
        assertEmptyArray(r, "subject")
        assertEmptyArray(r, "discode1")
        assertEmptyArray(r, "publisher")
        assertStringArray(r, "locationId", "N01")
        assertEmptyArray(r, "collectionName")
        assertEmptyArray(r, "author")
        assertEmptyArray(r, "langCode")
        assertEmptyArray(r, "countryCode")
        assertEquals(2019, r.getInt("publishBegin"))
        assertNullField(r, "publishEnd")
        assertEmptyArray(r, "coreInclude")
        assertEmptyArray(r, "ddType")
        assertEmptyArray(r, "verifyStatus")
        assertEmptyArray(r, "group")
        assertEquals("publishYear", r.getString("sortField"))
        assertNullField(r, "sortClause")
        assertEquals(2, r.getInt("page"))
        assertEquals(10, r.getInt("rows"))
        assertNullField(r, "onlyOnShelf")
        assertEmptyArray(r, "campusId")
        assertEmptyArray(r, "curLocationId")
        assertEmptyArray(r, "eCollectionIds")
        assertEmptyArray(r, "kindNo")
        assertEmptyArray(r, "libCode")
        assertEmptyArray(r, "neweCollectionIds")
        assertNullField(r, "searchItems")
        assertEmptyArray(r, "newCoreInclude")
        assertEmptyArray(r, "customSub")
        assertEmptyArray(r, "customSub0")
        assertEquals(1, r.getInt("indexSearch"))
    }

    @Test fun defaultQueryUsesRelevanceNoYearFilterAndNoLocation() {
        val r = BookQuery(" 数学 ").request(1, 2024)
        assertEquals("数学", r.getString("searchFieldContent"))
        assertEquals("relevance", r.getString("sortField"))
        assertNullField(r, "publishBegin")
        assertEmptyArray(r, "locationId")
        assertEquals(1, r.getInt("page"))
        assertEquals(10, r.getInt("rows"))
    }

    @Test fun keywordTrimmedTo256CharsAccepted() {
        val k = "x".repeat(256)
        val r = BookQuery("  $k  ").request(1, 2024)
        assertEquals(k, r.getString("searchFieldContent"))
        assertEquals(256, r.getString("searchFieldContent").length)
    }

    @Test fun invalidKeywordsAreRejected() {
        assertIllegal { BookQuery("   ").request(1, 2024) }
        assertIllegal { BookQuery("x".repeat(257)).request(1, 2024) }
    }

    @Test fun invalidPageIsRejected() {
        assertIllegal { BookQuery("数学").request(0, 2024) }
        assertIllegal { BookQuery("数学").request(-1, 2024) }
    }

    @Test fun invalidSortAndYearsAreRejected() {
        assertIllegal { BookQuery("数学", sort = "date").request(1, 2024) }
        assertIllegal { BookQuery("数学", years = 1).request(1, 2024) }
    }

    private fun assertEmptyArray(o: JSONObject, key: String) {
        assertEquals(0, o.getJSONArray(key).length())
    }

    private fun assertStringArray(o: JSONObject, key: String, vararg expected: String) {
        val a = o.getJSONArray(key)
        assertEquals(expected.size, a.length())
        expected.forEachIndexed { i, s -> assertEquals(s, a.getString(i)) }
    }

    private fun assertNullField(o: JSONObject, key: String) {
        assertTrue(o.has(key))
        assertTrue(o.isNull(key))
    }

    private fun assertIllegal(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }
}
