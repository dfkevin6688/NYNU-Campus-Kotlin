package cn.nynu.campusdemo

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AND-012 / AND-013：统计关闭撤回与增量确认结算。 */
class NativeStatsCoreTest {
    private val install = "bind-" + "a".repeat(64)
    private val version = "9.9"
    private val day = "2026-12-26"

    private class FakePrefs(initial: Map<String, Any?> = emptyMap()) {
        private val removed = Any()
        val values = HashMap<String, Any?>(initial)
        val prefs: SharedPreferences = prefsProxy()

        private fun prefsProxy(): SharedPreferences {
            lateinit var proxy: SharedPreferences
            proxy = Proxy.newProxyInstance(
                SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "getString" -> (values[args[0] as String] as? String) ?: (args.getOrNull(1) as? String)
                    "getInt" -> (values[args[0] as String] as? Int) ?: (args.getOrNull(1) as? Int ?: 0)
                    "getBoolean" -> (values[args[0] as String] as? Boolean) ?: (args.getOrNull(1) as? Boolean ?: false)
                    "getLong" -> (values[args[0] as String] as? Long) ?: (args.getOrNull(1) as? Long ?: 0L)
                    "getFloat" -> (values[args[0] as String] as? Float) ?: (args.getOrNull(1) as? Float ?: 0f)
                    "getStringSet" -> values[args[0] as String] ?: args.getOrNull(1)
                    "contains" -> values.containsKey(args[0] as String)
                    "getAll" -> HashMap(values)
                    "edit" -> editor()
                    "registerOnSharedPreferenceChangeListener",
                    "unregisterOnSharedPreferenceChangeListener" -> Unit
                    "toString" -> "FakeSharedPreferences"
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> args?.getOrNull(0) === proxy
                    else -> throw UnsupportedOperationException("SharedPreferences.${method.name}")
                }
            } as SharedPreferences
            return proxy
        }

        private fun editor(): SharedPreferences.Editor {
            val pending = HashMap<String, Any?>()
            var clear = false
            lateinit var editor: SharedPreferences.Editor
            fun applyPending() {
                if (clear) values.clear()
                pending.forEach { (key, value) ->
                    if (value === removed) values.remove(key) else values[key] = value
                }
            }
            editor = Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "putString", "putInt", "putBoolean", "putLong", "putFloat", "putStringSet" -> {
                        pending[args[0] as String] = args[1]
                        editor
                    }
                    "remove" -> {
                        pending[args[0] as String] = removed
                        editor
                    }
                    "clear" -> {
                        clear = true
                        editor
                    }
                    "commit", "apply" -> {
                        applyPending()
                        if (method.name == "commit") true else Unit
                    }
                    "toString" -> "FakeSharedPreferences.Editor"
                    "hashCode" -> System.identityHashCode(editor)
                    "equals" -> args?.getOrNull(0) === editor
                    else -> throw UnsupportedOperationException("SharedPreferences.Editor.${method.name}")
                }
            } as SharedPreferences.Editor
            return editor
        }
    }

    private class Harness(initial: Map<String, Any?> = emptyMap()) {
        val prefs = FakePrefs(initial)
        val tasks = ArrayDeque<() -> Unit>()
        val sentBodies = ArrayList<JSONObject>()
        val sentUrls = ArrayList<String>()
        @Volatile var responder: (JSONObject) -> Int = { 200 }
        val core = NativeStatsCore(
            prefs = prefs.prefs,
            installProvider = { "bind-" + "a".repeat(64) },
            versionProvider = { "9.9" },
            originProvider = { URI("https://example.invalid/nynu") },
            sender = { url, body ->
                val json = JSONObject(body.toString(Charsets.UTF_8))
                sentUrls.add(url)
                sentBodies.add(json)
                responder(json)
            },
            schedule = { task -> tasks.addLast(task) },
            dayProvider = { "2026-12-26" },
        )

        fun runOne() {
            val task = tasks.removeFirstOrNull() ?: error("no scheduled stats task")
            task()
        }

        fun drain() {
            while (tasks.isNotEmpty()) runOne()
        }

        fun queueEvents(): List<JSONObject> {
            val raw = prefs.values["native_stats_queue"] as? String ?: return emptyList()
            val array = JSONObject(raw).optJSONArray("events") ?: return emptyList()
            return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }
    }

    private fun Harness.enable() {
        core.setEnabled(true)
        tasks.clear()
    }

    @Test fun disabledRecordNeverQueuesOrSends() {
        val h = Harness()
        h.core.record("open", "app")
        h.core.record("module", "home")
        assertTrue(h.tasks.isEmpty())
        assertFalse(h.prefs.values.containsKey("native_stats_queue"))
        assertTrue(h.sentBodies.isEmpty())
    }

    @Test fun queuedBatchIsDroppedWhenDisabledBeforeTaskStartsAndDoesNotReturnAfterReenable() {
        val h = Harness()
        h.enable()
        h.core.record("module", "home")
        val queuedTask = h.tasks.removeFirst()
        assertTrue(h.queueEvents().isNotEmpty())
        h.core.setEnabled(false)
        assertFalse("disable clears unsent queue", h.prefs.values.containsKey("native_stats_queue"))
        queuedTask()
        assertTrue("old task must not send after disable", h.sentBodies.isEmpty())

        // 重新开启后旧任务仍被代次拒绝，新事件可以正常发送。
        h.core.setEnabled(true)
        queuedTask()
        assertTrue("old task must not revive after re-enable", h.sentBodies.isEmpty())
        h.core.record("module", "home")
        h.runOne()
        assertEquals(1, h.sentBodies.size)
        assertEquals(1, h.sentBodies.single().getJSONArray("events").getJSONObject(0).getInt("n"))
        assertFalse(h.prefs.values.containsKey("native_stats_queue"))
    }

    @Test fun inFlightBatchCannotDeductAfterDisable() {
        val h = Harness()
        h.enable()
        h.core.record("open", "app")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        h.responder = {
            entered.countDown()
            release.await(4, TimeUnit.SECONDS)
            200
        }
        val task = h.tasks.removeFirst()
        val thread = Thread { task() }
        thread.start()
        assertTrue(entered.await(4, TimeUnit.SECONDS))
        h.core.setEnabled(false)
        release.countDown()
        thread.join(4_000)
        assertEquals(1, h.sentBodies.size) // 已发请求不承诺撤回
        assertFalse(h.prefs.values.containsKey("native_stats_queue"))
    }

    @Test fun restartKeepsOnlyEnabledQueuedEventsAndNewCoreCanSend() {
        val h = Harness(mapOf("stats" to "true"))
        h.core.record("module", "home")
        h.core.record("module", "home")
        // 未执行的旧任务丢弃，模拟进程重建后由新核心读取持久化队列。
        val rebuiltH = Harness(h.prefs.values)
        rebuiltH.core.record("module", "home")
        rebuiltH.runOne()
        assertEquals(1, rebuiltH.sentBodies.size)
        val body = rebuiltH.sentBodies.single()
        assertEquals("native_stats_queue row from before restart plus new event", 3, body.getJSONArray("events").getJSONObject(0).getInt("n"))
        assertFalse(rebuiltH.prefs.values.containsKey("native_stats_queue"))
    }

    @Test fun sameKeyIncrementDuringSendLeavesRemainderAndNeverOverDeletes() {
        val h = Harness()
        h.enable()
        h.core.record("module", "home")
        assertEquals(1, h.queueEvents().single().getInt("n"))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        h.responder = {
            entered.countDown()
            release.await(4, TimeUnit.SECONDS)
            200
        }
        val firstTask = h.tasks.removeFirst()
        val thread = Thread { firstTask() }
        thread.start()
        assertTrue(entered.await(4, TimeUnit.SECONDS))
        // 发送期间同一键再记一次：本地计数变为 2，但首个请求只携带 1。
        h.core.record("module", "home")
        assertEquals(2, h.queueEvents().single().getInt("n"))
        release.countDown()
        thread.join(4_000)
        assertEquals(1, h.sentBodies.size)
        assertEquals(1, h.sentBodies[0].getJSONArray("events").getJSONObject(0).getInt("n"))
        assertEquals("only confirmed increment deducted", 1, h.queueEvents().single().getInt("n"))

        // 下一个任务补发剩余 1 条；成功后清空。
        h.runOne()
        assertEquals(2, h.sentBodies.size)
        assertEquals(1, h.sentBodies[1].getJSONArray("events").getJSONObject(0).getInt("n"))
        assertFalse(h.prefs.values.containsKey("native_stats_queue"))
    }

    @Test fun differentKeyAddedDuringSendIsPreservedAfterPartialConfirmation() {
        val h = Harness()
        h.enable()
        h.core.record("open", "app")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        h.responder = { entered.countDown(); release.await(4, TimeUnit.SECONDS); 200 }
        val firstTask = h.tasks.removeFirst()
        val thread = Thread { firstTask() }
        thread.start()
        assertTrue(entered.await(4, TimeUnit.SECONDS))
        h.core.record("module", "grid")
        val during = h.queueEvents()
        assertEquals(2, during.size)
        release.countDown()
        thread.join(4_000)
        val remaining = h.queueEvents()
        assertEquals(1, remaining.size)
        assertEquals("grid", remaining.single().getString("target"))
        assertEquals(1, remaining.single().getInt("n"))

        h.runOne()
        val second = h.sentBodies.last().getJSONArray("events")
        assertEquals(1, second.length())
        assertEquals("grid", second.getJSONObject(0).getString("target"))
        assertFalse(h.prefs.values.containsKey("native_stats_queue"))
    }

    @Test fun failedUploadKeepsCountsAndRetriesSameKeyOnce() {
        val h = Harness()
        h.enable()
        h.core.record("module", "tasks")
        h.responder = { 503 }
        h.runOne()
        assertEquals(1, h.queueEvents().single().getInt("n"))

        h.responder = { 200 }
        h.core.uploadOnce(h.core.epochForTest())
        assertEquals(2, h.sentBodies.size)
        assertEquals(1, h.sentBodies.last().getJSONArray("events").getJSONObject(0).getInt("n"))
        assertFalse(h.prefs.values.containsKey("native_stats_queue"))
    }

    @Test fun duplicateReceiptAndWrongGenerationCannotDoubleDeduct() {
        val h = Harness()
        h.enable()
        h.core.record("module", "home")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        h.responder = { entered.countDown(); release.await(4, TimeUnit.SECONDS); 200 }
        val task = h.tasks.removeFirst()
        val thread = Thread { task() }
        thread.start()
        assertTrue(entered.await(4, TimeUnit.SECONDS))
        h.core.record("module", "home")
        release.countDown()
        thread.join(4_000)
        assertEquals(1, h.queueEvents().single().getInt("n"))

        val body = h.sentBodies.single()
        val batchId = body.getString("batch")
        val epoch = h.core.epochForTest()
        val counts = mapOf("2026-12-26|9.9|module|home" to 1)
        assertFalse("duplicate receipt must not deduct again", h.core.confirmDelivered(batchId, epoch, install, counts))
        assertFalse("wrong epoch must not deduct", h.core.confirmDelivered("other-batch", epoch - 1, install, counts))
        assertFalse("wrong install must not deduct", h.core.confirmDelivered("other-batch", epoch, install.replace('a', 'b'), counts))
        assertEquals(1, h.queueEvents().single().getInt("n"))
    }

    @Test fun oldGenerationSuccessCannotDeductAfterDisableAndReenable() {
        val h = Harness()
        h.enable()
        h.core.record("module", "home")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        h.responder = { entered.countDown(); release.await(4, TimeUnit.SECONDS); 200 }
        val oldTask = h.tasks.removeFirst()
        val thread = Thread { oldTask() }
        thread.start()
        assertTrue(entered.await(4, TimeUnit.SECONDS))

        h.core.setEnabled(false)
        h.core.setEnabled(true)
        h.tasks.clear()
        h.core.record("module", "home")
        assertEquals(1, h.queueEvents().single().getInt("n"))
        release.countDown()
        thread.join(4_000)
        // 旧代次成功回执不得扣掉重开后新产生的事件。
        assertEquals(1, h.queueEvents().single().getInt("n"))
        h.runOne()
        assertEquals(2, h.sentBodies.size)
        assertEquals(1, h.sentBodies.last().getJSONArray("events").getJSONObject(0).getInt("n"))
        assertFalse(h.prefs.values.containsKey("native_stats_queue"))
    }

    @Test fun lostResponseAcrossRestartReplaysFrozenBatchBeforeNewCounts() {
        val h = Harness()
        h.enable()
        val receipts = mutableMapOf<String, Int>()
        fun ingest(body: JSONObject) {
            receipts.putIfAbsent(body.getString("batch"), body.getJSONArray("events").getJSONObject(0).getInt("n"))
        }
        h.responder = { ingest(it); throw java.io.IOException("lost response") }
        h.core.record("open", "app")
        h.runOne()
        val rebuilt = Harness(h.prefs.values)
        rebuilt.responder = { ingest(it); 200 }
        rebuilt.core.record("open", "app")
        rebuilt.drain()
        assertEquals(2, rebuilt.sentBodies.size)
        assertEquals(h.sentBodies.single().toString(), rebuilt.sentBodies.first().toString())
        assertEquals(2, receipts.values.sum())
        assertTrue(rebuilt.queueEvents().isEmpty())
    }

    private fun seeded(rows: JSONArray): Harness = Harness(mapOf("stats" to "true",
        "native_stats_queue" to JSONObject().put("install", install).put("events", rows).toString()))

    private fun row(date: String, n: Int, v: String = version) = JSONObject().put("day", date)
        .put("n", n).put("version", v).put("event", "open").put("target", "app")

    @Test fun oldRowsCannotPoisonNewRowsAndChunksKeepOriginalVersion() {
        val h = seeded(JSONArray().put(row("2026-11-24",1)).put(row("2026-11-25",501,"8.8"))
            .put(row("2026-12-27",3)).put(row(day,500)).put(row(day,2,"invalid")))
        h.core.uploadOnce(h.core.epochForTest())
        h.drain()
        assertEquals(listOf("8.8","8.8",version), h.sentBodies.map { it.getString("version") })
        assertEquals(listOf(500,1,500), h.sentBodies.map { it.getJSONArray("events").getJSONObject(0).getInt("n") })
        assertTrue(h.queueEvents().isEmpty())
    }

    @Test fun rowLimitAndUnknownRejectionPreserveCounts() {
        val rows = JSONArray()
        repeat(151) { rows.put(row(day,1)) }
        val h = seeded(rows)
        h.responder = { 400 }
        h.core.uploadOnce(h.core.epochForTest())
        assertEquals(151,h.queueEvents().size)
        h.responder = { 200 }
        h.core.uploadOnce(h.core.epochForTest())
        h.drain()
        assertEquals(listOf(150,150,1),h.sentBodies.map { it.getJSONArray("events").length() })
        assertEquals(h.sentBodies[0].getString("batch"), h.sentBodies[1].getString("batch"))
        assertTrue(h.queueEvents().isEmpty())
    }
}
