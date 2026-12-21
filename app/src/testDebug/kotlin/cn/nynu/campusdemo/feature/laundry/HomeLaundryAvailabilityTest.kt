package cn.nynu.campusdemo.feature.laundry

import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HomeLaundryAvailabilityTest {
    @Test fun compactChoosesMostUsedEvenWhenAnotherRoomIsFree() {
        val items = favorites()
        val usage = HomeLaundryUsage
        var history = ""
        fun wash(order: String, room: String) {
            history = usage.record(history, "demo", order, "machine-$room", room)
        }
        fun preferred() = usage.preferred(items, history, "demo")?.id
        assertEquals("a", preferred())
        wash("11", "a")
        wash("12", "b")
        assertEquals("b", preferred())
        wash("13", "b")
        wash("11", "a")
        assertEquals("b", preferred())
        assertEquals("a", usage.preferred(items, history, "other")?.id)
        assertEquals("a", usage.preferred(items.take(1), history, "demo")?.id)
        assertFalse(history.contains("machine-"))
    }

    @org.junit.Test fun simulatorGetsSeededRoomsWithoutTouchingLiveReader() = kotlinx.coroutines.runBlocking {
        val samples = selectLaundryHomeSource(true, ::offlineLaundryHomeSnapshot) { error("real session opened") }
        org.junit.Assert.assertEquals(listOf("空闲", "占用"), samples.rows.map { it.label })
        org.junit.Assert.assertEquals("离线演示", samples.notice)
        val real = HomeLaundrySnapshot(notice = "synthetic live")
        org.junit.Assert.assertSame(real, selectLaundryHomeSource(false, { error("wrong demo route") }) { real })
    }

    private val noon = Instant.parse("2026-12-18T04:00:00Z").toEpochMilli()
    private fun favorites() = decodeLaundryLegacyFavorites(JSONObject().put("stores", JSONArray()
        .put(JSONObject().put("id","a").put("name","西区7A5楼"))
        .put(JSONObject().put("id","b").put("name","西区7B5楼")))).items
    private fun response(free: Int, total: Int) = LaundryReadReply.Ok(JSONObject().put("devices", JSONArray()
        .put(JSONObject().put("device", JSONObject().put("deviceTypeName","洗衣机").put("free",free).put("total",total)))))
    @Test fun cachedFreshRoomsAreRankedWithoutMixingUnits() = kotlinx.coroutines.runBlocking<Unit> {
        val cache = HomeLaundryCache(); var dt = 0L; var calls = 0
        suspend fun snapshot(token: String = "fixture-a", manual: Boolean = false) = cache.read(token, favorites(), false, manual,
            { noon + dt }, { dt }) { calls++; if(it.storeId == "a") response(0,1) else response(2,3) }
        val rows = snapshot().rows
        assertTrue(rows[0].title.contains("7B")); assertEquals("空闲 2/3 台", rows[0].label)
        assertTrue(rows[1].title.contains("7A")); assertEquals("占用", rows[1].label)
        dt += 1000; assertEquals(noon, snapshot(manual=true).updated); assertEquals(2,calls)
        dt += HOME_LAUNDRY_COOLDOWN; snapshot(manual=true); assertEquals(4,calls)
        dt += 1; snapshot(); assertEquals(4,calls)
        snapshot("fixture-b"); assertEquals(6,calls)
        dt += HOME_LAUNDRY_TTL; snapshot("fixture-b"); assertEquals(8,calls)
    }

    @Test fun stoppedSignedOutEmptyAndFailedAreNotVacancy() = kotlinx.coroutines.runBlocking<Unit> {
        val cache = HomeLaundryCache(); val items = favorites()
        assertTrue(cache.read("",items,false,false,{noon},{0}) { error("unexpected request") }.notice.contains("登录"))
        assertTrue(cache.read("x",items,false,false,{noon-8*3600000},{0}) { error("unexpected request") }.notice.contains("暂停"))
        assertTrue(cache.read("x",emptyList(),false,false,{noon},{0}) { error("unexpected request") }.notice.contains("收藏"))
        var time = 0L
        suspend fun sample(reply: LaundryReadReply) = cache.read("x",items,false,false,{noon+time},{time}) { reply }
        assertTrue(sample(response(1,1)).rows.all { it.label == "空闲" })
        time += HOME_LAUNDRY_TTL
        val failed = sample(LaundryReadReply.Failed("network"))
        assertTrue(failed.notice.contains("失败")); assertNull(failed.updated); assertTrue(failed.rows.all { it.label == "未知" })
        time += HOME_LAUNDRY_TTL; assertTrue(sample(LaundryReadReply.Unavailable("paused")).notice.contains("暂停"))
        time += HOME_LAUNDRY_TTL; assertTrue(sample(LaundryReadReply.Unauthorized).notice.contains("过期"))
        time += HOME_LAUNDRY_TTL; assertTrue(sample(response(4,2)).rows.all { it.label == "未知" })
    }

    @Test fun twoFavoriteMachinesInOneRoomUseOneRoomQuery() = kotlinx.coroutines.runBlocking<Unit> {
        val machines = JSONArray()
        for (id in listOf("one","two")) machines.put(JSONObject().put("id",id).put("name",id)
            .put("store","西区7B5楼").put("storeId","same"))
        val items = decodeLaundryLegacyFavorites(JSONObject().put("washers", machines)).items
        var calls = 0
        val result = HomeLaundryCache().read("x",items,false,false,{noon},{0}) { calls++; response(0,3) }
        assertTrue(result.rows.any { it.title.contains("one") }); assertTrue(result.rows.any { it.title.contains("two") })
        assertEquals(1,calls); assertEquals(2,result.rows.size); assertTrue(result.rows.all { it.label == "空闲 0/3 台" })
    }
    @Test fun fastRoomPublishedBeforeSlowRoomCompletes() = kotlinx.coroutines.runBlocking<Unit> {
        val slow = kotlinx.coroutines.CompletableDeferred<Unit>()
        val intermediate = mutableListOf<HomeLaundrySnapshot>()
        val result = kotlinx.coroutines.withTimeout(2500L) {
            HomeLaundryCache().read("x",favorites(),false,false,{noon},{0L}, progress = {
                intermediate += it
                if (it.rows.any { row -> row.label=="空闲" } && it.rows.any { row -> row.label=="未知" }) slow.complete(Unit)
            }) { q ->
                if(q.storeId=="a") { slow.await(); response(0,1) } else response(1,1)
            }
        }
        assertTrue(slow.isCompleted)
        assertEquals(listOf("空闲","占用"),result.rows.map{it.label})
    }

}
