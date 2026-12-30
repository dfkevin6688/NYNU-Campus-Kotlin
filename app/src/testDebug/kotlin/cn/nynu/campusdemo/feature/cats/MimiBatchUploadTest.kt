package cn.nynu.campusdemo.feature.cats

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MIMI_BATCH_MAX_ATTEMPTS
import cn.nynu.campusdemo.feature.cats.MimiNativeHttp
import cn.nynu.campusdemo.feature.cats.MimiNativeOperation
import cn.nynu.campusdemo.feature.cats.MimiNativeProtocol
import cn.nynu.campusdemo.feature.cats.MimiQueuedUpload
import cn.nynu.campusdemo.feature.cats.MimiUploadArea
import cn.nynu.campusdemo.feature.cats.MimiUploadAreaChoice
import cn.nynu.campusdemo.feature.cats.MimiUploadAreaEvidence
import cn.nynu.campusdemo.feature.cats.MimiUploadCapture
import cn.nynu.campusdemo.feature.cats.MimiUploadGps
import cn.nynu.campusdemo.feature.cats.MimiUploadIssue
import cn.nynu.campusdemo.feature.cats.MimiUploadLocationSource
import cn.nynu.campusdemo.feature.cats.MimiUploadOutcome
import cn.nynu.campusdemo.feature.cats.MimiUploadPhotoDraft
import cn.nynu.campusdemo.feature.cats.MimiUploadQueuePlan
import cn.nynu.campusdemo.feature.cats.MimiUploadReceipt
import cn.nynu.campusdemo.feature.cats.MimiUploadStatus
import cn.nynu.campusdemo.feature.cats.MimiUploadV2Adapter
import cn.nynu.campusdemo.feature.cats.mimiUploadCapturedAt
import cn.nynu.campusdemo.feature.cats.mimiParseExifLocalDateTime
import cn.nynu.campusdemo.feature.cats.mimiUploadDerivedOffset
import cn.nynu.campusdemo.feature.cats.mimiUploadDeviceOffset
import cn.nynu.campusdemo.feature.cats.mimiUploadParseGpsDegrees
import cn.nynu.campusdemo.feature.cats.mimiUploadGpsFromExifText
import cn.nynu.campusdemo.feature.cats.mimiUploadParseRational
import cn.nynu.campusdemo.feature.cats.mimiExifGpsHpError
import cn.nynu.campusdemo.feature.cats.mimiUploadSighting
import cn.nynu.campusdemo.feature.cats.mimiUploadManualCapturedAt
import cn.nynu.campusdemo.feature.cats.mimiUploadCaptureWithBatchSettings
import cn.nynu.campusdemo.feature.cats.mimiUploadSuggestArea
import cn.nynu.campusdemo.feature.cats.mimiUploadAreaAdvice
import cn.nynu.campusdemo.feature.cats.mimiApprovedUploadArea
import cn.nynu.campusdemo.feature.cats.mimiUploadBatchAdvice
import cn.nynu.campusdemo.feature.cats.mimiUploadQueuedUploads
import cn.nynu.campusdemo.feature.cats.mimiUploadKeyValid
import cn.nynu.campusdemo.feature.cats.mimiUploadNewKey
import cn.nynu.campusdemo.feature.cats.mimiUploadBackoff
import cn.nynu.campusdemo.feature.cats.mimiUploadQueueKey
import cn.nynu.campusdemo.feature.cats.mimiUploadQueueEnabled
import cn.nynu.campusdemo.feature.cats.mimiUploadQueueOrigin
import cn.nynu.campusdemo.feature.cats.mimiUploadDeviceSupportsIdempotency
import cn.nynu.campusdemo.feature.cats.mimiUploadOutcome
import cn.nynu.campusdemo.feature.cats.mimiUploadRetryAfter
import cn.nynu.campusdemo.feature.cats.mimiUploadIncludeExactLocation
import cn.nynu.campusdemo.feature.cats.mimiUploadPlanQueueInsert
import cn.nynu.campusdemo.feature.cats.mimiUploadBatchesForDisplay

class MimiBatchUploadTest {
    private val gps = MimiUploadGps.read(32.12345, 118.12345, 12.5)!!

    private fun jpeg(size: Int = 300): ByteArray {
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

    private fun tiffWithHpError(valueNumerator: Long, valueDenominator: Long, little: Boolean = true): ByteArray {
        fun put16(buf: ByteArrayOutputStream, v: Int) {
            if (little) { buf.write(v and 0xFF); buf.write((v shr 8) and 0xFF) }
            else { buf.write((v shr 8) and 0xFF); buf.write(v and 0xFF) }
        }
        fun put32(buf: ByteArrayOutputStream, v: Long) {
            if (little) { for (i in 0 until 4) buf.write(((v shr (8 * i)) and 0xFF).toInt()) }
            else { for (i in 3 downTo 0) buf.write(((v shr (8 * i)) and 0xFF).toInt()) }
        }
        val tiff = ByteArrayOutputStream()
        tiff.write(if (little) byteArrayOf('I'.code.toByte(), 'I'.code.toByte()) else byteArrayOf('M'.code.toByte(), 'M'.code.toByte()))
        put16(tiff, 42)
        put32(tiff, 8) // IFD0 at offset 8
        // IFD0: 1 entry, GPS IFD pointer at offset 26
        put16(tiff, 1)
        put16(tiff, 0x8825); put16(tiff, 4); put32(tiff, 1); put32(tiff, 26)
        put32(tiff, 0)
        // GPS IFD at 26: 1 entry, rational at offset 44
        put16(tiff, 1)
        put16(tiff, 0x001F); put16(tiff, 5); put32(tiff, 1); put32(tiff, 44)
        put32(tiff, 0)
        // rational at 44
        put32(tiff, valueNumerator); put32(tiff, valueDenominator)
        val payload = tiff.toByteArray()
        val app1 = ByteArrayOutputStream()
        app1.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte()))
        val length = payload.size + 8
        app1.write((length shr 8) and 0xFF); app1.write(length and 0xFF)
        app1.write(byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0))
        app1.write(payload)
        val jpeg = ByteArrayOutputStream()
        jpeg.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        jpeg.write(app1.toByteArray())
        jpeg.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return jpeg.toByteArray()
    }

    @Test fun captureTimeRequiresOriginalTimeAndOwnOffset() {
        assertEquals("2026-12-23T19:20:00+08:00", mimiUploadCapturedAt("2026:12:23 19:20:00", "+08:00"))
        assertEquals("2026-12-23T11:20:00Z", mimiUploadCapturedAt("2026:12:23 11:20:00", "+00:00"))
        assertNull(mimiUploadCapturedAt("2026:12:23 19:20:00", null))
        assertNull(mimiUploadCapturedAt("2026:12:23 19:20:00", ""))
        assertNull(mimiUploadCapturedAt("2026:12:23 19:20:00", "-00:00"))
        assertNull(mimiUploadCapturedAt(null, "+08:00"))
        assertNull(mimiUploadCapturedAt("2026-12-23 19:20:00", "+08:00"))
    }

    @Test fun multiVendorExifTimeAndGpsVariantsAreAccepted() {
        // 单位数月/日/时 + 不同厂商 GPS 文本格式
        assertNotNull(mimiParseExifLocalDateTime("2026:1:5 9:05:00"))
        assertEquals("2026-01-05T09:05:00+08:00", mimiUploadCapturedAt("2026:1:5 9:05:00", "+08:00"))
        assertEquals("+08:00", mimiUploadDerivedOffset("2026:1:5 9:05:00", "2026:1:5", "1:05:00"))
        // GPS 日期缺失时按当天时间差回绕
        assertEquals("+08:00", mimiUploadDerivedOffset("2026:12:25 16:00:00", null, "8:0:0"))
        // 设备时区兜底（DST 无关的固定偏移）
        assertEquals("+08:00", mimiUploadDeviceOffset(java.time.LocalDateTime.of(2026, 12, 25, 16, 0), java.time.ZoneId.of("Asia/Shanghai")))
        assertEquals("-04:00", mimiUploadDeviceOffset(java.time.LocalDateTime.of(2026, 7, 1, 12, 0), java.time.ZoneId.of("America/New_York")))
        // 厂商 GPS 属性文本：有理数度分秒 / 逗号分隔 / 十进制度
        assertEquals(32.97554016, mimiUploadParseGpsDegrees("32/1,58/1,31.94458/1")!!, 1e-7)
        assertEquals(112.47514343, mimiUploadParseGpsDegrees("112,28,30.516357")!!, 1e-7)
        assertEquals(32.97554, mimiUploadParseGpsDegrees("32.97554")!!, 1e-7)
        val parsed = mimiUploadGpsFromExifText("32/1,58/1,31.94458/1", "N", "112/1,28/1,30.516357/1", "E")
        assertNotNull(parsed)
        assertEquals(32.97554, parsed!!.latitude, 1e-5)
        assertEquals(112.47514, parsed.longitude, 1e-5)
        assertEquals(-33.86, mimiUploadGpsFromExifText("33/1,51/1,36/1", "S", "151/1,12/1,36/1", "W")!!.latitude, 1e-6)
        assertEquals(5.5, mimiUploadParseRational("11/2")!!, 1e-9)
        assertNull(mimiUploadParseRational("0/0"))
    }

    @Test fun missingExifOffsetIsDerivedFromGpsUtcTimestamp() {
        assertEquals("+08:00", mimiUploadDerivedOffset("2026:12:25 16:00:45", "2026:12:25", "08:00:45"))
        assertEquals("-05:00", mimiUploadDerivedOffset("2026:12:25 11:00:00", "2026:12:25", "16:00:00"))
        assertEquals("+00:00", mimiUploadDerivedOffset("2026:12:25 08:00:00", "2026:12:25", "08:00:00"))
        assertEquals("+08:00", mimiUploadDerivedOffset("2026:12:25 16:00:00", null, "08:00:00"))
        assertNull(mimiUploadDerivedOffset("2026:12:25 16:00:00", "2026:12:25", null))
        assertNull(mimiUploadDerivedOffset("bad time", "2026:12:25", "08:00:00"))
        assertNull(mimiUploadDerivedOffset("2026:12:25 23:00:00", "2026:12:25", "08:00:00"))
        val offset = mimiUploadDerivedOffset("2026:12:25 16:00:45", "2026:12:25", "08:00:45")
        assertEquals("2026-12-25T16:00:45+08:00", mimiUploadCapturedAt("2026:12:25 16:00:45", offset))
    }

    @Test fun gpsValidationRejectsNonFiniteAndOutOfRangeValues() {
        assertNotNull(MimiUploadGps.read(-90.0, 180.0, null))
        assertNull(MimiUploadGps.read(90.1, 0.0, 5.0))
        assertNull(MimiUploadGps.read(0.0, -180.1, 5.0))
        assertNull(MimiUploadGps.read(Double.NaN, 0.0, 5.0))
        assertNull(MimiUploadGps.read(0.0, Double.POSITIVE_INFINITY, 5.0))
        assertNull(MimiUploadGps.read(32.0, 112.0, 0.0)!!.accuracyMeters)
        assertNull(MimiUploadGps.read(32.0, 112.0, -2.0)!!.accuracyMeters)
        assertNull(MimiUploadGps.read(32.0, 112.0, Double.NaN)!!.accuracyMeters)
        assertEquals(12.5, MimiUploadGps.read(32.0, 112.0, 12.5)!!.accuracyMeters)
    }

    @Test fun exifHpErrorIsParsedForBothByteOrdersAndBadDenominatorsAreIgnored() {
        assertEquals(12.5, mimiExifGpsHpError(tiffWithHpError(25, 2, little = true))!!, 1e-9)
        assertEquals(8.0, mimiExifGpsHpError(tiffWithHpError(8, 1, little = false))!!, 1e-9)
        assertNull(mimiExifGpsHpError(tiffWithHpError(1, 0, little = true)))
        assertNull(mimiExifGpsHpError(byteArrayOf(1, 2, 3, 4)))
    }

    @Test fun sightingKeepsEachPhotoCaptureSeparateAndBatchAreaDefaultsNull() {
        val first = MimiUploadCapture("2026-12-23T19:20:00+08:00", gps)
        val second = MimiUploadCapture(null, null)
        val firstSighting = mimiUploadSighting(null, MimiUploadAreaChoice(), first, positionConsent = true)
        val secondSighting = mimiUploadSighting(null, MimiUploadAreaChoice(), second, positionConsent = true)
        assertTrue(firstSighting.isNull("batch_area"))
        assertFalse(firstSighting.has("area"))
        assertEquals("2026-12-23T19:20:00+08:00", firstSighting.getString("captured_at"))
        assertEquals(32.12345, firstSighting.getDouble("latitude"), 1e-9)
        assertEquals(118.12345, firstSighting.getDouble("longitude"), 1e-9)
        assertEquals(12.5, firstSighting.getDouble("accuracy_m"), 1e-9)
        assertEquals("exif", firstSighting.getString("location_source"))
        assertTrue(firstSighting.getBoolean("location_consent"))
        assertTrue(secondSighting.isNull("batch_area"))
        assertFalse(secondSighting.has("captured_at"))
        assertFalse(secondSighting.has("latitude"))
        assertFalse(secondSighting.has("longitude"))
        assertFalse(secondSighting.has("accuracy_m"))
        assertFalse(secondSighting.has("location_source"))
        assertFalse(secondSighting.has("location_consent"))
    }

    @Test fun perPhotoAreaCanInheritOverrideOrExplicitlyClearTheBatchArea() {
        val capture = MimiUploadCapture()
        val inherit = mimiUploadSighting(MimiUploadArea.East, MimiUploadAreaChoice(), capture, false)
        assertEquals("east", inherit.getString("batch_area"))
        assertFalse(inherit.has("area"))

        val override = mimiUploadSighting(
            MimiUploadArea.East, MimiUploadAreaChoice(true, MimiUploadArea.West), capture, false,
        )
        assertEquals("east", override.getString("batch_area"))
        assertEquals("west", override.getString("area"))

        val clear = mimiUploadSighting(
            MimiUploadArea.East, MimiUploadAreaChoice(overridesBatch = true, area = null), capture, false,
        )
        assertEquals("east", clear.getString("batch_area"))
        assertTrue(clear.has("area"))
        assertTrue(clear.isNull("area"))
        assertEquals("central", MimiUploadArea.Central.code)
    }

    @Test fun locationConsentOnlyAffectsThatPhotosCoordinatesNotItsTime() {
        val capture = MimiUploadCapture("2026-12-23T19:20:00+08:00", gps)
        val refused = mimiUploadSighting(null, MimiUploadAreaChoice(), capture, positionConsent = false)
        assertEquals("2026-12-23T19:20:00+08:00", refused.getString("captured_at"))
        assertFalse(refused.has("latitude"))
        assertFalse(refused.has("longitude"))
        assertFalse(refused.has("accuracy_m"))
        assertFalse(refused.has("location_consent"))
    }

    @Test fun explicitBatchCaptureOverridesEachPhotoAndUsesManualLocationSource() {
        val originalGps = MimiUploadGps.read(32.974, 112.481, 9.0)!!
        val deviceGps = MimiUploadGps.read(32.975, 112.483, 7.5)!!
        val original = MimiUploadCapture("2026-12-23T19:20:00+08:00", originalGps)
        val manualTime = mimiUploadManualCapturedAt(
            LocalDateTime.of(2026, 12, 24, 9, 41), ZoneId.of("Asia/Shanghai"),
        )
        assertEquals("2026-12-24T09:41:00+08:00", manualTime)

        val shared = mimiUploadCaptureWithBatchSettings(original, manualTime, deviceGps)
        assertEquals(manualTime, shared.capturedAt)
        assertEquals(deviceGps, shared.gps)
        assertEquals(MimiUploadLocationSource.Manual, shared.locationSource)
        val sharedSighting = mimiUploadSighting(null, MimiUploadAreaChoice(), shared, positionConsent = true)
        assertEquals("manual", sharedSighting.getString("location_source"))
        assertEquals(7.5, sharedSighting.getDouble("accuracy_m"), 1e-9)
        val skippedLocation = mimiUploadSighting(null, MimiUploadAreaChoice(), shared, positionConsent = false)
        assertEquals(manualTime, skippedLocation.getString("captured_at"))
        assertFalse(skippedLocation.has("latitude"))
        assertFalse(skippedLocation.has("accuracy_m"))
        assertFalse(skippedLocation.has("location_source"))

        val originalValues = mimiUploadCaptureWithBatchSettings(original, null, null)
        assertEquals(original, originalValues)
        val timeOnly = mimiUploadCaptureWithBatchSettings(original, manualTime, null)
        assertEquals(manualTime, timeOnly.capturedAt)
        assertEquals(originalGps, timeOnly.gps)
        assertEquals(MimiUploadLocationSource.Exif, timeOnly.locationSource)
    }

    @Test fun clearCampusFixDoesNotProduceAutomaticDistrictSuggestion() {
        val clearCampusFix = MimiUploadGps.read(32.975, 112.483, 7.5)!!
        assertEquals(MimiUploadArea.Central, mimiUploadSuggestArea(clearCampusFix))
        assertNull(mimiUploadSuggestArea(MimiUploadGps.read(32.975, 112.483, 80.0)))
    }

    @Test fun classifierUnknownLeavesAreaForManualSelection() {
        val results = mimiUploadAreaAdvice(listOf<MimiUploadArea?>(null, MimiUploadArea.East, null))
        assertNull(results.suggested)
        assertTrue(results.needsReview)
        assertEquals(listOf(0, 2), results.exceptions)
        assertNull(mimiUploadSuggestArea(gps))
        assertNull(mimiApprovedUploadArea(gps))
        val known = mimiUploadAreaAdvice(listOf(MimiUploadArea.West, MimiUploadArea.West))
        assertEquals(MimiUploadArea.West, known.suggested)
        assertFalse(known.needsReview)
        assertTrue(known.exceptions.isEmpty())
        val mixed = mimiUploadAreaAdvice(listOf(MimiUploadArea.East, MimiUploadArea.West, MimiUploadArea.East))
        assertNull(mixed.suggested)
        assertEquals(listOf(1), mixed.exceptions)
        assertEquals(listOf(MimiUploadArea.West), listOf(mimiUploadSuggestArea(gps) { MimiUploadArea.West }))
        val certainAdvice = mimiUploadBatchAdvice(listOf(
            MimiUploadAreaEvidence(gps, MimiUploadArea.East), MimiUploadAreaEvidence(null, null),
        ))
        assertEquals(MimiUploadArea.East, certainAdvice.suggested)
        assertFalse(certainAdvice.needsReview)
        val unknownAdvice = mimiUploadBatchAdvice(listOf(
            MimiUploadAreaEvidence(gps, mimiUploadSuggestArea(gps)), MimiUploadAreaEvidence(gps, MimiUploadArea.West),
        ))
        assertNull(unknownAdvice.suggested)
        assertTrue(unknownAdvice.needsReview)
    }

    @Test fun queuedItemsKeepPerPhotoCatsCaptureAreaAndIndependentKeys() {
        val firstGps = MimiUploadGps.read(32.12345, 118.12345, 12.5)!!
        val drafts = listOf(
            MimiUploadPhotoDraft(
                imageData = "data:image/jpeg;base64,YWJj",
                capture = MimiUploadCapture("2026-12-23T19:20:00+08:00", firstGps),
                cats = setOf("huahua", "mimi"),
                area = MimiUploadAreaChoice(true, MimiUploadArea.West),
            ),
            MimiUploadPhotoDraft(
                imageData = "data:image/jpeg;base64,ZGVm",
                capture = MimiUploadCapture(null, null),
                cats = setOf("doudou"),
                area = MimiUploadAreaChoice(),
            ),
        )
        var counter = 0
        val items = mimiUploadQueuedUploads(
            drafts, setOf("mimi"), mapOf("mimi" to "咪咪", "huahua" to "花花", "doudou" to "豆豆"),
            unknownCats = true, batchArea = MimiUploadArea.East, positionConsent = true,
            origin = "https://example.test/nynu", batchId = "batch-1", now = 4_000L,
            newKey = { "photo-key-${(++counter).toString().padStart(12, '0')}" },
        )
        assertEquals(2, items.size)
        val first = items[0]
        assertEquals("huahua", first.catId)
        assertEquals(listOf("mimi"), first.marks)
        assertEquals("花花", first.catName)
        assertEquals("east", first.sighting!!.getString("batch_area"))
        assertEquals("west", first.sighting!!.getString("area"))
        assertEquals("2026-12-23T19:20:00+08:00", first.sighting!!.getString("captured_at"))
        assertEquals(12.5, first.sighting!!.getDouble("accuracy_m"), 1e-9)
        assertEquals(1, first.batchIndex)
        assertEquals(2, first.batchSize)
        assertEquals("batch-1", first.batchId)
        assertEquals(4_000L, first.createdAt)
        assertTrue(first.unknownCats)
        val second = items[1]
        assertEquals("doudou", second.catId)
        assertTrue(second.marks.isEmpty())
        assertEquals("east", second.sighting!!.getString("batch_area"))
        assertFalse(second.sighting!!.has("area"))
        assertFalse(second.sighting!!.has("captured_at"))
        assertFalse(second.sighting!!.has("latitude"))
        assertFalse(second.sighting!!.has("accuracy_m"))
        assertEquals(2, second.batchIndex)
        assertEquals(2, second.batchSize)
        assertNotEquals(first.id, second.id)
        assertTrue(items.all { mimiUploadKeyValid(it.id) })
        // Retry keeps the exact same per-photo idempotency key.
        val retried = first.begin(5_000L).finish(
            MimiUploadOutcome.Retry(MimiUploadIssue.Network, uncertain = true), 5_000L,
        ).retry(6_000L)
        assertEquals(first.id, retried.id)
    }

    @Test fun deviceCapabilityProbeUsesTheExistingStagedV2DeviceRequest() {
        val binding = "bind-" + "c".repeat(64)
        val request = requireNotNull(
            MimiNativeHttp.prepare(MimiNativeOperation.Device, binding, JSONObject(), MimiNativeProtocol.StagedV2),
        )
        assertEquals(MimiNativeOperation.Device, request.operation)
        assertEquals(MimiNativeProtocol.StagedV2, request.protocol)
        assertEquals("/v2/mimi/device", request.path)
        assertEquals(binding, JSONObject(request.body.toString(Charsets.UTF_8)).getString("token"))
    }

    @Test fun idempotencyKeysAreIndependentValidAndStableInTheItem() {
        val keys = (1..9).map { mimiUploadNewKey() }
        assertEquals(9, keys.distinct().size)
        assertTrue(keys.all { mimiUploadKeyValid(it) })
        assertFalse(mimiUploadKeyValid("short"))
        assertFalse(mimiUploadKeyValid("bad key with spaces!!!!"))
        val item = MimiQueuedUpload(keys[0], "mimi", "咪咪", emptyList(), false, JSONObject(), origin = "https://a.test/nynu")
        assertEquals(keys[0], item.begin(100).id)
        assertTrue(mimiUploadBackoff(1) < mimiUploadBackoff(2))
    }

    @Test fun queueIdentityIsolatesAccountScopeSessionAndOrigin() {
        val base = mimiUploadQueueKey("user-a", "scope", "epoch-1", "https://a.test/nynu")
        assertEquals(base, mimiUploadQueueKey("user-a", "scope", "epoch-1", "https://a.test/nynu"))
        assertNotEquals(base, mimiUploadQueueKey("user-b", "scope", "epoch-1", "https://a.test/nynu"))
        assertNotEquals(base, mimiUploadQueueKey("user-a", "guest_scope", "epoch-1", "https://a.test/nynu"))
        assertNotEquals(base, mimiUploadQueueKey("user-a", "scope", "epoch-2", "https://a.test/nynu"))
        assertNotEquals(base, mimiUploadQueueKey("user-a", "scope", "epoch-1", "https://b.test/nynu"))
        assertTrue(Regex("[a-f0-9]{32}").matches(base))
    }

    @Test fun queueFactoryGateRequiresAccountScopeEpochAndSameV2Origin() {
        val origin = "https://www.example.test/nynu"
        assertTrue(mimiUploadQueueEnabled("user-a", "scope", "epoch-1", origin, origin))
        assertFalse(mimiUploadQueueEnabled("", "scope", "epoch-1", origin, origin))
        assertFalse(mimiUploadQueueEnabled("user-a", "other", "epoch-1", origin, origin))
        assertFalse(mimiUploadQueueEnabled("user-a", "scope", "", origin, origin))
        assertFalse(mimiUploadQueueEnabled("user-a", "scope", "epoch-1", origin, ""))
        assertFalse(mimiUploadQueueEnabled("user-a", "scope", "epoch-1", origin, "https://other.test/nynu"))
        assertFalse(mimiUploadQueueEnabled("user-a", "scope", "epoch-1", "http://www.example.test/nynu", "http://www.example.test/nynu"))
        assertEquals("https://www.example.test/nynu", mimiUploadQueueOrigin(origin, origin))
        assertNull(mimiUploadQueueOrigin(origin, ""))
    }

    @Test fun onlyStrictDeviceCapabilityTrueEnablesBatchRetry() {
        assertTrue(mimiUploadDeviceSupportsIdempotency(JSONObject("{\"photo_upload_idempotency\":true}")))
        assertFalse(mimiUploadDeviceSupportsIdempotency(JSONObject("{\"photo_upload_idempotency\":false}")))
        assertFalse(mimiUploadDeviceSupportsIdempotency(JSONObject("{\"photo_upload_idempotency\":\"true\"}")))
        assertFalse(mimiUploadDeviceSupportsIdempotency(JSONObject("{\"photo_upload_idempotency\":1}")))
        assertFalse(mimiUploadDeviceSupportsIdempotency(JSONObject("{}")))
        assertFalse(mimiUploadDeviceSupportsIdempotency(null))
    }

    @Test fun responseCodesMapToAcceptedRetryAndTerminalOutcomes() {
        val id = "a".repeat(32)
        val accepted = mimiUploadOutcome(202, "{\"ok\":true,\"data\":{\"photo_id\":\"$id\",\"status\":\"pending\"}}", null, 1000)
        assertEquals(MimiUploadOutcome.Accepted(MimiUploadReceipt(id, "pending")), accepted)
        val approved = mimiUploadOutcome(202, "{\"ok\":true,\"data\":{\"photo_id\":\"$id\",\"status\":\"approved\"}}", null, 1000)
        assertTrue((approved as MimiUploadOutcome.Accepted).receipt.status == "approved")
        // Malformed or non-202 success cannot be trusted as a receipt and stays uncertain.
        assertTrue((mimiUploadOutcome(202, "{\"ok\":true,\"data\":{}}", null, 1000) as MimiUploadOutcome.Retry).uncertain)
        assertTrue((mimiUploadOutcome(200, "{\"ok\":true,\"data\":{}}", null, 1000) as MimiUploadOutcome.Retry).uncertain)
        assertTrue((mimiUploadOutcome(202, "not json", null, 1000) as MimiUploadOutcome.Retry).uncertain)
        // Rate limits and temporary failures honour Retry-After but never claim commitment.
        val limited = mimiUploadOutcome(429, "{\"error\":{\"code\":\"rate_limited\"}}", "30", 1000) as MimiUploadOutcome.Retry
        assertEquals(MimiUploadIssue.RateLimited, limited.issue)
        assertEquals(31_000L, limited.retryAt)
        assertFalse(limited.uncertain)
        val httpDateNow = 1_500_000_000_000L
        val unavailable = mimiUploadOutcome(503, null, "Wed, 21 Oct 2015 07:28:00 GMT", httpDateNow) as MimiUploadOutcome.Retry
        assertEquals(MimiUploadIssue.TemporarilyUnavailable, unavailable.issue)
        assertEquals(httpDateNow, unavailable.retryAt)
        assertEquals(3_601_000L, mimiUploadRetryAfter("999999", 1000))
        assertNull(mimiUploadRetryAfter("not-a-date", 1000))
        // HTTP 5xx temporary errors retry; auth/conflict/validation errors are terminal.
        assertTrue(mimiUploadOutcome(500, null, null, 1000) is MimiUploadOutcome.Retry)
        assertEquals(MimiUploadIssue.Forbidden, (mimiUploadOutcome(403, null, null, 1000) as MimiUploadOutcome.Rejected).issue)
        assertEquals(MimiUploadIssue.Conflict, (mimiUploadOutcome(409, "{\"error\":{\"code\":\"idempotency_conflict\"}}", null, 1000) as MimiUploadOutcome.Rejected).issue)
        assertEquals(MimiUploadIssue.InvalidPhoto, (mimiUploadOutcome(413, null, null, 1000) as MimiUploadOutcome.Rejected).issue)
        assertEquals(MimiUploadIssue.Rejected, (mimiUploadOutcome(400, "{\"error\":{\"code\":\"bad\"}}", null, 1000) as MimiUploadOutcome.Rejected).issue)
    }

    @Test fun uncertainRetryNeverBecomesAutomaticAfterMaximumAttempts() {
        var item = MimiQueuedUpload("k".repeat(16), "mimi", "咪咪", emptyList(), false, JSONObject(), origin = "o")
        repeat(MIMI_BATCH_MAX_ATTEMPTS) { round ->
            item = item.begin(1_000L + round)
            item = item.finish(MimiUploadOutcome.Retry(MimiUploadIssue.Network, uncertain = true), 1_000L + round)
        }
        assertEquals(MimiUploadStatus.Unconfirmed, item.status)
        assertEquals(MimiUploadIssue.Unconfirmed, item.issue)
        assertFalse(item.retainsPhoto)
        assertFalse(item.canRetry)
        // A known temporary failure without commitment becomes a manual retry candidate.
        var limited = MimiQueuedUpload("l".repeat(16), "mimi", "咪咪", emptyList(), false, JSONObject(), origin = "o")
        repeat(MIMI_BATCH_MAX_ATTEMPTS) { round ->
            limited = limited.begin(1_000L + round)
            limited = limited.finish(MimiUploadOutcome.Retry(MimiUploadIssue.RateLimited, retryAt = 9_999L), 1_000L + round)
        }
        assertEquals(MimiUploadStatus.Failed, limited.status)
        assertTrue(limited.canRetry)
        val retried = limited.retry(2_000L)
        assertEquals(MimiUploadStatus.Queued, retried.status)
        assertEquals(0, retried.attempts)
    }

    @Test fun cancellationWhileSendingDistinguishesUncommittedFromUncertain() {
        val base = MimiQueuedUpload("c".repeat(16), "mimi", "咪咪", emptyList(), false, JSONObject(), origin = "o")
        val sending = base.begin(100)
        val cancelledBeforeSend = sending.cancel()
        assertTrue(cancelledBeforeSend.cancelRequested)
        assertEquals(MimiUploadStatus.Cancelled, cancelledBeforeSend.finish(MimiUploadOutcome.Retry(MimiUploadIssue.Network), 200).status)
        val uncertain = sending.finish(MimiUploadOutcome.Retry(MimiUploadIssue.Network, uncertain = true), 200)
        assertTrue(uncertain.mayHaveCommitted)
        val afterCancel = uncertain.cancel()
        assertEquals(MimiUploadStatus.Unconfirmed, afterCancel.status)
        assertFalse(afterCancel.retainsPhoto)
    }

    @Test fun interruptedSendAndCapabilityLossBecomeUnconfirmedNotAutoResent() {
        val base = MimiQueuedUpload("i".repeat(16), "mimi", "咪咪", emptyList(), false, JSONObject(), origin = "o")
        val interrupted = base.begin(100).interrupted(200)
        assertEquals(MimiUploadStatus.Backoff, interrupted.status)
        assertTrue(interrupted.mayHaveCommitted)
        assertEquals(MimiUploadIssue.Unconfirmed, interrupted.issue)
        val paused = interrupted.pausedWithoutCapability()
        assertEquals(MimiUploadStatus.Unconfirmed, paused.status)
        assertFalse(paused.retainsPhoto)
        val unsent = base.pausedWithoutCapability()
        assertEquals(MimiUploadStatus.Queued, unsent.status)
        assertEquals(0, unsent.runAt)
        val sourceChanged = base.begin(100).finish(
            MimiUploadOutcome.Rejected(MimiUploadIssue.SourceChanged), 200,
        )
        assertEquals(MimiUploadStatus.Unconfirmed, sourceChanged.status)
        assertEquals(MimiUploadIssue.SourceChanged, sourceChanged.issue)
    }

    @Test fun acceptedRejectedAndExpiredTransitionsAreTerminal() {
        val base = MimiQueuedUpload("t".repeat(16), "mimi", "咪咪", emptyList(), false, JSONObject(), origin = "o")
        val receipt = MimiUploadReceipt("b".repeat(32), "approved")
        val accepted = base.begin(100).finish(MimiUploadOutcome.Accepted(receipt), 200)
        assertEquals(MimiUploadStatus.Accepted, accepted.status)
        assertEquals(receipt, accepted.receipt)
        assertFalse(accepted.retainsPhoto)
        val rejected = base.begin(100).finish(MimiUploadOutcome.Rejected(MimiUploadIssue.InvalidPhoto), 200)
        assertEquals(MimiUploadStatus.Failed, rejected.status)
        assertFalse(rejected.canRetry)
        val expired = base.copy(createdAt = 0).expire()
        assertEquals(MimiUploadStatus.Expired, expired.status)
        assertFalse(expired.retainsPhoto)
    }

    @Test fun deliveredCancellationIsNotRetriedWhenBatchFails() {
        val base = MimiQueuedUpload("d".repeat(16), "mimi", "咪咪", emptyList(), false, JSONObject(), origin = "o")
        val failed = base.copy(status = MimiUploadStatus.Failed, issue = MimiUploadIssue.RateLimited, sighting = JSONObject())
        assertTrue(failed.canRetry)
        assertEquals(MimiUploadStatus.Queued, failed.retry(500).status)
        assertEquals(MimiUploadStatus.Cancelled, failed.cancel().status)
    }

    @Test fun manualAreaModeNeverAttachesExactCoordinatesOrConsent() {
        assertTrue(mimiUploadIncludeExactLocation("auto", true))
        assertFalse(mimiUploadIncludeExactLocation("auto", false))
        assertFalse(mimiUploadIncludeExactLocation("manual", true))
        assertFalse(mimiUploadIncludeExactLocation("manual", false))

        val capture = MimiUploadCapture("2026-12-23T19:20:00+08:00", gps)
        val drafts = listOf(MimiUploadPhotoDraft("data:image/jpeg;base64,YWJj", capture))
        var counter = 0
        fun queued(areaMode: String, area: MimiUploadArea?) = mimiUploadQueuedUploads(
            drafts, setOf("mimi"), mapOf("mimi" to "咪咪"), unknownCats = false,
            batchArea = area,
            positionConsent = mimiUploadIncludeExactLocation(areaMode, true),
            origin = "https://example.test/nynu",
            newKey = { "photo-key-${(++counter).toString().padStart(12, '0')}" },
        ).single().sighting!!

        for (area in listOf(MimiUploadArea.West, null)) {
            val manual = queued("manual", area)
            if (area == null) assertTrue(manual.isNull("batch_area")) else assertEquals(area.code, manual.getString("batch_area"))
            assertEquals("2026-12-23T19:20:00+08:00", manual.getString("captured_at"))
            for (key in listOf("latitude", "longitude", "accuracy_m", "location_source", "location_consent")) {
                assertFalse("manual-area sighting leaked $key", manual.has(key))
            }
        }
        val auto = queued("auto", MimiUploadArea.East)
        assertEquals("east", auto.getString("batch_area"))
        assertEquals(32.12345, auto.getDouble("latitude"), 1e-9)
        assertEquals("exif", auto.getString("location_source"))
        assertTrue(auto.getBoolean("location_consent"))
    }

    private fun queueRow(
        id: String,
        status: MimiUploadStatus = MimiUploadStatus.Queued,
        issue: MimiUploadIssue? = null,
        createdAt: Long = 1_000L,
    ) = MimiQueuedUpload(
        id = id.padStart(20, 'q'),
        catId = "mimi", catName = "咪咪", marks = emptyList(), unknownCats = false,
        sighting = if (status == MimiUploadStatus.Accepted) null else JSONObject(),
        status = status, issue = issue, createdAt = createdAt,
        origin = "https://example.test/nynu",
    )

    private fun queueStage(count: Int): List<MimiQueuedUpload> =
        (1..count).map { queueRow("s$it") }

    @Test fun queueCapacityRejectsWholeBatchInsteadOfDroppingPendingItems() {
        val pending199 = (1..199).map { queueRow("p$it") }
        val rejected = mimiUploadPlanQueueInsert(pending199, queueStage(9))
        assertEquals(MimiUploadQueuePlan.Rejected(1), rejected)

        val pending200 = (1..200).map { queueRow("p$it") }
        assertEquals(MimiUploadQueuePlan.Rejected(0), mimiUploadPlanQueueInsert(pending200, queueStage(1)))

        // 有可淘汰的历史记录时先清理最旧历史腾出名额，所有待发送记录保留。
        val history5 = (1..5).map {
            queueRow("h$it", if (it % 2 == 0) MimiUploadStatus.Cancelled else MimiUploadStatus.Accepted, createdAt = it.toLong())
        }
        val pending195 = (1..195).map { queueRow("p$it") }
        val plan = mimiUploadPlanQueueInsert(history5 + pending195, queueStage(3))
        assertTrue(plan is MimiUploadQueuePlan.Accepted)
        plan as MimiUploadQueuePlan.Accepted
        assertEquals(200, plan.next.size)
        assertEquals((1..3).map { "h$it".padStart(20, 'q') }, plan.evictedIds)
        val historyIds = history5.mapTo(HashSet()) { it.id }
        val keptHistory = plan.next.map { it.id }.filter { it in historyIds }
        assertEquals(listOf("h4", "h5"), keptHistory.map { it.takeLast(2) })
        assertTrue(pending195.all { row -> plan.next.any { it.id == row.id } })

        // 仍不足时继续保留最新历史，淘汰较早的已完成记录。
        val manyHistory = (1..10).map { queueRow("h$it", MimiUploadStatus.Accepted, createdAt = it.toLong()) } +
            (1..190).map { queueRow("p$it") }
        val partial = mimiUploadPlanQueueInsert(manyHistory, queueStage(5)) as MimiUploadQueuePlan.Accepted
        assertEquals(200, partial.next.size)
        assertEquals(5, partial.evictedIds.size)
        assertTrue(partial.next.any { it.id == "h10".padStart(20, 'q') })
        assertFalse(partial.next.any { it.id == "h1".padStart(20, 'q') })
    }

    @Test fun queueDisplayPaginationKeepsBatchesWhole() {
        val items = ArrayList<MimiQueuedUpload>()
        var created = 100L
        for ((batch, size) in listOf(9, 9, 9, 9, 9).withIndex()) {
            repeat(size) { index ->
                items.add(queueRow("b${batch}i$index").copy(
                    batchId = "batch-$batch", batchIndex = index + 1, batchSize = size, createdAt = created,
                ))
            }
            created += 10
        }
        val shown = mimiUploadBatchesForDisplay(items)
        assertEquals(listOf(9, 9, 9, 9), shown.map { it.size })
        assertEquals(36, shown.flatten().size)
        assertEquals((4 downTo 1).map { "batch-$it" }, shown.map { it.first().batchId })
        assertTrue(shown.all { batch -> batch.indices.all { batch[it].batchIndex == it + 1 } })
    }

    private class FakeConnection(
        private val status: Int, private val response: String, private val retryAfter: String? = null,
    ) : HttpURLConnection(URL("https://example.test/nynu/v2/mimi/photos")) {
        val output = ByteArrayOutputStream()
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = status
        override fun getInputStream() = ByteArrayInputStream(response.toByteArray())
        override fun getErrorStream(): ByteArrayInputStream? =
            if (status >= 400) ByteArrayInputStream(response.toByteArray()) else null
        override fun getHeaderField(name: String?): String? =
            if (name.equals("Retry-After", ignoreCase = true)) retryAfter else super.getHeaderField(name)
        override fun getOutputStream(): OutputStream = output
    }

    private fun queuedItem(id: String = "q".repeat(20)) = MimiQueuedUpload(
        id = id, catId = "mimi", catName = "咪咪", marks = listOf("huahua"), unknownCats = true,
        sighting = mimiUploadSighting(
            MimiUploadArea.East, MimiUploadAreaChoice(true, MimiUploadArea.West),
            MimiUploadCapture("2026-12-23T19:20:00+08:00", gps), true,
        ),
        origin = "https://example.test/nynu",
    )

    @Test fun sendOncePostsPerPhotoSightingAndStableIdempotencyHeader() {
        val id = "photo-key-1234567890"
        val item = queuedItem(id)
        val bytes = jpeg(320)
        val connection = FakeConnection(202, "{\"ok\":true,\"data\":{\"photo_id\":\"${"f".repeat(32)}\",\"status\":\"pending\"}}")
        var seenUrl = ""
        var seenHeaders: Map<String, String?>? = null
        val outcome = MimiUploadV2Adapter.sendOnce(
            "https://example.test/nynu", "bind-" + "a".repeat(64), item, bytes,
            mapOf("Accept" to "application/json", "Content-Type" to "application/json;charset=UTF-8"),
        ) { url, headers -> seenUrl = url; seenHeaders = headers; connection }
        assertTrue(outcome is MimiUploadOutcome.Accepted)
        assertEquals("https://example.test/nynu/v2/mimi/photos", seenUrl)
        assertEquals(id, seenHeaders!!["Idempotency-Key"])
        val body = JSONObject(connection.output.toString("UTF-8"))
        assertEquals("bind-" + "a".repeat(64), body.getString("token"))
        assertEquals("mimi", body.getString("cat_id"))
        assertEquals("咪咪", body.getString("cat_name"))
        assertEquals("", body.getString("caption"))
        assertTrue(body.getBoolean("raw"))
        assertFalse(body.getBoolean("direct"))
        assertTrue(body.getBoolean("unknown_cats"))
        assertEquals("huahua", body.getJSONArray("marks").getJSONObject(0).getString("cat_id"))
        assertEquals("data:image/jpeg;base64,", body.getString("image").take(23))
        val sighting = body.getJSONObject("sighting")
        assertEquals("east", sighting.getString("batch_area"))
        assertEquals("west", sighting.getString("area"))
        assertEquals("2026-12-23T19:20:00+08:00", sighting.getString("captured_at"))
        assertEquals(12.5, sighting.getDouble("accuracy_m"), 1e-9)
        assertEquals("exif", sighting.getString("location_source"))
    }

    @Test fun sendOnceConflictAndNetworkErrorsNeverBecomeSuccess() {
        val item = queuedItem()
        val conflict = FakeConnection(409, "{\"error\":{\"code\":\"idempotency_conflict\"}}")
        val result = MimiUploadV2Adapter.sendOnce(
            item.origin, "bind-" + "b".repeat(64), item, jpeg(320), emptyMap(),
        ) { _, _ -> conflict }
        assertEquals(MimiUploadOutcome.Rejected(MimiUploadIssue.Conflict), result)
        val network = MimiUploadV2Adapter.sendOnce(
            item.origin, "bind-" + "b".repeat(64), item, jpeg(320), emptyMap(),
        ) { _, _ -> throw IOException("offline") }
        val retry = network as MimiUploadOutcome.Retry
        assertEquals(MimiUploadIssue.Network, retry.issue)
        assertTrue(retry.uncertain)
        val changedOrigin = MimiUploadV2Adapter.sendOnce(
            "https://other.test/nynu", "bind-" + "b".repeat(64), item, jpeg(320), emptyMap(),
        ) { _, _ -> error("must not send") }
        assertEquals(MimiUploadOutcome.Rejected(MimiUploadIssue.SourceChanged), changedOrigin)
        val invalidPhoto = MimiUploadV2Adapter.sendOnce(
            item.origin, "bind-" + "b".repeat(64), item, ByteArray(20), emptyMap(),
        ) { _, _ -> error("must not send") }
        assertEquals(MimiUploadOutcome.Rejected(MimiUploadIssue.InvalidPhoto), invalidPhoto)
    }
    @Test fun capacityKeepsUnconfirmedRecordsAndRejectsWhenProtectedSpaceIsFull() {
        // 200 条全待核对：没有可淘汰空间，整批拒绝，不静默删除待核对项。
        val allReview = (1..200).map { queueRow("r$it", MimiUploadStatus.Unconfirmed) }
        val rejected = mimiUploadPlanQueueInsert(allReview, listOf(queueRow("new1")))
        assertEquals(MimiUploadQueuePlan.Rejected(0), rejected)

        // 199 条待核对 + 新 1 条：恰好占满 200 条，原待核对键与顺序保留。
        val review199 = (1..199).map { queueRow("r$it", MimiUploadStatus.Unconfirmed) }
        val accepted = mimiUploadPlanQueueInsert(review199, listOf(queueRow("new1"))) as MimiUploadQueuePlan.Accepted
        assertEquals(200, accepted.next.size)
        assertEquals(emptyList<String>(), accepted.evictedIds)
        assertTrue(review199.all { row -> accepted.next.any { it.id == row.id && it.status == MimiUploadStatus.Unconfirmed } })
        assertEquals("new1".padStart(20, 'q'), accepted.next.last().id)

        // 200 条全待发同样拒绝，不能为入队腾空间丢弃排队任务。
        val pending = (1..200).map { queueRow("p$it") }
        assertEquals(MimiUploadQueuePlan.Rejected(0), mimiUploadPlanQueueInsert(pending, listOf(queueRow("new1"))))
    }

    @Test fun capacityEvictsTerminalCancelledBeforeProtectedUnconfirmed() {
        val review = (1..198).map { queueRow("r$it", MimiUploadStatus.Unconfirmed, createdAt = it.toLong()) }
        val cancelledOld = queueRow("c1", MimiUploadStatus.Cancelled, createdAt = 1_000L)
        val cancelledNew = queueRow("c2", MimiUploadStatus.Cancelled, createdAt = 2_000L)
        val current = listOf(cancelledOld) + review + listOf(cancelledNew)
        val accepted = mimiUploadPlanQueueInsert(current, listOf(queueRow("new1"))) as MimiUploadQueuePlan.Accepted
        assertEquals(200, accepted.next.size)
        assertEquals(listOf("c1".padStart(20, 'q')), accepted.evictedIds)
        assertTrue(review.all { row -> accepted.next.any { it.id == row.id && it.status == MimiUploadStatus.Unconfirmed } })
        assertTrue(accepted.next.any { it.id == cancelledNew.id })
        assertEquals("new1".padStart(20, 'q'), accepted.next.last().id)
    }

    @Test fun capacityBatchInsertRejectsWholeBatchWhenProtectedRowsLeaveTooFewSlots() {
        val protectedRows = (1..195).map { queueRow("r$it", MimiUploadStatus.Unconfirmed) }
        val cancelled = (1..5).map { queueRow("c$it", MimiUploadStatus.Cancelled, createdAt = it.toLong()) }
        val incoming = (1..9).map { queueRow("x$it") }
        // 受保护 195 条只剩 5 个名额；即使可淘汰 5 条已取消历史，也一次加入 9 条超出上限，整批拒绝。
        assertEquals(MimiUploadQueuePlan.Rejected(5), mimiUploadPlanQueueInsert(protectedRows + cancelled, incoming))

        val fits = (1..5).map { queueRow("x$it") }
        val accepted = mimiUploadPlanQueueInsert(protectedRows + cancelled, fits) as MimiUploadQueuePlan.Accepted
        assertEquals(200, accepted.next.size)
        assertEquals(cancelled.map { it.id }, accepted.evictedIds)
        assertTrue(protectedRows.all { row -> accepted.next.any { it.id == row.id } })
        assertTrue(fits.all { row -> accepted.next.any { it.id == row.id } })
    }

}
