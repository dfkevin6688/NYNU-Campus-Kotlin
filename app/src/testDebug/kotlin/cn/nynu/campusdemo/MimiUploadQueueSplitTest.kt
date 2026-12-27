package cn.nynu.campusdemo

import android.content.SharedPreferences
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Synthetic JVM regressions for the split upload queue, scheduler seam, worker and persistence codec. */
class MimiUploadQueueSplitTest {
    @get:Rule val temporary = TemporaryFolder()

    private val origin = "https://synthetic.example.invalid/nynu"
    private val account = "synthetic-owner"
    private val scopeKey = "scope"
    private val scopeEpoch = "epoch-1"
    private val legacyId = "legacy-photo-key-0001"

    private fun outputDir() = temporary.newFolder("queue-${System.nanoTime()}")

    private fun environment(initial: Map<String, Any?> = emptyMap()) = QueueEnvironment(
        root = outputDir(), prefs = FakePrefs(initial), origin = origin,
        account = account, scopeKey = scopeKey, scopeEpoch = scopeEpoch,
    )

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

    private fun draft(bytes: ByteArray) = MimiUploadPhotoDraft(dataUrl(bytes), MimiUploadCapture())

    private fun enqueueOne(
        queue: MimiUploadQueue,
        bytes: ByteArray,
        onResult: (MimiUploadEnqueueResult) -> Unit,
    ) = queue.enqueue(
        drafts = listOf(draft(bytes)), catIds = setOf("mimi"), catNames = mapOf("mimi" to "咪咪"),
        unknownCats = false, batchArea = null, positionConsent = true, returnResult = onResult,
    )

    private fun assertItemEquals(expected: MimiQueuedUpload, actual: MimiQueuedUpload) {
        assertEquals(expected.id, actual.id)
        assertEquals(expected.catId, actual.catId)
        assertEquals(expected.catName, actual.catName)
        assertEquals(expected.marks, actual.marks)
        assertEquals(expected.unknownCats, actual.unknownCats)
        assertEquals(
            expected.sighting?.keys()?.asSequence()?.toSet(),
            actual.sighting?.keys()?.asSequence()?.toSet(),
        )
        expected.sighting?.keys()?.forEach { key -> assertEquals(expected.sighting?.opt(key), actual.sighting?.opt(key)) }
        assertEquals(expected.status, actual.status)
        assertEquals(expected.attempts, actual.attempts)
        assertEquals(expected.sentAt, actual.sentAt)
        assertEquals(expected.createdAt, actual.createdAt)
        assertEquals(expected.runAt, actual.runAt)
        assertEquals(expected.cancelRequested, actual.cancelRequested)
        assertEquals(expected.mayHaveCommitted, actual.mayHaveCommitted)
        assertEquals(expected.issue, actual.issue)
        assertEquals(expected.receipt, actual.receipt)
        assertEquals(expected.announced, actual.announced)
        assertEquals(expected.origin, actual.origin)
        assertEquals(expected.batchId, actual.batchId)
        assertEquals(expected.batchIndex, actual.batchIndex)
        assertEquals(expected.batchSize, actual.batchSize)
    }

    private fun legacyRowJson(): String = JSONObject().apply {
        put("id", legacyId)
        put("cat_id", "mimi")
        put("cat_name", "咪咪")
        put("marks", JSONArray(listOf("huahua", "bad/id", "doudou")))
        put("unknown_cats", true)
        put("sighting", JSONObject().put("batch_area", "east").put("captured_at", "2026-12-23T19:20:00+08:00"))
        put("status", "Backoff")
        put("attempts", 2)
        put("sent_at", 1_234L)
        put("created_at", 5_678L)
        put("run_at", 9_000L)
        put("cancel_requested", false)
        put("may_have_committed", true)
        put("issue", "Network")
        put("receipt", JSONObject().put("photo_id", "a".repeat(32)).put("status", "pending"))
        put("announced", false)
        put("origin", origin)
    }.toString()

    @Test fun legacyRowsDecodeWithDefaultsAndRoundTripThroughCodec() {
        val raw = "[" + legacyRowJson() + "]"
        val decoded = MimiUploadQueueCodec.decodeRows(raw, now = 1_700_000_000_000L)
        assertEquals(1, decoded.size)
        val item = decoded.single()
        assertEquals(legacyId, item.id)
        assertEquals("mimi", item.catId)
        assertEquals("咪咪", item.catName)
        assertEquals(listOf("huahua", "doudou"), item.marks)
        assertTrue(item.unknownCats)
        assertEquals("east", item.sighting?.getString("batch_area"))
        assertEquals(MimiUploadStatus.Backoff, item.status)
        assertEquals(2, item.attempts)
        assertEquals(1_234L, item.sentAt)
        assertEquals(5_678L, item.createdAt)
        assertEquals(9_000L, item.runAt)
        assertTrue(item.mayHaveCommitted)
        assertEquals(MimiUploadIssue.Network, item.issue)
        assertEquals(MimiUploadReceipt("a".repeat(32), "pending"), item.receipt)
        assertFalse(item.announced)
        assertEquals(origin, item.origin)
        // Rows written before batch metadata existed must keep legacy defaults.
        assertEquals("", item.batchId)
        assertEquals(1, item.batchIndex)
        assertEquals(1, item.batchSize)

        val encoded = MimiUploadQueueCodec.encodeRows(decoded)
        val row = JSONArray(encoded).getJSONObject(0)
        assertEquals(
            setOf(
                "id", "cat_id", "cat_name", "marks", "unknown_cats", "sighting", "status", "attempts",
                "sent_at", "created_at", "run_at", "cancel_requested", "may_have_committed", "issue",
                "receipt", "announced", "origin", "batch_id", "batch_index", "batch_size",
            ),
            row.keys().asSequence().toSet(),
        )
        assertEquals("pending", row.getJSONObject("receipt").getString("status"))
        assertEquals(legacyId, row.getString("id"))
        assertItemEquals(item, MimiUploadQueueCodec.decodeRows(encoded, now = 1L).single())

        assertTrue(MimiUploadQueueCodec.decodeRows("{not-json", now = 1L).isEmpty())
        assertTrue(MimiUploadQueueCodec.decodeRows(null, now = 1L).isEmpty())
        val malformedRows = JSONArray()
            .put(JSONObject().put("id", "too-short"))
            .put(JSONObject().put("id", "b".repeat(20)).put("cat_id", "bad/id"))
            .put(JSONObject().put("id", "missing-status-key-01").put("cat_id", "bad/id"))
            .put(JSONObject(itemJsonWithCreatedAtMissing()))
            .put(JSONObject(itemJsonWithCreatedAtMissing()).put("cat_name", "重复行应被跳过"))
        val filtered = MimiUploadQueueCodec.decodeRows(malformedRows.toString(), now = 42L)
        assertEquals(1, filtered.size)
        assertEquals(MimiUploadStatus.Expired, filtered.single().status)
        assertEquals(42L, filtered.single().createdAt)
        assertEquals(1, filtered.single().batchIndex)
        assertEquals(1, filtered.single().batchSize)
    }

    private fun itemJsonWithCreatedAtMissing(): String = JSONObject().apply {
        put("id", "missing-created-01")
        put("cat_id", "mimi")
        put("cat_name", "咪咪")
        put("origin", origin)
    }.toString()

    @Test fun queueReadsLegacyRowsAndPersistsUpgradedRowsWithoutLosingFields() {
        val env = environment(mapOf("items" to "[${legacyRowJson()}]"))
        val queue = env.newQueue()
        try {
            assertEquals(1, queue.items.size)
            val legacy = queue.items.single()
            assertEquals(legacyId, legacy.id)
            assertTrue(legacy.mayHaveCommitted)
            queue.updateCapability(true, schedulePaused = false)
            env.scheduleCalls.clear()

            val bytes = jpeg(340)
            var result: MimiUploadEnqueueResult? = null
            enqueueOne(queue, bytes) { result = it }
            val accepted = result as MimiUploadEnqueueResult.Enqueued
            assertTrue(accepted.accepted)
            assertTrue(accepted.scheduled)
            assertEquals(2, queue.items.size)
            assertEquals(legacyId, queue.items.first().id)
            assertTrue(queue.items.first().mayHaveCommitted)
            val added = queue.items.last()
            assertEquals(MimiUploadStatus.Queued, added.status)
            assertEquals(origin, added.origin)
            assertArrayEquals(bytes, queue.imageBytes(added.id))

            val rebuilt = env.newQueue()
            try {
                assertEquals(2, rebuilt.items.size)
                assertItemEquals(legacy, rebuilt.items.first())
                assertItemEquals(added, rebuilt.items.last())
                assertEquals(legacyId, rebuilt.items.first().id)
            } finally {
                rebuilt.close()
            }
        } finally {
            queue.close()
        }
    }

    @Test fun batchRejectionLeavesNoPartialRowsOrPhotos() {
        val env = environment()
        val queue = env.newQueue()
        try {
            queue.updateCapability(true, schedulePaused = false)
            env.scheduleCalls.clear()

            // Invalid second draft rejects the whole batch before/while staging.
            val invalidData = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(ByteArray(10))
            var invalidResult: MimiUploadEnqueueResult? = null
            queue.enqueue(
                drafts = listOf(draft(jpeg(320)), MimiUploadPhotoDraft(invalidData, MimiUploadCapture())),
                catIds = setOf("mimi"), catNames = mapOf("mimi" to "咪咪"), unknownCats = false,
                batchArea = null, positionConsent = true, returnResult = { invalidResult = it },
            )
            assertTrue(invalidResult is MimiUploadEnqueueResult.Rejected)
            assertTrue(queue.items.isEmpty())
            assertTrue(env.imageDir.listFiles().orEmpty().isEmpty())
            assertTrue(env.scheduleCalls.isEmpty())

            // Capacity rejection happens after staging; the whole batch is rolled back and temp files removed.
            val full = (1..MIMI_UPLOAD_QUEUE_MAX).map { index ->
                MimiQueuedUpload(
                    id = "existing-${index.toString().padStart(12, '0')}",
                    catId = "mimi", catName = "咪咪", marks = emptyList(), unknownCats = false,
                    sighting = JSONObject(), origin = origin,
                )
            }
            env.prefs.values["items"] = MimiUploadQueueCodec.encodeRows(full)
            val fullQueue = env.newQueue()
            try {
                var capacityResult: MimiUploadEnqueueResult? = null
                enqueueOne(fullQueue, jpeg(360)) { capacityResult = it }
                val rejected = capacityResult as MimiUploadEnqueueResult.Rejected
                assertTrue(rejected.message.contains("队列剩余名额不足"))
                assertTrue(rejected.message.contains("当前最多还能加入 0 张"))
                assertEquals(MIMI_UPLOAD_QUEUE_MAX, fullQueue.items.size)
                assertEquals(full.map { it.id }, fullQueue.items.map { it.id })
                assertTrue(env.imageDir.listFiles().orEmpty().isEmpty())
                assertTrue(env.scheduleCalls.isEmpty())
            } finally {
                fullQueue.close()
            }
        } finally {
            queue.close()
        }
    }

    @Test fun scheduleFailureAfterPersistKeepsRowsPhotosAndIdempotencyKey() {
        val env = environment()
        val queue = env.newQueue()
        try {
            queue.updateCapability(true, schedulePaused = false)
            env.scheduleCalls.clear()
            env.scheduleResult = { false }

            val firstBytes = jpeg(330)
            var firstResult: MimiUploadEnqueueResult? = null
            enqueueOne(queue, firstBytes) { firstResult = it }
            val firstSaved = firstResult as MimiUploadEnqueueResult.Enqueued
            assertEquals(1, firstSaved.count)
            assertFalse(firstSaved.scheduled)
            assertTrue(firstSaved.message.contains("已保存，等待调度上传"))
            val first = queue.items.single()
            assertTrue(mimiUploadKeyValid(first.id))
            assertArrayEquals(firstBytes, File(env.imageDir, "${first.id}.jpg").readBytes())
            assertEquals(1, env.scheduleCalls.size)

            // A throwing scheduler is also reported as "saved, waiting"; persisted data stays intact.
            env.scheduleResult = { throw IllegalStateException("synthetic scheduler unavailable") }
            val secondBytes = jpeg(350)
            var secondResult: MimiUploadEnqueueResult? = null
            enqueueOne(queue, secondBytes) { secondResult = it }
            val secondSaved = secondResult as MimiUploadEnqueueResult.Enqueued
            assertFalse(secondSaved.scheduled)
            assertEquals(2, queue.items.size)
            val second = queue.items.last()
            assertTrue(mimiUploadKeyValid(second.id))
            assertEquals(first.id, queue.items.first().id)
            assertArrayEquals(firstBytes, File(env.imageDir, "${first.id}.jpg").readBytes())
            assertArrayEquals(secondBytes, File(env.imageDir, "${second.id}.jpg").readBytes())

            // Rebuilding the queue from disk preserves both records and their original keys.
            val rebuilt = env.newQueue()
            try {
                assertEquals(listOf(first.id, second.id), rebuilt.items.map { it.id })
                assertArrayEquals(firstBytes, rebuilt.imageBytes(first.id))
                assertArrayEquals(secondBytes, rebuilt.imageBytes(second.id))
                assertTrue(rebuilt.idempotencySupported)
            } finally {
                rebuilt.close()
            }
        } finally {
            queue.close()
        }
    }

    @Test fun freshQueueRecoversInterruptedUploadAndReschedulesSameKeyAndPhoto() = runBlocking {
        val env = environment()
        var clock = System.currentTimeMillis() + 1_000L
        val first = env.newQueue()
        val bytes = jpeg(370)
        val originalId: String
        try {
            first.updateCapability(true, schedulePaused = false)
            env.scheduleCalls.clear()
            var result: MimiUploadEnqueueResult? = null
            enqueueOne(first, bytes) { result = it }
            assertTrue(result is MimiUploadEnqueueResult.Enqueued)
            val queued = first.items.single()
            originalId = queued.id
            clock = queued.runAt + 1_000L
            val sending = first.begin(originalId, clock)!!
            assertEquals(MimiUploadStatus.Sending, sending.status)
            assertEquals(1, sending.attempts)
        } finally {
            first.close()
        }

        // Simulates a fresh process reading persisted prefs/files after the previous process died mid-send.
        val rebuilt = env.newQueue()
        try {
            val persisted = rebuilt.items.single()
            assertEquals(originalId, persisted.id)
            assertEquals(MimiUploadStatus.Sending, persisted.status)
            env.scheduleCalls.clear()
            var sentId: String? = null
            var sentBytes: ByteArray? = null
            var scheduledAt: Long? = null
            clock += 5_000L
            val probeRetryAt = MimiUploadWorker.runQueue(
                queue = rebuilt,
                identityCurrent = { true },
                origin = { env.origin },
                probe = { MimiUploadCapability.Supported },
                send = { item, image ->
                    sentId = item.id
                    sentBytes = image
                    MimiUploadOutcome.Retry(MimiUploadIssue.Network, uncertain = true)
                },
                schedule = { at -> scheduledAt = at; env.scheduleCalls.add(at); true },
                now = { clock },
            )
            assertNull(probeRetryAt)
            assertEquals(originalId, sentId)
            assertArrayEquals(bytes, sentBytes)
            assertEquals(1, rebuilt.items.size)
            val after = rebuilt.items.single()
            assertEquals(originalId, after.id)
            assertEquals(MimiUploadStatus.Backoff, after.status)
            assertEquals(2, after.attempts)
            assertTrue(after.mayHaveCommitted)
            assertEquals(MimiUploadIssue.Network, after.issue)
            assertEquals(clock + mimiUploadBackoff(2), after.runAt)
            assertEquals(after.runAt, scheduledAt)
            assertEquals(listOf(after.runAt), env.scheduleCalls)
            assertArrayEquals(bytes, rebuilt.imageBytes(originalId))
        } finally {
            rebuilt.close()
        }
    }

    @Test fun unknownProbePreservesRowsPhotosAndCapabilityWithBoundedRetries() = runBlocking {
        val env = environment()
        var clock = System.currentTimeMillis() + 1_000L
        val queue = env.newQueue()
        val bytes = jpeg(380)
        val originalId: String
        try {
            queue.updateCapability(true, schedulePaused = false)
            env.scheduleCalls.clear()
            var result: MimiUploadEnqueueResult? = null
            enqueueOne(queue, bytes) { result = it }
            assertTrue(result is MimiUploadEnqueueResult.Enqueued)
            originalId = queue.items.single().id
        } finally {
            queue.close()
        }
        env.scheduleCalls.clear()

        val delays = mutableListOf<Long?>()
        var sendCalls = 0
        repeat(MIMI_UPLOAD_PROBE_MAX_RETRIES + 1) { attempt ->
            clock += 31_000L
            val fresh = env.newQueue()
            try {
                assertTrue(fresh.idempotencySupported)
                val retryAt = MimiUploadWorker.runQueue(
                    queue = fresh,
                    identityCurrent = { true },
                    origin = { env.origin },
                    probe = { MimiUploadCapability.Unknown },
                    send = { _, _ -> sendCalls += 1; error("Unknown must not send") },
                    schedule = { at -> env.scheduleCalls.add(at); true },
                    now = { clock },
                )
                val expectedDelay = mimiUploadProbeRetryDelayMs(attempt + 1)
                assertEquals(expectedDelay?.let { clock + it }, retryAt)
                delays += retryAt?.let { it - clock }
                assertEquals(attempt + 1, env.prefs.values["probe_unknown_count"])
                // Temporarily unknown never downgrades a previously granted capability or touches the row.
                assertTrue(fresh.idempotencySupported)
                assertEquals(true, env.prefs.values["idempotency_supported"])
                assertEquals(originalId, fresh.items.single().id)
                assertEquals(MimiUploadStatus.Queued, fresh.items.single().status)
                assertArrayEquals(bytes, fresh.imageBytes(originalId))
            } finally {
                fresh.close()
            }
        }
        assertEquals(listOf(30_000L, 60_000L, 120_000L, null), delays)
        assertEquals(0, sendCalls)
        assertTrue(env.scheduleCalls.isEmpty())
    }

    @Test fun unsupportedProbePausesAndClearsCapabilityUnlikeUnknown() = runBlocking {
        val env = environment()
        var clock = System.currentTimeMillis() + 1_000L
        val first = env.newQueue()
        val bytes = jpeg(390)
        val originalId: String
        try {
            first.updateCapability(true, schedulePaused = false)
            env.scheduleCalls.clear()
            var result: MimiUploadEnqueueResult? = null
            enqueueOne(first, bytes) { result = it }
            assertTrue(result is MimiUploadEnqueueResult.Enqueued)
            originalId = first.items.single().id
        } finally {
            first.close()
        }
        env.scheduleCalls.clear()
        env.prefs.prefs.edit().putInt("probe_unknown_count", 2).commit()
        val fresh = env.newQueue()
        try {
            var sendCalls = 0
            val retryAt = MimiUploadWorker.runQueue(
                queue = fresh,
                identityCurrent = { true },
                origin = { env.origin },
                probe = { MimiUploadCapability.Unsupported },
                send = { _, _ -> sendCalls += 1; error("Unsupported must not send") },
                schedule = { at -> env.scheduleCalls.add(at); true },
                now = { clock },
            )
            // Explicit Unsupported is deterministic: no Unknown re-probe schedule, capability is revoked.
            assertNull(retryAt)
            assertEquals(0, sendCalls)
            assertFalse(fresh.idempotencySupported)
            assertEquals(false, env.prefs.values["idempotency_supported"])
            assertEquals(0, env.prefs.values["probe_unknown_count"])
            assertEquals(originalId, fresh.items.single().id)
            assertEquals(MimiUploadStatus.Queued, fresh.items.single().status)
            assertEquals(0L, fresh.items.single().runAt)
            assertArrayEquals(bytes, fresh.imageBytes(originalId))
            assertTrue(env.scheduleCalls.isEmpty())
        } finally {
            fresh.close()
        }
    }

    @Test fun probeBoundarySeparatesUnsupportedFromTemporaryUnknown() {
        assertEquals(
            MimiUploadCapability.Supported,
            mimiUploadProbeCapability(MimiNativeReply.Json(JSONObject().put("photo_upload_idempotency", true))),
        )
        assertEquals(
            MimiUploadCapability.Unsupported,
            mimiUploadProbeCapability(MimiNativeReply.Json(JSONObject().put("photo_upload_idempotency", false))),
        )
        assertEquals(
            MimiUploadCapability.Unsupported,
            mimiUploadProbeCapability(MimiNativeReply.Json(JSONObject())),
        )
        assertEquals(
            MimiUploadCapability.Unsupported,
            mimiUploadProbeCapability(MimiNativeReply.Failure("x", "x", 404)),
        )
        assertEquals(MimiUploadCapability.Unknown, mimiUploadProbeCapability(null))
        assertEquals(
            MimiUploadCapability.Unknown,
            mimiUploadProbeCapability(MimiNativeReply.Failure("network", "timeout")),
        )
        for (status in listOf(408, 425, 429, 500, 503)) {
            assertEquals(
                "HTTP $status must stay temporarily Unknown",
                MimiUploadCapability.Unknown,
                mimiUploadProbeCapability(MimiNativeReply.Failure("x", "x", status)),
            )
        }
        assertNull(mimiUploadProbeRetryDelayMs(0))
        assertEquals(30_000L, mimiUploadProbeRetryDelayMs(1))
        assertEquals(60_000L, mimiUploadProbeRetryDelayMs(2))
        assertEquals(120_000L, mimiUploadProbeRetryDelayMs(3))
        assertNull(mimiUploadProbeRetryDelayMs(4))
    }

    private class QueueEnvironment(
        val root: File,
        val prefs: FakePrefs,
        val origin: String,
        val account: String,
        val scopeKey: String,
        val scopeEpoch: String,
    ) {
        val queueKey = mimiUploadQueueKey(account, scopeKey, scopeEpoch, origin)
        val imageDir = File(root, "mimi-upload-private-v1/$queueKey")
        val scheduleCalls = ArrayList<Long?>()
        var scheduleResult: (Long?) -> Boolean = { true }

        fun newQueue(): MimiUploadQueue = MimiUploadQueue(
            account, scopeKey, scopeEpoch,
            MimiUploadQueuePlatform(
                origin = origin,
                queueKey = queueKey,
                imageDir = imageDir,
                prefs = prefs.prefs,
                notifier = object : MimiUploadQueueNotifier {
                    override fun isMainThread(): Boolean = true
                    override fun post(block: () -> Unit) = block()
                },
                schedule = { at -> scheduleCalls.add(at); scheduleResult(at) },
            ),
        )
    }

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
                    "commit" -> {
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
}
