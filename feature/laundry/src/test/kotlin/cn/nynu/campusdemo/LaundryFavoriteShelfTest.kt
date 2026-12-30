package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.laundry.FavoriteKey
import cn.nynu.campusdemo.feature.laundry.FavoriteKind
import cn.nynu.campusdemo.feature.laundry.FavoriteLine
import cn.nynu.campusdemo.feature.laundry.laundryFavoriteShelf
import cn.nynu.campusdemo.feature.laundry.sameLaundryFavoriteSelection

class LaundryFavoriteShelfTest {
    private fun washer(id: String, place: String, storeId: String = "", status: String? = null) = JSONObject()
        .put("id", id).put("store", place).put("storeId", storeId).put("status", status)
    private fun store(id: String, place: String, total: Int, status: String? = null) = JSONObject()
        .put("id", id).put("name", place).put("total", total).put("status", status)
    private fun snapshot(washers: List<JSONObject> = emptyList(), stores: List<JSONObject> = emptyList(),
        revision: Int = 1, loading: Boolean = false) = JSONObject().put("washers", JSONArray(washers))
        .put("stores", JSONArray(stores)).put("revision", revision).put("loading", loading)
    private fun shelf(washers: List<JSONObject>, stores: List<JSONObject>, revision: Int = 1) =
        checkNotNull(laundryFavoriteShelf(snapshot(washers, stores, revision)))

    @Test fun emptyShelfIsDistinctFromInvalidData() {
        assertEquals(emptyList<FavoriteLine>(), laundryFavoriteShelf(snapshot())?.rows)
        assertNull(laundryFavoriteShelf(null))
        assertNull(laundryFavoriteShelf(JSONObject().put("revision", 1)))
        assertNull(laundryFavoriteShelf(snapshot().put("revision", false)))
        assertNull(laundryFavoriteShelf(snapshot().put("revision", 1.5)))
        assertNull(laundryFavoriteShelf(snapshot().put("revision", -1)))
    }

    @Test fun storeIdentityBeatsAmbiguousNameAndKeepsDistinctTypedIds() {
        val rows = shelf(
            listOf(washer("same", "A", "parent"), washer("name-only", "B")),
            listOf(store("parent", "Renamed", 4), store("single", "B", 1), store("remaining", "B", 3),
                store("same", "C", 2))
        ).rows
        assertEquals(listOf("washer:same", "washer:name-only", "store:remaining", "store:same"),
            rows.map { it.key.stableKey })
    }

    @Test fun knownLabelsAndFallbackStatusesDoNotTurnFailureIntoAvailability() {
        val raw = snapshot(listOf(
            washer("one", "A－101", status = "查询失败"),
            washer("two", "", status = "<b>空闲</b>"),
            washer("three", "A - 102"),
        ), listOf(store("four", "B", 0, "暂无可查设备")), loading = true)
        val rows = checkNotNull(laundryFavoriteShelf(raw)).rows
        assertEquals(listOf("查询失败", "查询中…", "查询中…", "暂无可查设备"), rows.map { it.status })
        assertEquals("A · 101", rows[0].label)
        assertEquals("洗衣机", rows[1].label)
        assertEquals("待查询", shelf(listOf(washer("five", "C")), emptyList()).rows.single().status)
    }

    @Test fun malformedAndDuplicateKeysCannotReplaceAValidFavorite() {
        val rows = shelf(listOf(washer("one", "A"), washer("one", "Mismatched"),
            washer("", "Unlisted"), washer("two\u0001", "Unlisted")), listOf(store("one", "C", 3))).rows
        assertEquals(listOf("A", "C"), rows.map { it.name })
        assertEquals(2, rows.map { it.key.stableKey }.toSet().size)
    }

    @Test fun reorderedFavoritesSelectSameIdentityNotTheOldIndex() {
        val a = washer("one", "A")
        val b = washer("two", "B")
        val key = FavoriteKey(FavoriteKind.WASHER, "one")
        val render = shelf(listOf(a, b), emptyList(), 6)
        val reordered = shelf(listOf(b, a), emptyList(), 6)
        assertEquals(key, render.rows.first().key)
        assertEquals(key, reordered.rows.last().key)
        assertTrue(sameLaundryFavoriteSelection("scope", "scope", "favorites", false,
            reordered, 6, key))
        assertFalse(sameLaundryFavoriteSelection("scope", "scope", "favorites", false,
            shelf(listOf(b), emptyList(), 6), 6, key))
    }

    @Test fun freshScopeStageAndRevisionAreAllRequiredForSelection() {
        val model = shelf(emptyList(), listOf(store("one", "A", 1)), 3)
        val key = model.rows.single().key
        assertTrue(sameLaundryFavoriteSelection("scope", "scope", "favorites", false, model, 3, key))
        assertFalse(sameLaundryFavoriteSelection("new", "scope", "favorites", false, model, 3, key))
        assertFalse(sameLaundryFavoriteSelection("", "", "favorites", false, model, 3, key))
        assertFalse(sameLaundryFavoriteSelection("scope", "scope", "nearby", false, model, 3, key))
        assertFalse(sameLaundryFavoriteSelection("scope", "scope", "favorites", true, model, 3, key))
        assertFalse(sameLaundryFavoriteSelection("scope", "scope", "favorites", false, model, 2, key))
        assertFalse(sameLaundryFavoriteSelection("scope", "scope", "favorites", false, model, 3,
            FavoriteKey(FavoriteKind.WASHER, key.id)))
    }
}
