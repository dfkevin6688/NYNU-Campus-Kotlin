package cn.nynu.campusdemo

import cn.nynu.campusdemo.feature.laundry.adoptLegacyWasherFavorites
import cn.nynu.campusdemo.feature.laundry.savedLaundryWasherQr
import cn.nynu.campusdemo.feature.laundry.ujingFavoriteOwner
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LaundryFavoriteShelfTest {
    @Test fun savedWasherQrRequiresMatchingConfirmedServiceOwnerAndKeepsUnknownHidden() {
        val ownerA = ujingFavoriteOwner("13800000001")
        val ownerB = ujingFavoriteOwner("13800000002")
        assertTrue(ownerA != ownerB && ownerA.length == 64)
        val legacy = """[{"id":"w1","store":"A","storeId":"room","qrCode":"legacy-qr"}]"""
        assertEquals("legacy-qr", savedLaundryWasherQr(legacy, "w1"))
        assertNull(savedLaundryWasherQr(legacy, "w1", ownerA))
        assertNull(savedLaundryWasherQr(legacy, "w1", ownerB))
        assertNull(savedLaundryWasherQr(legacy, "w1", ""))

        val owned = JSONArray().put(JSONObject().put("id", "w1").put("store", "A")
            .put("storeId", "room").put("qrCode", "qr-A").put("favoriteOwner", ownerA)).toString()
        assertEquals("qr-A", savedLaundryWasherQr(owned, "w1", ownerA))
        assertNull(savedLaundryWasherQr(owned, "w1", ownerB))
        assertNull("empty owner cannot match", savedLaundryWasherQr(
            JSONArray().put(JSONObject().put("id", "w1").put("qrCode", "qr").put("favoriteOwner", "")).toString(),
            "w1", "",
        ))
        // Duplicate ambiguous rows still refuse even for matching owner.
        val dup = JSONArray()
            .put(JSONObject().put("id", "w1").put("qrCode", "qr1").put("favoriteOwner", ownerA))
            .put(JSONObject().put("id", "w1").put("qrCode", "qr2").put("favoriteOwner", ownerA)).toString()
        assertNull(savedLaundryWasherQr(dup, "w1", ownerA))
    }

    @Test fun directScanAdoptsLegacyWasherFavoriteButNeverStealsAnotherOwnersRow() {
        val ownerA = ujingFavoriteOwner("13800000001")
        val ownerB = ujingFavoriteOwner("13800000002")
        val legacy = JSONArray()
            .put(JSONObject().put("id", "w1").put("name", "旧设备名").put("store", "旧楼").put("qrCode", "old-qr"))
            .put(JSONObject().put("id", "w2").put("name", "B的设备").put("store", "B楼").put("qrCode", "b-qr").put("favoriteOwner", ownerB))
            .toString()
        val scanned = JSONObject().put("id", "w1").put("name", "西区11号6楼 洗衣机1")
            .put("store", "西区11号6楼").put("storeId", "room-1").put("qrCode", "new-qr")
        assertNull("legacy favorite cannot be used before re-scan", savedLaundryWasherQr(legacy, "w1", ownerA))

        val updated = adoptLegacyWasherFavorites(legacy, scanned, ownerA)!!
        assertEquals("new-qr", savedLaundryWasherQr(updated, "w1", ownerA))
        assertNull(savedLaundryWasherQr(updated, "w1", ownerB))
        val w1 = JSONArray(updated).getJSONObject(0)
        assertEquals(ownerA, w1.getString("favoriteOwner"))
        assertEquals("new-qr", w1.getString("qrCode"))
        assertEquals("西区11号6楼 洗衣机1", w1.getString("name"))
        assertEquals("room-1", w1.getString("storeId"))

        // 同账号重扫可刷新二维码；没有变化时返回 null。
        val renamedQr = JSONObject(scanned.toString()).put("qrCode", "newer-qr")
        val refreshed = adoptLegacyWasherFavorites(updated, renamedQr, ownerA)!!
        assertEquals("newer-qr", savedLaundryWasherQr(refreshed, "w1", ownerA))
        assertNull(adoptLegacyWasherFavorites(refreshed, renamedQr, ownerA))

        // 已归属其他账号的收藏不随扫码被接管，原数据保留。
        val stolen = JSONObject().put("id", "w2").put("name", "被改").put("store", "其他").put("storeId", "x").put("qrCode", "other-qr")
        assertNull(adoptLegacyWasherFavorites(updated, stolen, ownerA))
        assertEquals("b-qr", savedLaundryWasherQr(updated, "w2", ownerB))

        // 无匹配收藏、非法参数均不写入。
        assertNull(adoptLegacyWasherFavorites(legacy, JSONObject().put("id", "w9").put("qrCode", "q"), ownerA))
        assertNull(adoptLegacyWasherFavorites(legacy, scanned, ""))
        assertNull(adoptLegacyWasherFavorites("not-json", scanned, ownerA))
        assertNull(adoptLegacyWasherFavorites(legacy, JSONObject().put("id", "w1").put("qrCode", ""), ownerA))
        assertNull(adoptLegacyWasherFavorites(legacy, JSONObject().put("id", "bad id!").put("qrCode", "q"), ownerA))
    }
}
