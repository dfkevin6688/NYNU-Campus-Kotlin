package cn.nynu.campusdemo.feature.water

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic JVM tests for the pure water device/favourites store transformations. */
class WaterDeviceStoreTest {
    @Test fun parseToleratesMissingOrBrokenRaw() {
        assertEquals(0, WaterDeviceStore.parse(null).length())
        assertEquals(0, WaterDeviceStore.parse("{oops").length())
        assertEquals(0, WaterDeviceStore.parse("{}").length())
        assertEquals("x", WaterDeviceStore.parse("{\"d\":{\"label\":\"x\"}}").getJSONObject("d").getString("label"))
    }

    @Test fun favoriteIdsAndFavoritesFollowLabelAndOriginalRules() {
        val map = JSONObject()
            .put("d1", JSONObject().put("favorite", true).put("label", "B"))
            .put("d2", JSONObject().put("favorite", true))
            .put("d3", JSONObject().put("favorite", true).put("label", "热水").put("deviceName", "5栋1楼"))
            .put("d4", JSONObject().put("favorite", false).put("label", "hidden"))
        assertEquals(setOf("d1", "d2", "d3"), WaterDeviceStore.favoriteIds(map))
        val favorites = WaterDeviceStore.favorites(map)
        assertEquals(listOf("B", "热水", "设备 d2"), favorites.map { it.label })
        val byDid = favorites.associateBy { it.did }
        assertEquals("B", byDid.getValue("d1").deviceName)
        assertEquals("", byDid.getValue("d2").deviceName)
        assertEquals("5栋1楼", byDid.getValue("d3").deviceName)
        assertFalse(byDid.containsKey("d4"))
    }

    @Test fun rememberToggleRemoveAndRenamePreserveExistingFields() {
        val map = JSONObject()
        val fallback = "饮水机"
        assertTrue(WaterDeviceStore.toggle(map, "d1", fallback))
        assertEquals(fallback, map.getJSONObject("d1").getString("label"))
        assertFalse(WaterDeviceStore.toggle(map, "d1", fallback))
        assertFalse(map.getJSONObject("d1").getBoolean("favorite"))
        assertTrue(WaterDeviceStore.toggle(map, "d1", fallback))

        WaterDeviceStore.remember(map, "d1", "5栋1楼", "5栋")
        assertEquals("5栋1楼", map.getJSONObject("d1").getString("deviceName"))
        assertEquals("5栋", map.getJSONObject("d1").getString("address"))
        assertEquals(fallback, map.getJSONObject("d1").getString("label"))
        WaterDeviceStore.remember(map, "d1", "", "")
        assertEquals("5栋1楼", map.getJSONObject("d1").getString("deviceName"))

        WaterDeviceStore.rename(map, "d1", "  热水  ")
        assertEquals("热水", map.getJSONObject("d1").getString("label"))
        assertEquals("5栋1楼", map.getJSONObject("d1").getString("deviceName"))
        WaterDeviceStore.rename(map, "d1", " ")
        assertEquals("设备 d1", map.getJSONObject("d1").getString("label"))
        WaterDeviceStore.rename(map, "new", "abcd")
        assertEquals("", map.getJSONObject("new").getString("deviceName"))
        assertEquals("abcd", map.getJSONObject("new").getString("label"))
        assertEquals("x".repeat(40), run { WaterDeviceStore.rename(map, "new", "x".repeat(50)); map.getJSONObject("new").getString("label") })

        WaterDeviceStore.remove(map, "d1")
        assertFalse(map.getJSONObject("d1").getBoolean("favorite"))
        WaterDeviceStore.remove(map, "missing")
    }

    @Test fun mergeLegacyKeepsNativeEntriesAndLetsOldFavoriteWin() {
        val map = JSONObject()
            .put("native", JSONObject().put("label", "自定义").put("favorite", false))
        assertNull(WaterDeviceStore.mergeLegacy(map, null))
        assertNull(WaterDeviceStore.mergeLegacy(map, "{bad"))
        val raw = JSONObject()
            .put("native", JSONObject().put("label", "旧名").put("favorite", true))
            .put("legacy", JSONObject().put("label", " 旧设备 ").put("favorite", false))
            .put("empty", JSONObject())
            .put("bad key!", JSONObject().put("label", "drop"))
            .put("notRow", "text")
        assertEquals(true, WaterDeviceStore.mergeLegacy(map, raw.toString()))
        assertEquals("自定义", map.getJSONObject("native").getString("label"))
        assertTrue(map.getJSONObject("native").getBoolean("favorite"))
        assertEquals("旧设备", map.getJSONObject("legacy").getString("label"))
        assertFalse(map.has("empty"))
        assertFalse(map.has("bad key!"))
        assertEquals(false, WaterDeviceStore.mergeLegacy(map, "{}"))
    }
}
