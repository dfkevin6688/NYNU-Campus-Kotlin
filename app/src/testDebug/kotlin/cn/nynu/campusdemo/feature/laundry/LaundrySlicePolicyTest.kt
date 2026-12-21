package cn.nynu.campusdemo.feature.laundry

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic JVM tests for the pure laundry nearby/favorites policy components. */
class LaundrySlicePolicyTest {
    private fun row(id: String, floor: String = "1", name: String = "洗衣房 $id") =
        LaundryNearbyRow(id, name, "title $id", "", "空闲 1 占用 1", floor, "", 1, 2, null)

    private fun query(key: String, storeId: String, deviceTypeId: Int = 0, washer: Boolean = false) =
        LaundryFavoriteQuery(key, storeId, deviceTypeId, "房间 $storeId", washer)

    @Test fun mergeRowsKeepsPrimaryFirstAndDeduplicatesByStoreId() {
        val a = row("a")
        val b = row("b")
        val c = row("c")
        val merged = LaundryNearbyPolicy.mergeRows(listOf(a, b), listOf(b, c))
        assertEquals(listOf("a", "b", "c"), merged.map { it.storeId })
        assertSame(b, merged[1])
        val fallbackOnly = listOf(c)
        assertSame(fallbackOnly, LaundryNearbyPolicy.mergeRows(emptyList(), fallbackOnly))
    }

    @Test fun fallbackDecisionFollowsExistingIndexRules() {
        val withFallback = LaundryBuildingQuery("7A", "7A 西区", fallbackAlways = false)
        val always = LaundryBuildingQuery("7A", "7A 西区", fallbackAlways = true)
        val noFallback = LaundryBuildingQuery("8号楼", null, fallbackAlways = false)
        assertFalse(LaundryNearbyPolicy.shouldQueryFallback(true, always, emptyList()))
        assertFalse(LaundryNearbyPolicy.shouldQueryFallback(false, null, emptyList()))
        assertFalse(LaundryNearbyPolicy.shouldQueryFallback(false, noFallback, emptyList()))
        assertTrue(LaundryNearbyPolicy.shouldQueryFallback(false, withFallback, emptyList()))
        assertTrue(LaundryNearbyPolicy.shouldQueryFallback(false, always, listOf(row("a"))))
        assertFalse(LaundryNearbyPolicy.shouldQueryFallback(false, withFallback, listOf(row("a"))))
    }

    @Test fun issuePolicyBuildsKeptResultSuffixesAndFavoritesSummaries() {
        assertEquals("查询失败，请稍后重试。", LaundryIssuePolicy.nearbyFailure(false, ""))
        assertEquals("boom（显示上次结果）", LaundryIssuePolicy.nearbyFailure(true, "boom"))
        assertEquals("查询失败，请稍后重试。", LaundryIssuePolicy.storeFailure(false, " "))
        assertEquals("读取失败（显示上次结果）", LaundryIssuePolicy.storeFailure(true, "读取失败"))
        assertEquals("U净没有返回这间洗衣房的设备状态，请刷新重试。",
            LaundryIssuePolicy.storeMissingModelsIssue(false))
        assertEquals("U净没有返回这间洗衣房的设备状态，请刷新重试。（显示上次结果）",
            LaundryIssuePolicy.storeMissingModelsIssue(true))
        assertNull(LaundryIssuePolicy.storeSuccessIssue(2))
        assertEquals("U净暂未返回可显示的洗衣机状态。", LaundryIssuePolicy.storeSuccessIssue(0))
        assertEquals("收藏暂时无法读取，请稍后重试。", LaundryIssuePolicy.favoritesFailure(""))
        assertNull(LaundryIssuePolicy.favoritesFinishIssue(0, 0, ""))
        assertEquals("收藏状态暂时无法读取，请稍后重试。", LaundryIssuePolicy.favoritesFinishIssue(1, 0, ""))
        assertEquals("err", LaundryIssuePolicy.favoritesFinishIssue(1, 0, "err"))
        assertEquals("部分收藏状态未更新，可刷新重试。", LaundryIssuePolicy.favoritesFinishIssue(1, 2, "err"))
    }

    @Test fun favoritePlannerSharesOneReadPerRoomAndPropagatesStatuses() {
        val store = query("store:room-1", "room-1")
        val washer1 = query("washer:1", "room-1", washer = true)
        val washer2 = query("washer:2", "room-1", washer = true)
        val other = query("store:room-2", "room-2")
        val plan = LaundryFavoritePlanner.plan(listOf(store, washer1, washer2, other))
        assertEquals(2, plan.groups.size)
        assertEquals(2, plan.queries.size)
        assertSame(store, plan.queries[0])
        assertSame(other, plan.queries[1])

        val statuses = linkedMapOf(
            "store:room-1" to "查询中…", "washer:1" to "查询中…", "washer:2" to "查询中…", "store:room-2" to "查询中…",
        )
        LaundryFavoritePlanner.markGroupFailed(plan, store, statuses)
        assertEquals(LaundryFavoritePlanner.FAILED_STATUS, statuses["store:room-1"])
        assertEquals(LaundryFavoritePlanner.FAILED_STATUS, statuses["washer:1"])
        assertEquals(LaundryFavoritePlanner.FAILED_STATUS, statuses["washer:2"])
        assertEquals("查询中…", statuses["store:room-2"])

        val emptyDevices = JSONObject().put("devices", JSONArray())
        LaundryFavoritePlanner.applyGroupSuccess(plan, washer1, emptyDevices, statuses)
        assertEquals("状态待确认", statuses["store:room-1"])
        assertEquals("请在原页面查看设备状态", statuses["washer:1"])
        assertEquals("请在原页面查看设备状态", statuses["washer:2"])
        assertEquals("查询中…", statuses["store:room-2"])

        val devices = JSONObject().put("devices", JSONArray().put(JSONObject().put("device",
            JSONObject().put("deviceTypeName", "滚筒").put("free", 2).put("total", 4))))
        LaundryFavoritePlanner.applyGroupSuccess(plan, other, devices, statuses)
        assertEquals("空闲 2 占用 2", statuses["store:room-2"])
        assertEquals("请在原页面查看设备状态", statuses["washer:1"])
    }
}
