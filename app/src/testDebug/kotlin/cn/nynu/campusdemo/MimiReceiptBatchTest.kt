package cn.nynu.campusdemo

import android.content.SharedPreferences
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import cn.nynu.campusdemo.feature.cats.MimiQueuedUpload
import cn.nynu.campusdemo.feature.cats.MimiUploadCleanupIo
import cn.nynu.campusdemo.feature.cats.MimiUploadQueue
import cn.nynu.campusdemo.feature.cats.MimiUploadQueueCodec
import cn.nynu.campusdemo.feature.cats.MimiUploadQueueGate
import cn.nynu.campusdemo.feature.cats.MimiUploadQueueNotifier
import cn.nynu.campusdemo.feature.cats.MimiUploadQueuePlatform
import cn.nynu.campusdemo.feature.cats.MimiUploadReceipt
import cn.nynu.campusdemo.feature.cats.MimiUploadStatus
import cn.nynu.campusdemo.feature.cats.mimiUploadQueueKey
import cn.nynu.campusdemo.feature.cats.clearMimiUploadStateExclusive

/** AND-014：回执处理移到后台小批次提交，主线程无同步磁盘写且中断后可恢复。 */
class MimiReceiptBatchTest {
    @get:Rule val temporary = TemporaryFolder()

    private class CountingPrefs(initial: Map<String, Any?> = emptyMap()) {
        private val removed = Any()
        val values = ConcurrentHashMap<String, Any?>(initial)
        val commitThreads = CopyOnWriteArrayList<Long>()
        val readThreads = CopyOnWriteArrayList<Long>()
        @Volatile var commits = 0
        @Volatile var encodedRows = 0
        val prefs: SharedPreferences = prefsProxy()

        private fun prefsProxy(): SharedPreferences {
            lateinit var proxy: SharedPreferences
            proxy = Proxy.newProxyInstance(
                SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "getString" -> {
                        readThreads.add(Thread.currentThread().id)
                        (values[args[0] as String] as? String) ?: (args.getOrNull(1) as? String)
                    }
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
                    "toString" -> "CountingPrefs"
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
                    "commit" -> {
                        val encoded = pending["items"] as? String
                        if (encoded != null) {
                            commitThreads.add(Thread.currentThread().id)
                            commits++
                            encodedRows += JSONArray(encoded).length()
                        }
                        applyPending()
                        true
                    }
                    "apply" -> {
                        applyPending()
                        Unit
                    }
                    "toString" -> "CountingPrefs.Editor"
                    "hashCode" -> System.identityHashCode(editor)
                    "equals" -> args?.getOrNull(0) === editor
                    else -> throw UnsupportedOperationException("SharedPreferences.Editor.${method.name}")
                }
            } as SharedPreferences.Editor
            return editor
        }
    }

    private inner class Fixture(count: Int) {
        val root: File = temporary.newFolder("receipts-${System.nanoTime()}")
        val prefs = CountingPrefs()
        val gate = MimiUploadQueueGate()
        val origin = "https://synthetic.example.invalid/nynu"
        val queueKey = mimiUploadQueueKey("owner", "scope", "epoch-1", origin)
        val imageDir = File(root, "mimi-upload-private-v1/$queueKey")
        val items = (1..count).map { i ->
            val key = i.toString().padStart(20, 'q') + i.toString().padStart(2, '0')
            MimiQueuedUpload(
                id = key.takeLast(20).padStart(20, 'q'),
                catId = "mimi", catName = "咪咪", marks = emptyList(), unknownCats = false, sighting = null,
                status = MimiUploadStatus.Accepted,
                receipt = MimiUploadReceipt(i.toString().padStart(32, '0'), if (i % 2 == 0) "approved" else "pending"),
                createdAt = i.toLong(),
            ).also { item ->
                // ids must be unique and valid; use deterministic 20+ char key.
            }
        }.let { list ->
            // Rebuild with guaranteed unique keys.
            (1..count).map { i ->
                val id = ("receipt" + i.toString().padStart(13, '0')).padStart(20, 'q').takeLast(20)
                MimiQueuedUpload(
                    id = id, catId = "mimi", catName = "咪咪", marks = emptyList(), unknownCats = false,
                    sighting = null, status = MimiUploadStatus.Accepted,
                    receipt = MimiUploadReceipt(i.toString().padStart(32, 'a'), if (i % 2 == 0) "approved" else "pending"),
                    createdAt = i.toLong(),
                )
            }
        }

        init {
            prefs.values["items"] = MimiUploadQueueCodec.encodeRows(items)
        }

        fun newQueue(): MimiUploadQueue = MimiUploadQueue(
            "owner", "scope", "epoch-1",
            MimiUploadQueuePlatform(
                origin = origin, queueKey = queueKey, imageDir = imageDir, prefs = prefs.prefs,
                notifier = object : MimiUploadQueueNotifier {
                    override fun isMainThread(): Boolean = false
                    override fun post(block: () -> Unit) = block()
                },
                schedule = { true }, gate = gate,
            ),
        )

        fun rows(): List<MimiQueuedUpload> =
            MimiUploadQueueCodec.decodeRows(prefs.values["items"] as? String)

        fun resetCounters() {
            prefs.commits = 0
            prefs.encodedRows = 0
            prefs.commitThreads.clear()
            prefs.readThreads.clear()
        }

        fun cleanup() = root.deleteRecursively()
    }

    @Test fun backlogProcessesInRecoverableBatchesWithNoCallerThreadDisk() {
        for (count in listOf(1, 9, 30, 200)) {
            val f = Fixture(count)
            try {
                val queue = f.newQueue()
                f.resetCounters()
                val caller = Thread.currentThread().id
                val deliveries = CopyOnWriteArrayList<String>()
                runBlocking {
                    val job = launch(start = CoroutineStart.UNDISPATCHED) {
                        queue.followReceipts(active = { deliveries.size < count }) { receipt ->
                            assertEquals("delivery callback stays on UI caller", caller, Thread.currentThread().id)
                            deliveries.add(receipt.photoId)
                        }
                    }
                    withTimeout(10_000) { job.join() }
                }
                assertEquals("all receipts delivered", count, deliveries.size)
                assertEquals("deliveries unique", count, deliveries.toSet().size)
                val expectedCommits = (count + 19) / 20
                assertEquals("commit count batched for n=$count", expectedCommits, f.prefs.commits)
                assertEquals("each batch encodes full queue once", expectedCommits * count, f.prefs.encodedRows)
                assertTrue("no synchronous disk commit on caller", f.prefs.commitThreads.none { it == caller })
                assertTrue("no queue read on caller during follow", f.prefs.readThreads.none { it == caller })
                assertTrue("all rows marked announced", f.rows().all { it.announced })
                assertTrue("original ids/receipts preserved", f.rows().map { it.id }.toSet() == f.items.map { it.id }.toSet())
            } finally {
                f.cleanup()
            }
        }
    }

    @Test fun duplicateObservationDoesNotRedeliverOrRewrite() {
        val f = Fixture(9)
        try {
            val queue = f.newQueue()
            f.resetCounters()
            val first = CopyOnWriteArrayList<String>()
            runBlocking {
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    queue.followReceipts({ first.size < 9 }) { first.add(it.photoId) }
                }
                withTimeout(5_000) { job.join() }
            }
            assertEquals(9, first.size)
            assertEquals(1, f.prefs.commits)
            // 新队列实例重复观察同一持久化队列：不应再交付或写盘。
            val second = CopyOnWriteArrayList<String>()
            val queue2 = f.newQueue()
            f.resetCounters()
            runBlocking {
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    queue2.followReceipts({ second.size < 9 }) { second.add(it.photoId) }
                }
                delay(350)
                job.cancel()
                job.join()
            }
            assertTrue(second.isEmpty())
            assertEquals(0, f.prefs.commits)
            assertEquals(0, f.prefs.encodedRows)
        } finally {
            f.cleanup()
        }
    }

    @Test fun deliveryFailureKeepsUnannouncedReceiptRecoverable() {
        val f = Fixture(5)
        try {
            val queue = f.newQueue()
            f.resetCounters()
            val delivered = CopyOnWriteArrayList<String>()
            val attempts = java.util.concurrent.atomic.AtomicInteger(0)
            runBlocking {
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    queue.followReceipts({ delivered.size < 5 }) { receipt ->
                        if (attempts.getAndIncrement() == 1) throw IllegalStateException("synthetic deliver failure")
                        delivered.add(receipt.photoId)
                    }
                }
                withTimeout(5_000) { job.join() }
            }
            assertEquals(5, delivered.size)
            assertEquals(5, delivered.toSet().size)
            assertTrue(f.rows().all { it.announced })
        } finally {
            f.cleanup()
        }
    }

    @Test fun leavePageCancellationPersistsDeliveredSubsetAndNewInstanceRecoversRest() {
        val f = Fixture(30)
        try {
            val queue = f.newQueue()
            f.resetCounters()
            val delivered = CopyOnWriteArrayList<String>()
            lateinit var job: kotlinx.coroutines.Job
            var cancelled = false
            runBlocking {
                job = launch(start = CoroutineStart.UNDISPATCHED) {
                    queue.followReceipts(active = { !cancelled && delivered.size < 30 }) { receipt ->
                        delivered.add(receipt.photoId)
                        if (delivered.size == 5) {
                            cancelled = true
                            job.cancel()
                        }
                    }
                }
                withTimeout(5_000) { job.join() }
            }
            assertEquals(5, delivered.size)
            val afterCancel = f.rows()
            assertEquals(5, afterCancel.count { it.announced })
            assertEquals(25, afterCancel.count { !it.announced })
            assertTrue(delivered.toSet().containsAll(afterCancel.filter { it.announced }.map { it.receipt!!.photoId }))

            // 模拟重启/重新进入：新队列实例补齐剩余回执，不遗漏也不重复已持久化项。
            val queue2 = f.newQueue()
            val rest = CopyOnWriteArrayList<String>()
            val already = afterCancel.filter { it.announced }.map { it.receipt!!.photoId }.toSet()
            runBlocking {
                val job2 = launch(start = CoroutineStart.UNDISPATCHED) {
                    queue2.followReceipts(active = { rest.size < 25 }) { receipt -> rest.add(receipt.photoId) }
                }
                withTimeout(5_000) { job2.join() }
            }
            assertEquals(25, rest.size)
            assertEquals(0, rest.toSet().intersect(already).size)
            assertEquals(30, (delivered + rest).toSet().size)
            assertTrue(f.rows().all { it.announced })
        } finally {
            f.cleanup()
        }
    }

    @Test fun exitCleanupInvalidatesFollowLoopAndSwitchedAccountDeliversNothing() {
        val f = Fixture(5)
        try {
            val queue = f.newQueue()
            f.resetCounters()
            val cleared = clearMimiUploadStateExclusive(f.gate, object : MimiUploadCleanupIo {
                override fun cancelScheduler(): Boolean = true
                override fun listPrefTargets(): List<String> = listOf("mimi.upload.v1.${f.queueKey}")
                override fun clearPref(name: String): Boolean { f.prefs.values.clear(); return true }
                override fun prefResidual(name: String): Boolean = f.prefs.values.isNotEmpty()
                override fun deleteImageRoot(): Boolean = true
                override fun imageResidual(): Boolean = false
            })
            assertTrue(cleared.ok)
            val delivered = CopyOnWriteArrayList<String>()
            runBlocking {
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    queue.followReceipts({ true }) { delivered.add(it.photoId) }
                }
                delay(100)
                job.cancel()
                job.join()
            }
            assertTrue(delivered.isEmpty())
            assertTrue(f.rows().isEmpty())
        } finally {
            f.cleanup()
        }
    }
}
