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

        // 未自定义的 label 视为自动设备名，扫码后随服务端设备名刷新。
        WaterDeviceStore.remember(map, "d1", "5栋1楼", "5栋")
        assertEquals("5栋1楼", map.getJSONObject("d1").getString("deviceName"))
        assertEquals("5栋", map.getJSONObject("d1").getString("address"))
        assertEquals("5栋1楼", map.getJSONObject("d1").getString("label"))
        WaterDeviceStore.remember(map, "d1", "", "")
        assertEquals("5栋1楼", map.getJSONObject("d1").getString("deviceName"))

        WaterDeviceStore.rename(map, "d1", "  热水  ")
        assertEquals("热水", map.getJSONObject("d1").getString("label"))
        assertEquals("5栋1楼", map.getJSONObject("d1").getString("deviceName"))
        // 自定义备注不被后续扫码覆盖。
        WaterDeviceStore.remember(map, "d1", "5栋1楼（新）", "5栋2号门")
        assertEquals("热水", map.getJSONObject("d1").getString("label"))
        assertEquals("5栋1楼（新）", map.getJSONObject("d1").getString("deviceName"))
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

    @Test fun privateLabelsAreHiddenForOtherOrUnknownOwnersButDataIsPreserved() {
        val ownerA = WaterDeviceStore.ownerKey("13800000001")
        val ownerB = WaterDeviceStore.ownerKey("13800000002")
        assertTrue(ownerA.length == 64 && ownerA != ownerB)
        assertEquals("", WaterDeviceStore.ownerKey("  "))

        // Legacy unowned custom note: hidden for every session, raw data retained.
        val legacy = JSONObject().put("legend", JSONObject().put("favorite", true).put("labelCustom", true)
            .put("label", "note_A").put("deviceName", "fixture"))
        assertEquals("note_A", WaterDeviceStore.favorites(legacy, null).single().label)
        for (owner in listOf(ownerA, ownerB, "")) {
            val safe = WaterDeviceStore.favorites(legacy, owner).single()
            assertEquals("设备 legend", safe.label)
            assertEquals("", safe.deviceName)
            assertEquals("note_A", legacy.getJSONObject("legend").getString("label"))
        }
        // Public device IDs remain selectable (shared device bookmark by product design).
        assertEquals(setOf("legend"), WaterDeviceStore.favoriteIds(legacy))

        // Same service account keeps its renamed note; another account cannot read it.
        val map = JSONObject()
        WaterDeviceStore.toggle(map, "d1", "默认名", ownerA)
        WaterDeviceStore.rename(map, "d1", "我的备注", ownerA)
        assertEquals("我的备注", WaterDeviceStore.favorites(map, ownerA).single().label)
        assertEquals("设备 d1", WaterDeviceStore.favorites(map, ownerB).single().label)
        assertEquals("我的备注", map.getJSONObject("d1").getString("label"))

        // B can explicitly set own note; previous hidden data is retained in legacyLabel, not deleted.
        WaterDeviceStore.rename(map, "d1", "B的备注", ownerB)
        val shownB = WaterDeviceStore.favorites(map, ownerB).single()
        assertEquals("B的备注", shownB.label)
        assertEquals("设备 d1", WaterDeviceStore.favorites(map, ownerA).single().label)
        assertEquals("我的备注", map.getJSONObject("d1").getString("legacyLabel"))

        // Toggling an old unowned custom favorite off/on does not transfer its old note to B.
        val old = JSONObject().put("old", JSONObject().put("favorite", false).put("labelCustom", true).put("label", "旧备注"))
        assertTrue(WaterDeviceStore.toggle(old, "old", "新默认", ownerB))
        assertEquals("设备 old", WaterDeviceStore.favorites(old, ownerB).single().label)
        assertEquals("旧备注", old.getJSONObject("old").getString("label"))
        // Clearing favorites keeps raw device note data (removal only marks favorite=false).
        WaterDeviceStore.remove(old, "old")
        assertTrue(WaterDeviceStore.favorites(old, ownerB).isEmpty())
        assertEquals("旧备注", old.getJSONObject("old").getString("label"))
    }

    @Test fun upgradedAutoDeviceNameStaysVisibleAfterFavoriteAndScanStampsOwner() {
        val ownerA = WaterDeviceStore.ownerKey("13800000001")
        val ownerB = WaterDeviceStore.ownerKey("13800000002")

        // 旧版保存的收藏：只有自动设备名，没有 labelOwner / labelCustom。
        val map = JSONObject().put("861089059577073", JSONObject()
            .put("favorite", true)
            .put("label", "西区11号6楼西2")
            .put("deviceName", "西区11号6楼西2"))
        val shown = WaterDeviceStore.favorites(map, ownerA).single()
        assertEquals("西区11号6楼西2", shown.label)
        assertEquals("西区11号6楼西2", shown.deviceName)

        // 重新扫码：归属当前账号，自动名称跟随服务端刷新；之后该账号的自定义备注只对该账号可见。
        WaterDeviceStore.remember(map, "861089059577073", "西区11号6楼西2", "西区11号楼", ownerA)
        val row = map.getJSONObject("861089059577073")
        assertEquals(ownerA, row.getString("labelOwner"))
        assertEquals("西区11号6楼西2", row.getString("label"))
        WaterDeviceStore.rename(map, "861089059577073", "A的常喝水机", ownerA)
        assertEquals("A的常喝水机", WaterDeviceStore.favorites(map, ownerA).single().label)
        assertEquals("设备 861089059577073", WaterDeviceStore.favorites(map, ownerB).single().label)

        // B 扫码只确认公开设备名，不接管 A 的自定义备注，也不会显示成设备号。
        WaterDeviceStore.remember(map, "861089059577073", "西区11号6楼西2", "", ownerB)
        assertEquals("设备 861089059577073", WaterDeviceStore.favorites(map, ownerB).single().label)
        assertEquals("A的常喝水机", map.getJSONObject("861089059577073").getString("label"))
        assertEquals("A的常喝水机", WaterDeviceStore.favorites(map, ownerA).single().label)
        assertEquals("西区11号6楼西2", map.getJSONObject("861089059577073").getString("deviceName"))

        // 新设备从未自定义过：扫码后收藏，显示中文设备名而不是设备号。
        val fresh = JSONObject()
        WaterDeviceStore.remember(fresh, "861089059577074", "东区3号1楼", "东区3号楼", ownerB)
        assertTrue(WaterDeviceStore.toggle(fresh, "861089059577074", "东区3号1楼", ownerB))
        assertEquals("东区3号1楼", WaterDeviceStore.favorites(fresh, ownerB).single().label)
        assertEquals(ownerB, fresh.getJSONObject("861089059577074").getString("labelOwner"))
    }
}
