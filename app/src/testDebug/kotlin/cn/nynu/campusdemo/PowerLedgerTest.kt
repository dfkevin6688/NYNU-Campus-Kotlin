package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.power.MeterCache
import cn.nynu.campusdemo.feature.power.PowerLedger
import cn.nynu.campusdemo.feature.power.PowerPoint

class PowerLedgerTest {
    private val storage = mutableMapOf<String, String>()
    private fun cache(scope: String = "current") = MeterCache(scope, storage::get) { key, value ->
        storage[key] = value
        true
    }
    private fun room(id: String, building: String = "1", area: String = "1") =
        """{"areaId":"$area","buildId":"$building","roomId":"$id","savedAt":100}"""
    private val first = room("01")
    private val second = room("02")
    private val reading = """{"at":120,"power":"12.35"}"""
    private fun snapshot(binding: String, scope: String = "current") =
        PowerLedger.restore(JSONObject(cache(scope).update("load", binding, "{}")))

    @Test fun roomAndLoginBoundariesSurviveReopen() {
        cache().update("record", first, reading)
        for (binding in listOf(second, room("01","2"), room("01","1","2"), room("1"))) {
            assertNull(snapshot(binding).last)
            assertTrue(snapshot(binding).points.isEmpty())
        }
        assertNull(snapshot(first, "different").last)
        cache().update("record", second, """{"at":140,"power":"40"}""")
        assertEquals(listOf(PowerPoint(120L, 12.35)), snapshot(first).points)
        assertEquals(40.0, snapshot(second).last!!.power, 0.0)
        cache().update("clear", second, "null")
        assertTrue(snapshot(second).points.isEmpty())
        assertEquals(40.0, snapshot(second).last!!.power, 0.0)
        assertEquals(1, snapshot(first).points.size)
    }

    @Test fun legacyHistoryImportedOnceOnlyAfterBinding() {
        val old = """{"reading":$reading,"points":[{"t":99,"p":90},{"t":120,"p":12.35}]}"""
        cache().update("load", first, old)
        assertEquals(listOf(PowerPoint(120L,12.35)),snapshot(first).points)
        cache().update("clear", first, "null")
        cache().update("load", first, old)
        assertTrue(snapshot(first).points.isEmpty())
        val noStamp = JSONObject(second).apply { remove("savedAt") }.toString()
        cache().update("load", noStamp, old)
        assertTrue(snapshot(second).points.isEmpty())
    }

    @Test fun staleInvalidOrFailedReadKeepsPreviousBalance() {
        cache().update("record", first, reading)
        val before = snapshot(first)
        for (bad in listOf("""{"at":101,"power":"300"}""","""{"at":130,"power":"-1"}""",
            """{"at":140,"power":"NaN"}""", """{"at":160,"power":"1000000000"}""",
            """{"at":140,"power":"1","error":"offline"}""", "null", "{}")) {
            assertEquals("", cache().update("record", first, bad))
            assertEquals(before, snapshot(first))
        }
        assertEquals("",cache().update("record",room("1:2"),reading))
        assertEquals("",MeterCache("current",storage::get) { _,_ -> false }.update("record",first,reading))
    }

    @Test fun concurrentCachesDoNotOverwriteHistoryOrRegressLatest() {
        val backing = java.util.concurrent.ConcurrentHashMap<String, String>()
        val saving = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val newerRead = java.util.concurrent.CountDownLatch(1)
        val older = MeterCache("concurrent", backing::get) { key, value ->
            saving.countDown()
            check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
            backing[key] = value
            true
        }
        val newer = MeterCache("concurrent", { key ->
            newerRead.countDown()
            backing[key]
        }) { key, value -> backing[key] = value; true }
        val oldTask = java.util.concurrent.FutureTask { older.update("record", first, reading) }
        val latest = """{"at":60120,"power":"11.35"}"""
        val newTask = java.util.concurrent.FutureTask { newer.update("record", first, latest) }
        val oldThread = Thread(oldTask).apply { isDaemon = true }
        val newThread = Thread(newTask).apply { isDaemon = true }
        oldThread.start()
        try {
            assertTrue(saving.await(5, java.util.concurrent.TimeUnit.SECONDS))
            newThread.start()
            val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
            while (newThread.state != Thread.State.BLOCKED && newerRead.count > 0 && System.nanoTime() < deadline)
                Thread.yield()
            assertEquals(Thread.State.BLOCKED, newThread.state)
            assertEquals(1L, newerRead.count)
        } finally {
            release.countDown()
        }
        assertTrue(oldTask.get(5, java.util.concurrent.TimeUnit.SECONDS).isNotEmpty())
        assertTrue(newTask.get(5, java.util.concurrent.TimeUnit.SECONDS).isNotEmpty())
        assertEquals("", older.update("record", first, reading))
        val result = PowerLedger.restore(JSONObject(backing.values.single()))
        assertEquals(listOf(PowerPoint(120, 12.35), PowerPoint(60120, 11.35)), result.points)
        assertEquals(PowerPoint(60120, 11.35), result.last)
    }
}
