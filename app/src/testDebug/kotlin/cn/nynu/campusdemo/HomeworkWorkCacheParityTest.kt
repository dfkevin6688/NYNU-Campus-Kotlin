package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HomeworkWorkCacheParityTest {
    private class Legacy : HomeworkWorkCache.Legacy {
        val rows = mutableMapOf<String, String>()
        var calls = 0
        override fun get(key: String): String? { calls++; return rows[key] }
        override fun set(key: String, value: String) { calls++; rows[key] = value }
        override fun remove(key: String) { calls++; rows.remove(key) }
    }

    private class LocalScope : AccountSync.WorkUrls {
        val rows = mutableMapOf<String, String>()
        var unreadable = false
        override fun get(id: String): String {
            if (unreadable) throw IllegalStateException("fixture")
            return rows[id].orEmpty()
        }
        override fun put(id: String, url: String) { rows[id] = url }
        override fun remove(id: String) { rows.remove(id) }
        override fun clear() { rows.clear() }
    }

    @Test fun aScopedCacheNeverFallsBackAfterAnAbsentInvalidOrFailedRead() {
        val native = LocalScope()
        val legacy = Legacy()
        legacy.rows["work:1"] = """{"url":"allowed-ever","ts":0}"""
        val cache = HomeworkWorkCache({ native }, legacy, { it?.startsWith("allowed-") == true }, { 5 }, 10)
        assertEquals("", cache.read("1"))
        native.rows["1"] = "invalid"
        assertEquals("", cache.read("1"))
        native.unreadable = true
        assertEquals("", cache.read("1"))
        assertEquals(0, legacy.calls)
    }

    @Test fun activeOwnerChoosesCurrentStoreAndWriteOrClearStaysWithThatOwner() {
        val first = LocalScope()
        val second = LocalScope()
        var active = first
        val legacy = Legacy()
        val cache = HomeworkWorkCache({ active }, legacy, { it == "allowed-fixture" }, { 1 }, 10)
        cache.write("x", "allowed-fixture")
        assertEquals("allowed-fixture", cache.read("x"))
        active = second
        assertEquals("", cache.read("x"))
        cache.invalidate("x")
        assertEquals("allowed-fixture", first.rows["x"])
        assertEquals(0, legacy.calls)
    }

    @Test fun legacyExpiryMatchesTheOldStrictComparisonAndKeepsInvalidDataUntrusted() {
        val legacy = Legacy()
        var time = 100L
        val cache = HomeworkWorkCache({ null }, legacy, { it == "allowed-fixture" }, { time }, 50)
        cache.write("k", "allowed-fixture")
        assertEquals(100L, JSONObject(legacy.rows.getValue("work:k")).getLong("ts"))
        time = 150L
        assertEquals("allowed-fixture", cache.read("k"))
        time = 151L
        assertEquals("", cache.read("k"))
        assertFalse(legacy.rows.containsKey("work:k"))
        legacy.rows["work:k"] = """{"url":"invalid","ts":151}"""
        assertEquals("", cache.read("k"))
        assertTrue(legacy.rows.containsKey("work:k"))
    }

    @Test fun emptyIdsAndInvalidArgumentsDoNotOpenAnyStore() {
        val legacy = Legacy()
        val cache = HomeworkWorkCache({ error("no owner expected") }, legacy, { false }, { 1 }, 10)
        assertEquals("", cache.read(null))
        cache.write("", "invalid")
        cache.invalidate(null)
        assertEquals(0, legacy.calls)
    }
}
