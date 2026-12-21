package cn.nynu.campusdemo.feature.laundry

import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第一片纯数据口径的合成测试：楼栋查询关键词、服务时段、附近行投影与排序、收藏只读解析（无二维码）、
 * 设备状态展示与状态汇总、现有 UjingApi 回包分类。全部使用合成数据；不联网、不读真实凭据。
 */
class LaundrySliceDataTest {
    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")

    @Test fun buildingQueryKeywordsKeepBothExistingIndexStyles() {
        assertEquals(
            LaundryBuildingQuery(primary = "东区8", fallback = "东区-8", fallbackAlways = false),
            laundryBuildingQuery(LaundryArea.EAST, "8号楼"),
        )
        assertEquals(
            LaundryBuildingQuery(primary = "东区11", fallback = "东区-11", fallbackAlways = false),
            laundryBuildingQuery(LaundryArea.EAST, "11号楼"),
        )
        assertEquals(
            LaundryBuildingQuery(primary = "西区8", fallback = "西区-8", fallbackAlways = false),
            laundryBuildingQuery(LaundryArea.WEST, "8号楼"),
        )
        assertEquals(
            LaundryBuildingQuery(primary = "中区-7A", fallback = "中区7A", fallbackAlways = true),
            laundryBuildingQuery(LaundryArea.CENTER, "7A"),
        )
        assertNull(laundryBuildingQuery(LaundryArea.EAST, LaundryCampusBuildings.OTHER))
        assertNull(laundryBuildingQuery(LaundryArea.NONE, "8号楼"))
        assertEquals(listOf("4号楼", "6号楼", "7号楼", "8号楼", "其他"),
            LaundryCampusBuildings.buildings(LaundryArea.EAST))
        assertEquals(listOf("7号楼"), LaundryCampusBuildings.buildings(LaundryArea.CENTER))
        assertEquals(listOf("8号楼", "9号楼", "10号楼", "11号楼"),
            LaundryCampusBuildings.buildings(LaundryArea.WEST))
    }

    @Test fun serviceWindowFollowsThePublishedHoursOnly() {
        fun at(hour: Int, minute: Int): Long =
            LocalDateTime.of(2026, 12, 16, hour, minute).atZone(shanghai).toInstant().toEpochMilli()
        assertFalse(LaundryServiceWindow.closedAt(at(6, 0)))
        assertFalse(LaundryServiceWindow.closedAt(at(12, 0)))
        assertFalse(LaundryServiceWindow.closedAt(at(22, 29)))
        assertTrue(LaundryServiceWindow.closedAt(at(22, 30)))
        assertTrue(LaundryServiceWindow.closedAt(at(23, 59)))
        assertTrue(LaundryServiceWindow.closedAt(at(0, 0)))
        assertTrue(LaundryServiceWindow.closedAt(at(5, 59)))
        assertFalse(LaundryServiceWindow.closedAt(at(6, 0), shanghai))
        // 同一时刻换时区应按传入时区判断（合成验证，不依赖运行机器时区）。
        assertFalse(LaundryServiceWindow.closedAt(at(22, 29), ZoneId.of("UTC")))
    }

    private fun store(
        id: String,
        name: String,
        free: Any? = 1,
        total: Any? = 2,
        distance: Any? = null,
        category: Int = 1,
    ): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("storeInfo", JSONArray().put(JSONObject().apply {
            put("category", category)
            if (free != null) put("access", free)
            if (total != null) put("num", total)
        }))
        if (distance != null) put("distance", distance)
    }

    private fun storeList(vararg rows: JSONObject): JSONArray = JSONArray().apply { rows.forEach(::put) }

    @Test fun nearbyRowsReuseStoreProjectionWasherAddressAndNaturalSorting() {
        val rows = laundryNearbyRows(
            "东区 8号楼",
            other = false,
            storeList = storeList(
                store("a", "东区-8号楼2楼10号机", free = 1, total = 2),
                store("b", "东区-8号楼1楼1号机", free = 3, total = 5),
                store("c", "东区-8号楼2楼2号机", free = null, total = null),
                store("other-building", "东区-6号楼1楼1号机"),
                store("dryer-only", "东区-8号楼3楼1号机", category = 2),
                store("bad", "东区-8号楼4楼1号机", free = 9, total = 2),
            ),
        )
        assertEquals(listOf("b", "c", "a", "bad"), rows.map { it.storeId })
        assertEquals(listOf("1", "2", "2", "4"), rows.map { it.floor })
        assertEquals("东区 8 1楼 1号机", rows[0].title)
        assertEquals("空闲 3 占用 2", rows[0].status)
        assertEquals("空闲数待确认", rows[1].status)
        assertEquals("东区 8 2楼 2号机", rows[1].title)
        assertEquals("东区 8 2楼 10号机", rows[2].title)
        assertEquals("空闲 1 占用 1", rows[2].status)
        assertEquals("东区 8 4楼 1号机", rows[3].title)
        assertEquals("空闲数待确认", rows[3].status)
        assertEquals("", rows[0].detail)
        // 楼层选项：结果层 + 已选层（哪怕当前没有结果），数字排序、"unknown" 最后。
        assertEquals(listOf("1", "2", "4"), laundryNearbyFloors(rows, "", false))
        assertEquals(listOf("1", "2", "3", "4"), laundryNearbyFloors(rows, "3", false))
        val unknownRows = listOf(rows[0].copy(floor = "unknown"))
        assertEquals(listOf("2", "unknown"), laundryNearbyFloors(unknownRows, "2", false))
    }

    @Test fun otherNearbyRowsKeepSourceOrderDistanceAndNeverOfferFloors() {
        val rows = laundryNearbyRows(
            "东区 其他",
            other = true,
            storeList = storeList(
                store("one", "7B5楼1", free = 4, total = 8, distance = 0.25),
                store("two", "西区-7B5楼1"),
                store("three", "8号楼2楼3号机", free = null, total = 0),
            ),
        )
        assertEquals(listOf("one", "three"), rows.map { it.storeId })
        assertEquals("7B5楼1", rows[0].title)
        assertEquals("约 250 米", rows[0].detail)
        assertEquals("空闲 4 占用 4", rows[0].status)
        assertEquals("暂无可查设备", rows[1].status)
        assertTrue(laundryNearbyFloors(rows, "2", true).isEmpty())
        assertFalse(rows.any { it.title.contains("西区") })
    }

    @Test fun favoritesDecodeIsReadOnlyDropsQrCodesAndKeepsLegacyOrder() {
        val washers = JSONArray()
            .put(JSONObject().put("id", "w1").put("name", "滚筒 1号").put("store", "东区-8号楼2楼1号机")
                .put("storeId", "s1").put("qrCode", "SECRET-QR-VALUE"))
            .put(JSONObject().put("id", "w2").put("name", "波轮 2号").put("store", "").put("storeId", ""))
            .put(JSONObject().put("id", "w3").put("store", "x"))
            .put(JSONObject().put("id", 5).put("name", "非法 id").put("store", "x"))
            .put(JSONObject().put("id", "w4").put("name", "有效").put("store", "东区-8号楼1楼1号机").put("storeId", "s1"))
        val stores = JSONArray()
            .put(JSONObject().put("id", "s1").put("name", "东区-8号楼2楼1号机").put("total", 1).put("deviceTypeId", 3))
            .put(JSONObject().put("id", "s2").put("name", "西区-7B5楼1").put("deviceTypeId", "bad"))
            .put(JSONObject().put("id", "s3").put("name", "   ").put("total", 2))
        val decoded = decodeLaundryLegacyFavorites(JSONObject()
            .put("washers", washers.toString())
            .put("stores", stores))
        assertFalse(decoded.malformed)
        // 既有 laundrySaved 口径：店铺 s1 已被洗衣机收藏（storeId=s1）覆盖，不再重复列出；s2 保留。
        assertEquals(listOf("washer:w1", "washer:w2", "washer:w4", "store:s2"), decoded.items.map { it.key })
        assertTrue(decoded.items.none { it.key == "store:s1" })
        val first = decoded.items[0]
        assertEquals(LaundryFavoriteKind.WASHER, first.kind)
        assertEquals("东区 8 2楼 1号机", first.title)
        assertEquals("s1", first.storeId)
        assertEquals("东区-8号楼2楼1号机", first.storeName)
        assertTrue(first.hasLiveStatus)
        assertFalse(first.toString().contains("SECRET-QR-VALUE"))
        assertFalse(decoded.items.toString().contains("SECRET-QR-VALUE"))
        val noStore = decoded.items[1]
        assertEquals("洗衣机", noStore.title)
        assertEquals("波轮 2号", noStore.detail)
        assertFalse(noStore.hasLiveStatus)
        assertEquals("请在原页面查看设备状态", noStore.defaultStatus)
        val storeOne = decoded.items[3]
        assertEquals(LaundryFavoriteKind.STORE, storeOne.kind)
        assertEquals("store:s2", storeOne.key)
        assertEquals("西区 7B 5楼 1号机", storeOne.title)
        assertEquals("西区-7B5楼1", storeOne.detail)
        assertNull(storeOne.total)
        assertNull(storeOne.deviceTypeId)
        assertEquals("查询中…", storeOne.defaultStatus)
        assertEquals(LaundryFavoriteQuery("store:s2", "s2", 0, "西区-7B5楼1", washer = false), laundryFavoriteQuery(storeOne))
        assertEquals(LaundryFavoriteQuery("washer:w1", "s1", 0, "东区-8号楼2楼1号机", washer = true), laundryFavoriteQuery(first))
        assertNull(laundryFavoriteQuery(noStore))
        assertEquals("查询中…", laundryFavoriteInitialStatuses(decoded.items)["store:s2"])
        assertEquals("请在原页面查看设备状态", laundryFavoriteInitialStatuses(decoded.items)["washer:w2"])
    }

    @Test fun favoritesDecodeAcceptsArraysEmptyAndMalformedValues() {
        val arrays = decodeLaundryLegacyFavorites(JSONObject()
            .put("washers", JSONArray())
            .put("stores", JSONArray().put(JSONObject().put("id", "s").put("name", "西区-7B5楼1"))))
        assertFalse(arrays.malformed)
        assertEquals(listOf("store:s"), arrays.items.map { it.key })
        val empty = decodeLaundryLegacyFavorites(JSONObject())
        assertFalse(empty.malformed)
        assertTrue(empty.items.isEmpty())
        val blank = decodeLaundryLegacyFavorites(JSONObject().put("washers", "  ").put("stores", ""))
        assertFalse(blank.malformed)
        assertTrue(blank.items.isEmpty())
        val malformed = decodeLaundryLegacyFavorites(JSONObject().put("washers", "not-json").put("stores", "[]"))
        assertTrue(malformed.malformed)
        assertTrue(malformed.items.isEmpty())
        val wrongType = decodeLaundryLegacyFavorites(JSONObject().put("washers", 1).put("stores", "[]"))
        assertTrue(wrongType.malformed)
    }

    private fun device(name: String, free: Any?, total: Any?, wait: Any? = null): JSONObject =
        JSONObject().put("device", JSONObject().apply {
            put("deviceTypeName", name)
            if (free != null) put("free", free)
            if (total != null) put("total", total)
            if (wait != null) put("waitTime", wait)
        })

    private fun devices(vararg rows: JSONObject): JSONObject = JSONObject().put("devices", JSONArray().apply { rows.forEach(::put) })

    @Test fun deviceProjectionAndStoreDisplayReuseExistingAvailabilityRules() {
        val data = devices(
            device("滚筒", free = 0, total = 2, wait = 8),
            device("烘干机", free = 1, total = 1),
            device("波轮", free = 1, total = 3, wait = 5),
            device("洗鞋机", free = 1, total = 1),
        )
        val models = laundryDeviceModels(data)
        assertEquals(listOf("滚筒", "波轮"), models?.map { it.name })
        assertEquals(listOf(0, 1), models?.map { it.free })
        assertEquals(listOf(2, 3), models?.map { it.total })
        assertEquals(listOf(8, 5), models?.map { it.wait })
        val at = LocalDateTime.of(2026, 12, 15, 20, 34).atZone(shanghai).toInstant().toEpochMilli()
        val display = laundryStoreDisplay("东区-8号楼2楼1号机", models!!, at, shanghai)
        assertNotNull(display)
        assertEquals("洗衣房", display!!.status)
        assertEquals("东区-8号楼2楼1号机", display!!.place)
        assertEquals("设备状态", display!!.title)
        assertEquals(
            listOf("滚筒 · 空闲 0 占用 2 · 预计等 8 分钟", "波轮 · 空闲 1 占用 2", "上次刷新 20:34"),
            display!!.lines,
        )
        assertNull(laundryDeviceModels(JSONObject()))
        assertEquals(emptyList<LaundryDeviceModel>(), laundryDeviceModels(JSONObject().put("devices", JSONArray())))
    }

    @Test fun favoriteStatusesNeverInventAvailabilityOrDeviceState() {
        val normal = devices(
            device("滚筒", free = 0, total = 2, wait = 8),
            device("波轮", free = 1, total = 3, wait = 5),
        )
        assertEquals("空闲 1 占用 4", laundryStoreFavoriteStatus(normal))
        assertEquals("空闲 1 占用 4", laundryWasherFavoriteStatus(normal))
        val invalid = devices(device("滚筒", free = 3, total = 2))
        assertEquals("状态待确认", laundryStoreFavoriteStatus(invalid))
        assertEquals("状态待确认", laundryWasherFavoriteStatus(invalid))
        val missingCount = devices(device("滚筒", free = null, total = 2))
        assertEquals("状态待确认", laundryStoreFavoriteStatus(missingCount))
        val empty = devices()
        assertEquals("状态待确认", laundryStoreFavoriteStatus(empty))
        assertEquals("请在原页面查看设备状态", laundryWasherFavoriteStatus(empty))
        assertNull(laundryDeviceModels(JSONObject()))
        assertEquals("状态待确认", laundryStoreFavoriteStatus(JSONObject()))
        assertEquals("请在原页面查看设备状态", laundryWasherFavoriteStatus(JSONObject()))
    }

    @Test fun upstreamRepliesReuseExistingSuccessAndErrorMapping() {
        val ok = LaundryReadReplies.from(JSONObject().put("code", 0).put("data", JSONObject().put("storeList", JSONArray())))
        assertTrue(ok is LaundryReadReply.Ok)
        assertEquals(0, (ok as LaundryReadReply.Ok).data.getJSONArray("storeList").length())
        assertTrue(LaundryReadReplies.from(JSONObject().put("code", 200).put("data", JSONObject()).put("data", JSONObject())) is LaundryReadReply.Ok)
        assertTrue(LaundryReadReplies.from(JSONObject().put("code", 0)) is LaundryReadReply.Ok)
        assertEquals(LaundryReadReply.Unauthorized, LaundryReadReplies.from(JSONObject().put("code", 401)))
        val stopped = LaundryReadReplies.from(JSONObject().put("code", 2005).put("msg", "fixture"))
        assertTrue(stopped is LaundryReadReply.Unavailable)
        assertTrue((stopped as LaundryReadReply.Unavailable).reason.contains("22:30"))
        val stoppedByMessage = LaundryReadReplies.from(JSONObject().put("code", -1).put("msg", "设备已停用"))
        assertTrue(stoppedByMessage is LaundryReadReply.Unavailable)
        assertTrue((stoppedByMessage as LaundryReadReply.Unavailable).reason.contains("已停用"))
        val rate = LaundryReadReplies.from(JSONObject().put("code", 429).put("msg", "fixture"))
        assertEquals(LaundryReadReply.Failed("请求太频繁，请稍后重试"), rate)
        assertEquals(LaundryReadReply.Failed("U净返回了无法读取的结果"), LaundryReadReplies.from(JSONObject().put("code", -999)))
        assertTrue(LaundryReadReplies.from(null) is LaundryReadReply.Failed)
        val supplied = LaundryReadReplies.from(JSONObject().put("code", 1002).put("msg", "合成参数错误"))
        assertEquals(LaundryReadReply.Failed("请求参数不对"), supplied)
    }

    @Test fun phoneMaskAndPlaceLabelNeverLeakUnexpectedInput() {
        assertEquals("138****0000", laundryPhoneMask("13800000000"))
        assertEquals("", laundryPhoneMask(""))
        assertEquals("", laundryPhoneMask("12345"))
        assertEquals("", laundryPhoneMask("1380000000a"))
        assertEquals("138****0000", laundryPhoneMask(" 13800000000 "))
        assertEquals("西区 · 7B5楼1", laundryPlaceLabel("西区-7B5楼1"))
        assertEquals("东区 · 8号楼 · 2楼", laundryPlaceLabel("东区—8号楼－2楼"))
        assertEquals("样品", laundryPlaceLabel(" 样品 "))
    }
}
