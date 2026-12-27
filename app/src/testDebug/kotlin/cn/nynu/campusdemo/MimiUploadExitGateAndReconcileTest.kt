package cn.nynu.campusdemo

import android.content.SharedPreferences
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** AND-007 / AND-009：退出与本地提交互斥、旧代次失效、孤儿文件宽限期对账。 */
class MimiUploadExitGateAndReconcileTest {
    @get:Rule val temporary = TemporaryFolder()

    private val origin = "https://synthetic.example.invalid/nynu"
    private val account = "synthetic-owner"
    private val scopeKey = "scope"
    private val scopeEpoch = "epoch-1"

    private fun jpeg(size: Int = 320): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        out.write(byteArrayOf(
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
            'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0,
            1, 1, 0, 0, 1, 0, 1, 0, 0,
        ))
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02))
        while (out.size() < size - 2) out.write(0x12)
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    private fun dataUrl(bytes: ByteArray): String =
        "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes)

    private fun draft(bytes: ByteArray = jpeg()) = MimiUploadPhotoDraft(dataUrl(bytes), MimiUploadCapture())

    private class FakePrefs(initial: Map<String, Any?> = emptyMap()) {
        private val removed = Any()
        val values = HashMap<String, Any?>(initial)
        val prefs: SharedPreferences = prefsProxy()
        @Volatile var blockCommit = false
        var commitEntered: CountDownLatch? = null
        var commitRelease: CountDownLatch? = null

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
                    "commit" -> {
                        if (blockCommit) {
                            commitEntered?.countDown()
                            commitRelease?.await(5, TimeUnit.SECONDS)
                        }
                        applyPending()
                        true
                    }
                    "apply" -> {
                        applyPending()
                        Unit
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

    private inner class Fixture(initial: Map<String, Any?> = emptyMap()) {
        val root: File = temporary.newFolder("gate-${System.nanoTime()}")
        val prefs = FakePrefs(initial)
        val gate = MimiUploadQueueGate()
        val queueKey = mimiUploadQueueKey(account, scopeKey, scopeEpoch, origin)
        val imageDir = File(root, "mimi-upload-private-v1/$queueKey")
        val imageRoot = File(root, "mimi-upload-private-v1")
        val scheduleCalls = ArrayList<Long?>()
        val schedulerCancels = AtomicInteger(0)
        var failScheduler = false
        var failPrefClear = false
        var failImageDelete = false
        val io = object : MimiUploadCleanupIo {
            override fun cancelScheduler(): Boolean {
                if (failScheduler) return false
                schedulerCancels.incrementAndGet()
                return true
            }
            override fun listPrefTargets(): List<String> = listOf("mimi.upload.v1.$queueKey")
            override fun clearPref(name: String): Boolean {
                if (failPrefClear) return false
                prefs.values.clear()
                return true
            }
            override fun prefResidual(name: String): Boolean = prefs.values.isNotEmpty()
            override fun deleteImageRoot(): Boolean {
                if (failImageDelete) return false
                return imageRoot.deleteRecursively() && !imageRoot.exists()
            }
            override fun imageResidual(): Boolean = imageRoot.exists()
        }

        fun newQueue(): MimiUploadQueue = MimiUploadQueue(
            account, scopeKey, scopeEpoch,
            MimiUploadQueuePlatform(
                origin = origin, queueKey = queueKey, imageDir = imageDir, prefs = prefs.prefs,
                notifier = object : MimiUploadQueueNotifier {
                    override fun isMainThread(): Boolean = true
                    override fun post(block: () -> Unit) = block()
                },
                schedule = { at -> scheduleCalls.add(at); true },
                gate = gate,
            ),
        )

        fun enqueue(queue: MimiUploadQueue, onResult: (MimiUploadEnqueueResult) -> Unit) = queue.enqueue(
            drafts = listOf(draft()), catIds = setOf("mimi"), catNames = mapOf("mimi" to "咪咪"),
            unknownCats = false, batchArea = null, positionConsent = false, returnResult = onResult,
        )

        fun rows(): List<MimiQueuedUpload> =
            MimiUploadQueueCodec.decodeRows(prefs.values["items"] as? String)

        fun cleanup() {
            prefs.blockCommit = false
            prefs.commitRelease?.countDown()
            root.deleteRecursively()
        }
    }

    private fun enqueueOne(f: Fixture, queue: MimiUploadQueue): MimiQueuedUpload {
        var result: MimiUploadEnqueueResult? = null
        f.enqueue(queue) { result = it }
        assertTrue("enqueue should succeed: ${result?.message}", result is MimiUploadEnqueueResult.Enqueued)
        assertEquals(1, f.rows().size)
        assertTrue(File(f.imageDir, f.rows().single().id + ".jpg").isFile)
        return f.rows().single()
    }

    @Test fun exitCleanupWaitsForInFlightLocalCommitAndLeavesNoRowsImagesOrSchedules() {
        val f = Fixture()
        try {
            val q1 = f.newQueue()
            q1.updateCapability(true, false)
            val item = enqueueOne(f, q1)
            val schedulesBefore = f.scheduleCalls.size

            // 旧任务已进入本地提交区（transition 内 commit 阻塞并持有读锁）。
            f.prefs.blockCommit = true
            f.prefs.commitEntered = CountDownLatch(1)
            f.prefs.commitRelease = CountDownLatch(1)
            val writeDone = CountDownLatch(1)
            Thread { q1.begin(item.id, item.runAt); writeDone.countDown() }.start()
            assertTrue(f.prefs.commitEntered!!.await(4, TimeUnit.SECONDS))

            // 退出清理开始：必须等待已进入本地提交区的写者结束，不能抢跑清理。
            val cleanupDone = CountDownLatch(1)
            var cleanupResult: MimiUploadCleanupResult? = null
            Thread {
                cleanupResult = clearMimiUploadStateExclusive(f.gate, f.io)
                cleanupDone.countDown()
            }.start()
            assertFalse("cleanup must wait for active local writer", cleanupDone.await(250, TimeUnit.MILLISECONDS))

            f.prefs.commitRelease!!.countDown()
            assertTrue(writeDone.await(4, TimeUnit.SECONDS))
            assertTrue(cleanupDone.await(4, TimeUnit.SECONDS))
            assertTrue(cleanupResult!!.ok)
            assertTrue(f.rows().isEmpty())
            assertFalse(f.imageRoot.exists())
            assertEquals(schedulesBefore, f.scheduleCalls.size)

            // 旧队列代次永久失效：迟到写者不能再建行/图片/调度或能力标记。
            var rejected: MimiUploadEnqueueResult? = null
            f.enqueue(q1) { rejected = it }
            assertTrue(rejected is MimiUploadEnqueueResult.Rejected)
            q1.updateCapability(true, false)
            q1.noteProbeUnknown(5_000L)
            q1.resetProbeFailures()
            q1.finish(item.id, MimiUploadOutcome.Accepted(MimiUploadReceipt("a".repeat(32), "pending")), 9_999L)
            q1.cancel(item.id)
            q1.retry(item.id)
            assertTrue(f.rows().isEmpty())
            assertFalse(f.imageRoot.exists())
            assertEquals(schedulesBefore, f.scheduleCalls.size)

            // 新登录创建的新代次可以正常写入、调度并恢复上传。
            val q2 = f.newQueue()
            q2.updateCapability(true, false)
            val fresh = enqueueOne(f, q2)
            assertTrue(f.scheduleCalls.size > schedulesBefore)
            assertEquals(fresh.id, f.rows().single().id)
        } finally {
            f.cleanup()
        }
    }

    @Test fun failedExitCleanupStaysRetryableAndKeepsOldGenerationBlocked() {
        val f = Fixture()
        try {
            val q1 = f.newQueue()
            q1.updateCapability(true, false)
            enqueueOne(f, q1)
            f.failImageDelete = true
            val first = clearMimiUploadStateExclusive(f.gate, f.io)
            assertFalse(first.ok)
            assertTrue(first.failures.contains("images"))
            // 即使镜像删除失败，旧代次也已被撤销，不能补写回退。
            var rejected: MimiUploadEnqueueResult? = null
            f.enqueue(q1) { rejected = it }
            assertTrue(rejected is MimiUploadEnqueueResult.Rejected)
            assertTrue(f.imageRoot.exists())

            f.failImageDelete = false
            val retry = clearMimiUploadStateExclusive(f.gate, f.io)
            assertTrue(retry.ok)
            assertFalse(f.imageRoot.exists())
            assertTrue(f.rows().isEmpty())

            val q2 = f.newQueue()
            q2.updateCapability(true, false)
            val fresh = enqueueOne(f, q2)
            assertEquals(fresh.id, f.rows().single().id)
        } finally {
            f.cleanup()
        }
    }

    private fun queuedRow(
        id: String,
        status: MimiUploadStatus = MimiUploadStatus.Queued,
        createdAt: Long = 1_000L,
        sighting: JSONObject? = JSONObject().put("synthetic", true),
    ) = MimiQueuedUpload(
        id = id, catId = "mimi", catName = "咪咪", marks = emptyList(), unknownCats = false,
        sighting = sighting, status = status, createdAt = createdAt,
        origin = origin,
    )

    private fun fileAt(dir: File, name: String, modified: Long, content: Byte = 1): File =
        File(dir, name).apply {
            parentFile.mkdirs()
            writeBytes(byteArrayOf(content))
            setLastModified(modified)
        }

    private fun setRows(f: Fixture, rows: List<MimiQueuedUpload>) {
        f.prefs.values["items"] = MimiUploadQueueCodec.encodeRows(rows)
    }

    @Test fun malformedIndexNeverDeletesOrphansAsIfQueueWereEmpty() {
        val now = 1_800_000_000_000L
        val f = Fixture(mapOf("items" to "[{"))
        try {
            val old = now - MIMI_UPLOAD_ORPHAN_GRACE_MS - 60_000L
            val orphan = fileAt(f.imageDir, "b".repeat(18) + ".jpg", old, 2)
            val tmp = fileAt(f.imageDir, "c".repeat(18) + ".tmp", old, 3)
            val q = f.newQueue()
            q.expire(now)
            q.recoverInterrupted(now)
            assertTrue("malformed index must not be rewritten", (f.prefs.values["items"] as String) == "[{")
            assertTrue("orphan preserved on malformed index", orphan.exists())
            assertTrue("tmp preserved on malformed index", tmp.exists())
            assertEquals(MimiUploadQueueIndex.Malformed, MimiUploadQueueCodec.inspect("[{"))
        } finally {
            f.cleanup()
        }
    }

    @Test fun emptyTableReclaimsOnlyOldUnreferencedFilesAndHonorsGracePeriod() {
        val now = 1_800_000_000_000L
        val f = Fixture(mapOf("items" to "[]"))
        try {
            val old = now - MIMI_UPLOAD_ORPHAN_GRACE_MS - 60_000L
            val recent = now - 60_000L
            val oldOrphan = fileAt(f.imageDir, "b".repeat(18) + ".jpg", old, 2)
            val oldTmp = fileAt(f.imageDir, "c".repeat(18) + ".tmp", old, 3)
            val freshOrphan = fileAt(f.imageDir, "d".repeat(18) + ".jpg", recent, 4)
            val freshTmp = fileAt(f.imageDir, "e".repeat(18) + ".tmp", recent, 5)
            val unrelated = fileAt(f.imageDir, "keep.json", old, 6)
            val q = f.newQueue()
            q.expire(now)
            assertEquals(MimiUploadQueueIndex.Empty, MimiUploadQueueCodec.inspect("[]"))
            assertFalse(oldOrphan.exists())
            assertFalse(oldTmp.exists())
            assertTrue("within grace period must be kept", freshOrphan.exists())
            assertTrue("fresh tmp within grace must be kept", freshTmp.exists())
            assertTrue("non-queue file must not be touched", unrelated.exists())
            assertEquals("[]", f.prefs.values["items"])
        } finally {
            f.cleanup()
        }
    }

    @Test fun recoveryKeepsInFlightRowKeyPhotoAndReclaimsOnlyConfirmedOrphans() {
        val now = 1_800_000_000_000L
        val oldTime = now - MIMI_UPLOAD_ORPHAN_GRACE_MS - 60_000L
        val inFlightId = "a".repeat(20)
        val unconfirmedId = "f".repeat(20)
        val f = Fixture()
        try {
            val sending = queuedRow(inFlightId, MimiUploadStatus.Sending).copy(attempts = 1, sentAt = 10L)
            val unconfirmed = queuedRow(unconfirmedId, MimiUploadStatus.Unconfirmed, sighting = null)
            setRows(f, listOf(sending, unconfirmed))
            val trackedPhoto = fileAt(f.imageDir, "$inFlightId.jpg", oldTime, 7)
            val trackedTmp = fileAt(f.imageDir, "$inFlightId.tmp", oldTime, 8)
            val unconfirmedPhoto = fileAt(f.imageDir, "$unconfirmedId.jpg", oldTime, 9)
            val orphan = fileAt(f.imageDir, "0".repeat(20) + ".jpg", oldTime, 10)
            val orphanTmp = fileAt(f.imageDir, "1".repeat(20) + ".tmp", oldTime, 11)

            val q = f.newQueue()
            q.recoverInterrupted(now)
            val rows = f.rows()
            assertEquals(2, rows.size)
            val recovered = rows.first { it.id == inFlightId }
            assertEquals(MimiUploadStatus.Backoff, recovered.status)
            assertEquals("original idempotency key preserved", inFlightId, recovered.id)
            assertTrue(recovered.sighting != null)
            assertEquals(MimiUploadStatus.Unconfirmed, rows.first { it.id == unconfirmedId }.status)
            assertTrue("referenced photo kept", trackedPhoto.exists())
            assertTrue("referenced tmp kept at reconcile time", trackedTmp.exists())
            assertTrue("unconfirmed row reference kept", unconfirmedPhoto.exists())
            assertFalse("unreferenced old jpg reclaimed", orphan.exists())
            assertFalse("unreferenced old tmp reclaimed", orphanTmp.exists())

            // 该照片仍可供原键重试发送。
            var sent: ByteArray? = null
            sent = q.imageBytes(inFlightId)
            assertTrue(sent != null && sent!!.isNotEmpty())
        } finally {
            f.cleanup()
        }
    }
}
