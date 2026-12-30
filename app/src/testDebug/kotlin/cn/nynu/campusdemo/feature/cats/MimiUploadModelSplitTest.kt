package cn.nynu.campusdemo.feature.cats

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MIMI_UPLOAD_PROBE_MAX_RETRIES
import cn.nynu.campusdemo.feature.cats.MIMI_UPLOAD_PROBE_RETRY_BASE_MS
import cn.nynu.campusdemo.feature.cats.MimiNativeReply
import cn.nynu.campusdemo.feature.cats.MimiQueuedUpload
import cn.nynu.campusdemo.feature.cats.MimiUploadArea
import cn.nynu.campusdemo.feature.cats.MimiUploadAreaChoice
import cn.nynu.campusdemo.feature.cats.MimiUploadCapability
import cn.nynu.campusdemo.feature.cats.MimiUploadCapture
import cn.nynu.campusdemo.feature.cats.MimiUploadGps
import cn.nynu.campusdemo.feature.cats.MimiUploadIssue
import cn.nynu.campusdemo.feature.cats.MimiUploadLocationSource
import cn.nynu.campusdemo.feature.cats.MimiUploadOutcome
import cn.nynu.campusdemo.feature.cats.MimiUploadPhotoDraft
import cn.nynu.campusdemo.feature.cats.MimiUploadReceipt
import cn.nynu.campusdemo.feature.cats.MimiUploadV2Adapter
import cn.nynu.campusdemo.feature.cats.mimiUploadQueuedUploads
import cn.nynu.campusdemo.feature.cats.mimiUploadIncludeExactLocation
import cn.nynu.campusdemo.feature.cats.mimiUploadCaptureWithBatchSettings
import cn.nynu.campusdemo.feature.cats.mimiParseExifLocalDateTime
import cn.nynu.campusdemo.feature.cats.mimiUploadCapturedAt
import cn.nynu.campusdemo.feature.cats.mimiUploadDerivedOffset
import cn.nynu.campusdemo.feature.cats.mimiUploadParseGpsDegrees
import cn.nynu.campusdemo.feature.cats.mimiUploadParseRational
import cn.nynu.campusdemo.feature.cats.mimiUploadGpsFromExifText
import cn.nynu.campusdemo.feature.cats.mimiExifGpsHpError
import cn.nynu.campusdemo.feature.cats.mimiUploadSighting
import cn.nynu.campusdemo.feature.cats.mimiUploadSuggestArea
import cn.nynu.campusdemo.feature.cats.mimiUploadDeviceOffset
import cn.nynu.campusdemo.feature.cats.mimiUploadBatchesForDisplay
import cn.nynu.campusdemo.feature.cats.mimiUploadProbeRetryDelayMs
import cn.nynu.campusdemo.feature.cats.mimiUploadProbeCapability
import cn.nynu.campusdemo.feature.cats.mimiUploadOutcome
import cn.nynu.campusdemo.feature.cats.mimiUploadRetryAfter
import cn.nynu.campusdemo.feature.cats.mimiUploadBackoff

/** Synthetic regressions for the split batch-upload model: EXIF, area/consent, queue pagination and retry policy. */
class MimiUploadModelSplitTest {
    private val gps = MimiUploadGps.read(32.12345, 118.12345, 12.5)!!
    private val captured = "2026-12-23T19:20:00+08:00"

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

    private class RecordingConnection(
        private val status: Int = 202,
        private val response: String = "{\"ok\":true,\"data\":{\"photo_id\":\"${"f".repeat(32)}\",\"status\":\"pending\"}}",
    ) : HttpURLConnection(URL("https://example.test/nynu/v2/mimi/photos")) {
        val output = ByteArrayOutputStream()
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = status
        override fun getInputStream() = ByteArrayInputStream(response.toByteArray())
        override fun getErrorStream(): ByteArrayInputStream? =
            if (status >= 400) ByteArrayInputStream(response.toByteArray()) else null
        override fun getOutputStream(): OutputStream = output
    }

    private fun queued(areaMode: String, area: MimiUploadArea?, capture: MimiUploadCapture = MimiUploadCapture(captured, gps)): MimiQueuedUpload {
        val draft = MimiUploadPhotoDraft("data:image/jpeg;base64,YWJj", capture)
        return mimiUploadQueuedUploads(
            drafts = listOf(draft), catIds = setOf("mimi"), catNames = mapOf("mimi" to "咪咪"),
            unknownCats = false, batchArea = area,
            positionConsent = mimiUploadIncludeExactLocation(areaMode, capture.gps != null),
            origin = "https://example.test/nynu", batchId = "synthetic-batch",
            newKey = { "photo-key-000000000001" },
        ).single()
    }

    private fun sentSighting(item: MimiQueuedUpload): JSONObject {
        val connection = RecordingConnection()
        val outcome = MimiUploadV2Adapter.sendOnce(
            item.origin, "bind-" + "a".repeat(64), item, jpeg(), emptyMap(),
        ) { _, _ -> connection }
        assertTrue(outcome is MimiUploadOutcome.Accepted)
        return JSONObject(connection.output.toString("UTF-8")).getJSONObject("sighting")
    }

    @Test fun manualAndUnsetAreaNeverSendExactLocationInFinalV2Request() {
        assertTrue(mimiUploadIncludeExactLocation("auto", true))
        assertFalse(mimiUploadIncludeExactLocation("auto", false))
        for (mode in listOf("manual", "none", "", "AUTO")) {
            assertFalse(mimiUploadIncludeExactLocation(mode, true))
            assertFalse(mimiUploadIncludeExactLocation(mode, false))
        }

        // 手动选区与“不填写”都必须保留拍摄时间与区域，但不能携带坐标、精度、来源或同意标记。
        for (area in listOf(MimiUploadArea.West, null)) {
            val sighting = sentSighting(queued("manual", area))
            if (area == null) assertTrue(sighting.isNull("batch_area"))
            else assertEquals(area.code, sighting.getString("batch_area"))
            assertEquals(captured, sighting.getString("captured_at"))
            for (key in listOf("latitude", "longitude", "accuracy_m", "location_source", "location_consent")) {
                assertFalse("manual-area request leaked $key", sighting.has(key))
            }
        }

        // 自动模式保持原行为：有坐标且有自动区域时附带完整精确位置信息。
        val auto = sentSighting(queued("auto", MimiUploadArea.East))
        assertEquals("east", auto.getString("batch_area"))
        assertEquals(captured, auto.getString("captured_at"))
        assertEquals(32.12345, auto.getDouble("latitude"), 1e-9)
        assertEquals(118.12345, auto.getDouble("longitude"), 1e-9)
        assertEquals(12.5, auto.getDouble("accuracy_m"), 1e-9)
        assertEquals("exif", auto.getString("location_source"))
        assertTrue(auto.getBoolean("location_consent"))

        // 无 GPS 的照片即使自动模式也不携带坐标标记。
        val noGps = sentSighting(queued("auto", MimiUploadArea.East, MimiUploadCapture(captured, null)))
        assertEquals("east", noGps.getString("batch_area"))
        assertEquals(captured, noGps.getString("captured_at"))
        for (key in listOf("latitude", "longitude", "accuracy_m", "location_source", "location_consent")) {
            assertFalse("no-GPS request leaked $key", noGps.has(key))
        }

        // 手动模式即使照片被批定位覆盖为 Manual 来源、甚至没有 EXIF 时间，也不发送坐标/来源。
        val overridden = mimiUploadCaptureWithBatchSettings(
            MimiUploadCapture(null, null), null, MimiUploadGps.read(32.975, 112.483, 7.5)!!,
        )
        val manualOverride = sentSighting(queued("manual", null, overridden))
        assertTrue(manualOverride.isNull("batch_area"))
        assertFalse(manualOverride.has("captured_at"))
        for (key in listOf("latitude", "longitude", "accuracy_m", "location_source", "location_consent")) {
            assertFalse("manual override leaked $key", manualOverride.has(key))
        }
    }

    @Test fun missingExifFieldsStayNullAndNeverThrow() {
        assertNull(mimiParseExifLocalDateTime(""))
        assertNull(mimiParseExifLocalDateTime("not-a-date"))
        assertNull(mimiUploadCapturedAt(null, null))
        assertNull(mimiUploadCapturedAt("", "+08:00"))
        assertNull(mimiUploadCapturedAt("2026:12:25 16:00:45", null))
        assertNull(mimiUploadCapturedAt("2026:12:25 16:00:45", "   "))
        assertNull(mimiUploadCapturedAt("2026:12:25 25:00:00", "+08:00"))
        assertNull(mimiUploadDerivedOffset(null, null, null))
        assertNull(mimiUploadDerivedOffset("2026:12:25 16:00:45", null, null))
        assertNull(mimiUploadDerivedOffset("2026:12:25 16:00:45", "bad-date", "08:00:00"))
        assertNull(mimiUploadParseGpsDegrees(null))
        assertNull(mimiUploadParseGpsDegrees(""))
        assertNull(mimiUploadParseGpsDegrees("32/1,61/1,0/1"))
        assertNull(mimiUploadParseRational(null))
        assertNull(mimiUploadParseRational(""))
        assertNull(mimiUploadGpsFromExifText(null, null, null, null))
        assertNull(mimiUploadGpsFromExifText("bad", "N", "112.4", "E"))
        assertNull(mimiExifGpsHpError(ByteArray(0)))
        assertNull(mimiExifGpsHpError(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))

        val empty = MimiUploadCapture()
        assertNull(empty.capturedAt)
        assertNull(empty.gps)
        assertEquals(MimiUploadLocationSource.Exif, empty.locationSource)
        val sighting = mimiUploadSighting(null, MimiUploadAreaChoice(), empty, positionConsent = true)
        assertTrue(sighting.isNull("batch_area"))
        assertFalse(sighting.has("captured_at"))
        for (key in listOf("latitude", "longitude", "accuracy_m", "location_source", "location_consent")) {
            assertFalse(sighting.has(key))
        }
        assertNull(mimiUploadSuggestArea(null))
    }

    @Test fun abnormalTimezonesAreRejectedOrBounded() {
        assertNull(mimiUploadCapturedAt("2026:12:25 16:00:45", "-00:00"))
        assertNull(mimiUploadCapturedAt("2026:12:25 16:00:45", "+24:00"))
        assertNull(mimiUploadCapturedAt("2026:12:25 16:00:45", "+08:60"))
        assertNull(mimiUploadCapturedAt("2026:12:25 16:00:45", "UTC+8"))
        assertNull(mimiUploadCapturedAt("2026:12:25 16:00:45", "+8:00"))
        assertNull(mimiUploadCapturedAt("2026:12:25 16:00:45", "+23:59"))
        assertEquals("2026-12-25T16:00:45+05:45", mimiUploadCapturedAt("2026:12:25 16:00:45", "+05:45"))

        assertEquals("+05:45", mimiUploadDeviceOffset(LocalDateTime.of(2026, 12, 25, 16, 0), ZoneId.of("Asia/Kathmandu")))
        assertEquals("-03:30", mimiUploadDeviceOffset(LocalDateTime.of(2026, 12, 25, 12, 0), ZoneId.of("America/St_Johns")))

        // GPS 差值推导：超出 -12/+14 小时、非 15 分钟可取整或跨日错误都拒绝；边界值可接受。
        assertNull(mimiUploadDerivedOffset("2026:12:25 23:00:00", "2026:12:25", "08:00:00"))
        assertEquals("+14:00", mimiUploadDerivedOffset("2026:12:25 14:00:00", "2026:12:25", "00:00:00"))
        assertEquals("-12:00", mimiUploadDerivedOffset("2026:12:25 00:00:00", "2026:12:25", "12:00:00"))
        assertNull(mimiUploadDerivedOffset("2026:12:25 16:00:45", "2026:12:25", "08:07:00"))
        assertNull(mimiUploadDerivedOffset("2026:12:25 16:00:45", "2026:12:24", "08:00:00"))
    }

    @Test fun batchPaginationKeepsWholeBatchesAndOrdersNewestFirst() {
        assertTrue(mimiUploadBatchesForDisplay(emptyList()).isEmpty())

        fun row(id: String, batchId: String, index: Int, size: Int, created: Long) = MimiQueuedUpload(
            id = id, catId = "mimi", catName = "咪咪", marks = emptyList(), unknownCats = false,
            sighting = JSONObject(), createdAt = created, origin = "https://example.test/nynu",
            batchId = batchId, batchIndex = index, batchSize = size,
        )

        val items = ArrayList<MimiQueuedUpload>()
        for (batch in 0..4) {
            repeat(9) { index ->
                items.add(row("batch$batch-row$index", "batch-$batch", index + 1, 9, 100L + batch * 100))
            }
        }
        val defaultShown = mimiUploadBatchesForDisplay(items)
        assertEquals(listOf("batch-4", "batch-3", "batch-2", "batch-1"), defaultShown.map { it.first().batchId })
        assertEquals(listOf(9, 9, 9, 9), defaultShown.map { it.size })
        assertEquals(36, defaultShown.flatten().size)
        assertTrue(defaultShown.all { batch -> batch.map { it.batchId }.distinct().size == 1 })
        assertTrue(defaultShown.all { batch -> batch.indices.all { batch[it].batchIndex == it + 1 } })

        // 达到目标张数前不会截断某批：9 + 9 < 20，再加完整 9 张批次。
        val target20 = mimiUploadBatchesForDisplay(items, target = 20)
        assertEquals(listOf("batch-4", "batch-3", "batch-2"), target20.map { it.first().batchId })
        assertEquals(listOf(9, 9, 9), target20.map { it.size })

        // 同一时间创建时按批次键倒序；空白 batchId 以条目 id 作为独立批次键。
        val ties = listOf(
            row("tie-a", "batch-a", 1, 1, 500),
            row("tie-b", "batch-b", 1, 1, 500),
            row("single-1", "", 1, 1, 100),
            row("single-2", "", 1, 1, 100),
        )
        val ordered = mimiUploadBatchesForDisplay(ties, target = 100)
        assertEquals(listOf("batch-b", "batch-a", "single-2", "single-1"), ordered.map { it.first().batchId.ifBlank { it.first().id } })
    }

    @Test fun unknownCapabilityProbeRetriesOnlyThreeTimesAt30_60_120Seconds() {
        assertEquals(3, MIMI_UPLOAD_PROBE_MAX_RETRIES)
        assertEquals(30_000L, MIMI_UPLOAD_PROBE_RETRY_BASE_MS)
        assertEquals(
            listOf(30_000L, 60_000L, 120_000L, null),
            (1..4).map { attempt -> mimiUploadProbeRetryDelayMs(attempt) },
        )
        assertNull(mimiUploadProbeRetryDelayMs(0))
        assertNull(mimiUploadProbeRetryDelayMs(-1))

        assertEquals(MimiUploadCapability.Unknown, mimiUploadProbeCapability(null))
        assertEquals(MimiUploadCapability.Unknown, mimiUploadProbeCapability(MimiNativeReply.Failure("network", "timeout")))
        for (status in listOf(408, 425, 429, 500, 502, 503, 504)) {
            assertEquals(
                "HTTP $status must stay temporarily Unknown",
                MimiUploadCapability.Unknown,
                mimiUploadProbeCapability(MimiNativeReply.Failure("x", "x", status)),
            )
        }
        for (status in listOf(400, 401, 403, 404, 409, 413, 422)) {
            assertEquals(
                "HTTP $status must explicitly mark Unsupported",
                MimiUploadCapability.Unsupported,
                mimiUploadProbeCapability(MimiNativeReply.Failure("x", "x", status)),
            )
        }
        assertEquals(
            MimiUploadCapability.Supported,
            mimiUploadProbeCapability(MimiNativeReply.Json(JSONObject().put("photo_upload_idempotency", true))),
        )
        assertEquals(
            MimiUploadCapability.Unsupported,
            mimiUploadProbeCapability(MimiNativeReply.Json(JSONObject().put("photo_upload_idempotency", false))),
        )
        assertEquals(MimiUploadCapability.Unsupported, mimiUploadProbeCapability(MimiNativeReply.Json(JSONObject())))
    }

    @Test fun uploadOutcomeKeepsUncertainSuccessRetryableAndHonoursRetryAfter() {
        val id = "a".repeat(32)
        val now = 10_000L
        assertEquals(
            MimiUploadOutcome.Accepted(MimiUploadReceipt(id, "pending")),
            mimiUploadOutcome(202, "{\"ok\":true,\"data\":{\"photo_id\":\"$id\",\"status\":\"pending\"}}", null, now),
        )
        val malformed = mimiUploadOutcome(202, "{\"ok\":true,\"data\":{}}", null, now) as MimiUploadOutcome.Retry
        assertEquals(MimiUploadIssue.Unconfirmed, malformed.issue)
        assertTrue(malformed.uncertain)

        val limited = mimiUploadOutcome(429, "{\"error\":{\"code\":\"rate_limited\"}}", "30", now) as MimiUploadOutcome.Retry
        assertEquals(MimiUploadIssue.RateLimited, limited.issue)
        assertEquals(40_000L, limited.retryAt)
        assertFalse(limited.uncertain)
        assertNull(mimiUploadRetryAfter("bad-retry-after", now))
        assertEquals(20_000L, mimiUploadBackoff(1))
        assertEquals(40_000L, mimiUploadBackoff(2))
    }
}
