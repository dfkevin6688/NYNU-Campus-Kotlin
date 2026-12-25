package cn.nynu.campusdemo

import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import org.json.JSONObject

internal const val MIMI_BATCH_MAX_PHOTOS = 9
internal const val MIMI_BATCH_MAX_ATTEMPTS = 5
internal const val MIMI_BATCH_RECOVERY_MS = 48L * 60 * 60 * 1_000L
internal const val MIMI_BATCH_HISTORY_MS = 7L * 24 * 60 * 60 * 1_000L

internal val mimiUploadKeyPattern = Regex("[A-Za-z0-9._-]{16,128}")
internal val mimiUploadScopeKeys = setOf("scope", "guest_scope")

internal enum class MimiUploadArea(val code: String, val label: String) {
    East("east", "东区"), Central("central", "中区"), West("west", "西区");

    companion object {
        fun fromCode(code: String?) = entries.firstOrNull { it.code == code }
    }
}

/** Per-photo override. [overridesBatch] distinguishes "inherit" from an explicit "clear to null". */
internal data class MimiUploadAreaChoice(
    val overridesBatch: Boolean = false,
    val area: MimiUploadArea? = null,
) {
    fun effective(batchArea: MimiUploadArea?) = if (overridesBatch) area else batchArea
}

internal data class MimiUploadAreaEvidence(
    val gps: MimiUploadGps?,
    val suggested: MimiUploadArea?,
)

internal data class MimiUploadGps(val latitude: Double, val longitude: Double, val accuracyMeters: Double?) {
    companion object {
        fun read(latitude: Double, longitude: Double, accuracyMeters: Double?): MimiUploadGps? {
            if (!latitude.isFinite() || latitude !in -90.0..90.0) return null
            if (!longitude.isFinite() || longitude !in -180.0..180.0) return null
            return MimiUploadGps(
                latitude, longitude,
                accuracyMeters?.takeIf { it.isFinite() && it > 0.0 },
            )
        }
    }
}

internal enum class MimiUploadLocationSource(val wire: String) {
    Exif("exif"), Manual("manual"),
}

internal data class MimiUploadCapture(
    val capturedAt: String? = null,
    val gps: MimiUploadGps? = null,
    val locationSource: MimiUploadLocationSource = MimiUploadLocationSource.Exif,
)

private val mimiExifTime = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT)
private val mimiExifOffset = Regex("[+-](?:[01][0-9]|2[0-3]):[0-5][0-9]")
private val mimiCapturedFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXX", Locale.ROOT)
private val mimiExifLooseTime = DateTimeFormatter.ofPattern("uuuu:M:d H:m:s", Locale.ROOT)

private fun mimiExifTrim(value: String?): String = value?.trim { it <= ' ' || it == '\u0000' }.orEmpty()

/** 各厂商 EXIF 时间常见 "2026:12:25 16:00:45"，也有单位数月/日/时的写法，按宽松格式回退解析。 */
internal fun mimiParseExifLocalDateTime(text: String): LocalDateTime? =
    runCatching { LocalDateTime.parse(text, mimiExifTime) }.getOrNull()
        ?: runCatching { LocalDateTime.parse(text, mimiExifLooseTime) }.getOrNull()

internal fun mimiUploadCapturedAt(time: String?, offset: String?): String? {
    val local = mimiExifTrim(time)
    val zone = mimiExifTrim(offset)
    if (local.isEmpty() || zone.isEmpty() || zone == "-00:00" || !mimiExifOffset.matches(zone)) return null
    return runCatching {
        mimiParseExifLocalDateTime(local)?.atOffset(ZoneOffset.of(zone))?.format(mimiCapturedFormat)
    }.getOrNull()
}

/** 相机 EXIF 没有时区偏移时的兜底：按设备当前时区在该本地时刻的偏移生成（如中国区 +08:00）。 */
internal fun mimiUploadDeviceOffset(localDateTime: LocalDateTime, zoneId: ZoneId = ZoneId.systemDefault()): String {
    val seconds = zoneId.rules.getOffset(localDateTime).totalSeconds
    val sign = if (seconds < 0) "-" else "+"
    val abs = kotlin.math.abs(seconds)
    return String.format(Locale.ROOT, "%s%02d:%02d", sign, abs / 3600, (abs % 3600) / 60)
}

private fun mimiFormatOffsetMinutes(minutes: Long): String? {
    if (minutes < -12L * 60L || minutes > 14L * 60L) return null
    val rounded = Math.round(minutes / 15.0).toInt() * 15
    if (kotlin.math.abs(rounded.toLong() - minutes) > 3L) return null
    val sign = if (rounded < 0) "-" else "+"
    val abs = kotlin.math.abs(rounded)
    return String.format(Locale.ROOT, "%s%02d:%02d", sign, abs / 60, abs % 60)
}

/**
 * 多厂商兼容的时区偏移推导：相机只写本地 DateTimeOriginal、不写 OffsetTimeOriginal 时，
 * 尝试用 GPSDateStamp + GPSTimeStamp（UTC）的差值推算偏移（按 15 分钟取整）。
 * GPS 日期缺失时也可只按当天时间差推算（按 -12/+14 小时回绕）。
 */
internal fun mimiUploadDerivedOffset(time: String?, gpsDate: String?, gpsTime: String?): String? {
    val localText = mimiExifTrim(time)
    val dateText = mimiExifTrim(gpsDate)
    val timeText = mimiExifTrim(gpsTime).substringBefore('.')
    if (localText.isEmpty() || timeText.isEmpty()) return null
    return runCatching {
        val local = mimiParseExifLocalDateTime(localText) ?: return@runCatching null
        val utcTime = java.time.LocalTime.parse(timeText, DateTimeFormatter.ofPattern("H:m:s", Locale.ROOT))
        val minutes = if (dateText.isNotEmpty()) {
            val date = java.time.LocalDate.parse(dateText, DateTimeFormatter.ofPattern("uuuu:M:d", Locale.ROOT))
            java.time.Duration.between(LocalDateTime.of(date, utcTime), local).toMinutes()
        } else {
            var diff = local.toLocalTime().toSecondOfDay().toLong() - utcTime.toSecondOfDay().toLong()
            val daySeconds = 86_400L
            while (diff > 14L * 3600L) diff -= daySeconds
            while (diff < -12L * 3600L) diff += daySeconds
            diff / 60L
        }
        mimiFormatOffsetMinutes(minutes)
    }.getOrNull()
}

/** 兼容不同厂商的 GPS 度分秒文本：支持 "32/1,58/1,31.94458/1"、"32,58,31.94458" 或十进制度。 */
internal fun mimiUploadParseGpsDegrees(raw: String?): Double? {
    val text = mimiExifTrim(raw)
    if (text.isEmpty()) return null
    val parts = text.split(',', ' ', ';').map { it.trim() }.filter { it.isNotEmpty() }
    fun number(token: String): Double? {
        val pieces = token.split('/')
        return if (pieces.size == 2) {
            val a = pieces[0].toDoubleOrNull() ?: return null
            val b = pieces[1].toDoubleOrNull() ?: return null
            if (b == 0.0) null else a / b
        } else token.toDoubleOrNull()
    }
    return when (parts.size) {
        1 -> number(parts[0])
        2 -> {
            val d = number(parts[0]); val m = number(parts[1])
            if (d == null || m == null || m !in 0.0..60.0) null else kotlin.math.abs(d) + m / 60.0
        }
        else -> {
            val d = number(parts[0]); val m = number(parts[1]); val sec = number(parts[2])
            if (d == null || m == null || sec == null || m !in 0.0..60.0 || sec !in 0.0..61.0) null
            else kotlin.math.abs(d) + m / 60.0 + sec / 3600.0
        }
    }
}

/** 由 EXIF 文本属性组装 WGS84 坐标（某些厂商缺少 ref 或格式特殊时作为 ExifInterface.getLatLong 的回退）。 */
internal fun mimiUploadGpsFromExifText(
    latitude: String?, latitudeRef: String?, longitude: String?, longitudeRef: String?,
): MimiUploadGps? {
    val lat = mimiUploadParseGpsDegrees(latitude) ?: return null
    val lon = mimiUploadParseGpsDegrees(longitude) ?: return null
    val latRef = mimiExifTrim(latitudeRef).firstOrNull()?.uppercaseChar()
    val lonRef = mimiExifTrim(longitudeRef).firstOrNull()?.uppercaseChar()
    val signedLat = if (latRef == 'S') -lat else lat
    val signedLon = if (lonRef == 'W') -lon else lon
    return MimiUploadGps.read(signedLat, signedLon, null)
}

/** 属性形式的精度（如 "12.5" 或 "25/2"）解析。 */
internal fun mimiUploadParseRational(raw: String?): Double? {
    val text = mimiExifTrim(raw)
    if (text.isEmpty()) return null
    val value = if ('/' in text) {
        val pieces = text.split('/')
        if (pieces.size != 2) return null
        val a = pieces[0].trim().toDoubleOrNull() ?: return null
        val b = pieces[1].trim().toDoubleOrNull() ?: return null
        if (b == 0.0) null else a / b
    } else text.toDoubleOrNull()
    return value?.takeIf { it.isFinite() && it > 0.0 }
}

/** A user-selected local batch time is explicit and always carries the device's numeric offset. */
internal fun mimiUploadManualCapturedAt(localDateTime: LocalDateTime, zoneId: ZoneId): String =
    localDateTime.atZone(zoneId).format(mimiCapturedFormat)

/** Batch values override original per-photo EXIF only when the user supplied that batch value. */
internal fun mimiUploadCaptureWithBatchSettings(
    photo: MimiUploadCapture,
    batchCapturedAt: String?,
    batchGps: MimiUploadGps?,
): MimiUploadCapture = MimiUploadCapture(
    capturedAt = batchCapturedAt ?: photo.capturedAt,
    gps = batchGps ?: photo.gps,
    locationSource = if (batchGps != null) MimiUploadLocationSource.Manual else photo.locationSource,
)

/**
 * Minimal EXIF reader for GPSHPositioningError (GPS IFD tag 0x001F), the only standard EXIF field
 * carrying horizontal accuracy in metres. Other metadata stays with the platform ExifInterface.
 */
internal fun mimiExifGpsHpError(jpeg: ByteArray): Double? = runCatching {
    fun u8(index: Int) = jpeg[index].toInt() and 0xFF
    if (jpeg.size < 4 || u8(0) != 0xFF || u8(1) != 0xD8) return null
    var cursor = 2
    while (cursor + 4 <= jpeg.size) {
        if (u8(cursor) != 0xFF) return null
        while (cursor < jpeg.size && u8(cursor) == 0xFF) cursor++
        if (cursor >= jpeg.size) return null
        val marker = u8(cursor++)
        if (marker == 0xDA || marker == 0xD9) return null
        if (marker == 0x01 || marker in 0xD0..0xD7) continue
        if (cursor + 2 > jpeg.size) return null
        val length = (u8(cursor) shl 8) or u8(cursor + 1)
        if (length < 2 || cursor + length > jpeg.size) return null
        if (marker == 0xE1) {
            val start = cursor + 2
            val end = cursor + length
            if (end - start >= 6 && u8(start) == 'E'.code && u8(start + 1) == 'x'.code &&
                u8(start + 2) == 'i'.code && u8(start + 3) == 'f'.code &&
                u8(start + 4) == 0 && u8(start + 5) == 0) {
                readHpError(jpeg, start + 6, end)?.let { return it }
            }
        }
        cursor += length
    }
    null
}.getOrNull()

private fun readHpError(bytes: ByteArray, tiffStart: Int, tiffEnd: Int): Double? = runCatching {
    fun inRange(address: Int, size: Int) = address >= tiffStart && address + size <= tiffEnd
    fun u16(address: Int): Int {
        require(inRange(address, 2))
        val a = bytes[address].toInt() and 0xFF
        val b = bytes[address + 1].toInt() and 0xFF
        return a or (b shl 8) // little endian
    }
    fun u16be(address: Int): Int {
        require(inRange(address, 2))
        return ((bytes[address].toInt() and 0xFF) shl 8) or (bytes[address + 1].toInt() and 0xFF)
    }
    fun u32(address: Int): Long {
        require(inRange(address, 4))
        var value = 0L
        for (index in 0 until 4) value = value or ((bytes[address + index].toLong() and 0xFF) shl (8 * index))
        return value
    }
    fun read16(little: Boolean, address: Int) = if (little) u16(address) else u16be(address)
    require(inRange(tiffStart, 8))
    val little = when {
        bytes[tiffStart].toInt() == 'I'.code && bytes[tiffStart + 1].toInt() == 'I'.code -> true
        bytes[tiffStart].toInt() == 'M'.code && bytes[tiffStart + 1].toInt() == 'M'.code -> false
        else -> return null
    }
    fun word(address: Int): Long = if (little) u32(address) else java.lang.Integer.toUnsignedLong(
        java.nio.ByteBuffer.wrap(bytes, address, 4).order(java.nio.ByteOrder.BIG_ENDIAN).int,
    )
    if (read16(little, tiffStart + 2) != 42) return null
    val ifd0 = word(tiffStart + 4).toInt()
    if (ifd0 <= 0 || !inRange(tiffStart + ifd0, 2)) return null
    var gpsIfd = -1
    val count0 = read16(little, tiffStart + ifd0)
    for (index in 0 until count0) {
        val entry = tiffStart + ifd0 + 2 + index * 12
        if (!inRange(entry, 12)) return null
        if (read16(little, entry) == 0x8825) gpsIfd = word(entry + 8).toInt()
    }
    if (gpsIfd <= 0 || !inRange(tiffStart + gpsIfd, 2)) return null
    val count = read16(little, tiffStart + gpsIfd)
    for (index in 0 until count) {
        val entry = tiffStart + gpsIfd + 2 + index * 12
        if (!inRange(entry, 12)) return null
        if (read16(little, entry) != 0x001F) continue
        val type = read16(little, entry + 2)
        val valueCount = word(entry + 4)
        if (valueCount < 1 || (type != 5 && type != 10)) return null
        val offset = word(entry + 8).toInt()
        val address = tiffStart + offset
        if (!inRange(address, 8)) return null
        val numerator = word(address).toDouble()
        val denominator = word(address + 4).toDouble()
        if (denominator == 0.0) return null
        val value = numerator / denominator
        return value.takeIf { it.isFinite() && it > 0.0 }
    }
    null
}.getOrNull()

/** A null classifier result means unknown; the UI must let the user pick the area manually. */
internal typealias MimiUploadAreaClassifier = (MimiUploadGps) -> MimiUploadArea?

/** 相机 EXIF 常缺 GPSHPositioningError；缺精度时按上限 50 米保守估算，仍要求离边界留足余量。 */
internal const val MIMI_EXIF_MISSING_ACCURACY_METERS = 50.0

internal val mimiDefaultUploadAreaClassifier: MimiUploadAreaClassifier = { gps ->
    // Temporary project rule from 03: only a clear point inside one of the three tentative
    // campus thirds yields a suggestion; boundary/outside/uncertain cases are null.
    // 照片 EXIF 可能没有 GPSHPositioningError：按 50 米保守值参与判断，离边界不足时仍回退手动/地图选点。
    val accuracy = gps.accuracyMeters ?: MIMI_EXIF_MISSING_ACCURACY_METERS
    mimiSuggestedArea(gps.latitude, gps.longitude, accuracy)
        ?.let { area -> MimiUploadArea.fromCode(area.wire) }
}

internal fun mimiUploadSuggestArea(
    gps: MimiUploadGps?, classifier: MimiUploadAreaClassifier = mimiDefaultUploadAreaClassifier,
): MimiUploadArea? = gps?.let(classifier)

internal data class MimiUploadAreaAdvice(
    val suggested: MimiUploadArea?,
    val needsReview: Boolean,
    val exceptions: List<Int>,
)

internal fun mimiUploadAreaAdvice(results: List<MimiUploadArea?>): MimiUploadAreaAdvice {
    if (results.isEmpty()) return MimiUploadAreaAdvice(null, false, emptyList())
    val known = results.filterNotNull().distinct()
    val certain = results.none { it == null } && known.size == 1
    return MimiUploadAreaAdvice(
        suggested = if (certain) known.single() else null,
        needsReview = !certain,
        exceptions = when {
            certain || results.isEmpty() -> emptyList()
            known.size > 1 -> results.indices.filter { results[it] != results.firstOrNull() }
            else -> results.indices.filter { results[it] == null }
        },
    )
}

internal fun mimiUploadBatchAdvice(photos: List<MimiUploadAreaEvidence>): MimiUploadAreaAdvice =
    mimiUploadAreaAdvice(photos.filter { it.gps != null }.map { it.suggested })

/** Suggestion is never persisted as a server read; it can only become this photo's explicit area. */
internal fun mimiApprovedUploadArea(
    gps: MimiUploadGps?, classifier: MimiUploadAreaClassifier = mimiDefaultUploadAreaClassifier,
): MimiUploadArea? = mimiUploadSuggestArea(gps, classifier)

internal fun mimiUploadSighting(
    batchArea: MimiUploadArea?, photoArea: MimiUploadAreaChoice, capture: MimiUploadCapture, positionConsent: Boolean,
): JSONObject = JSONObject().apply {
    put("batch_area", batchArea?.code ?: JSONObject.NULL)
    if (photoArea.overridesBatch) put("area", photoArea.area?.code ?: JSONObject.NULL)
    capture.capturedAt?.let { put("captured_at", it) }
    capture.gps?.takeIf { positionConsent }?.let {
        put("latitude", it.latitude)
        put("longitude", it.longitude)
        it.accuracyMeters?.let { accuracy -> put("accuracy_m", accuracy) }
        put("location_source", capture.locationSource.wire)
        put("location_consent", true)
    }
}

/** Builds one independent queued item per selected photo; no photo inherits another photo's capture. */
internal fun mimiUploadQueuedUploads(
    drafts: List<MimiUploadPhotoDraft>,
    catIds: Set<String>,
    catNames: Map<String, String>,
    unknownCats: Boolean,
    batchArea: MimiUploadArea?,
    positionConsent: Boolean,
    origin: String,
    batchId: String = UUID.randomUUID().toString(),
    now: Long = System.currentTimeMillis(),
    newKey: () -> String = ::mimiUploadNewKey,
): List<MimiQueuedUpload> = drafts.mapIndexed { index, draft ->
    val photoCats = draft.cats ?: catIds
    val primary = photoCats.first()
    MimiQueuedUpload(
        id = newKey(),
        catId = primary,
        catName = catNames[primary].orEmpty(),
        marks = photoCats.drop(1),
        unknownCats = draft.unknownCats ?: unknownCats,
        sighting = mimiUploadSighting(batchArea, draft.area, draft.capture, positionConsent),
        createdAt = now,
        runAt = now,
        origin = origin,
        batchId = batchId,
        batchIndex = index + 1,
        batchSize = drafts.size,
    )
}

internal enum class MimiUploadStatus {
    Queued, Sending, Backoff, Failed, Unconfirmed, Accepted, Cancelled, Expired;

    val pending: Boolean get() = this == Queued || this == Sending || this == Backoff
}

internal enum class MimiUploadIssue {
    Network, RateLimited, TemporarilyUnavailable, Rejected, Forbidden, InvalidPhoto, Conflict, Unconfirmed, SourceChanged;
}

internal data class MimiUploadReceipt(val photoId: String, val status: String)

internal sealed interface MimiUploadOutcome {
    data class Accepted(val receipt: MimiUploadReceipt) : MimiUploadOutcome
    data class Retry(val issue: MimiUploadIssue, val retryAt: Long? = null, val uncertain: Boolean = false) : MimiUploadOutcome
    data class Rejected(val issue: MimiUploadIssue) : MimiUploadOutcome
}

internal data class MimiQueuedUpload(
    val id: String,
    val catId: String,
    val catName: String,
    val marks: List<String>,
    val unknownCats: Boolean,
    val sighting: JSONObject?,
    val status: MimiUploadStatus = MimiUploadStatus.Queued,
    val attempts: Int = 0,
    val sentAt: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val runAt: Long = 0,
    val cancelRequested: Boolean = false,
    val mayHaveCommitted: Boolean = false,
    val issue: MimiUploadIssue? = null,
    val receipt: MimiUploadReceipt? = null,
    val announced: Boolean = false,
    val origin: String = "",
    val batchId: String = "",
    val batchIndex: Int = 1,
    val batchSize: Int = 1,
) {
    val canRetry get() = status == MimiUploadStatus.Failed && sighting != null && issue != MimiUploadIssue.SourceChanged
    val retainsPhoto get() = status.pending || canRetry

    fun cancel(): MimiQueuedUpload = when {
        status == MimiUploadStatus.Sending -> copy(cancelRequested = true)
        status.pending || canRetry -> stop()
        else -> this
    }

    fun interrupted(now: Long): MimiQueuedUpload {
        if (status != MimiUploadStatus.Sending) return this
        val interrupted = copy(mayHaveCommitted = true)
        if (cancelRequested) return interrupted.stop()
        if (attempts >= MIMI_BATCH_MAX_ATTEMPTS) return interrupted.copy(
            status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.Unconfirmed, runAt = 0,
        )
        return interrupted.copy(
            status = MimiUploadStatus.Backoff, runAt = now, issue = MimiUploadIssue.Unconfirmed, sentAt = 0,
        )
    }

    fun expire(): MimiQueuedUpload = if (!retainsPhoto) this
        else if (mayHaveCommitted || status == MimiUploadStatus.Sending) copy(
            status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.Unconfirmed,
        ) else copy(status = MimiUploadStatus.Expired, sighting = null)

    fun retry(now: Long): MimiQueuedUpload = if (canRetry) copy(
        status = MimiUploadStatus.Queued, attempts = 0, runAt = now, issue = null, cancelRequested = false, sentAt = 0,
    ) else this

    fun begin(now: Long): MimiQueuedUpload =
        copy(status = MimiUploadStatus.Sending, attempts = attempts + 1, sentAt = now)

    /** A Changed service origin or explicit capability loss never silently resends old photo bytes. */
    fun sourceChanged(): MimiQueuedUpload = if (!retainsPhoto) this else copy(
        status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.SourceChanged,
    )

    /** Capability loss: only results whose fate is unknown become unconfirmed; unsent items pause as queued. */
    fun pausedWithoutCapability(): MimiQueuedUpload = when {
        status == MimiUploadStatus.Sending || mayHaveCommitted -> copy(
            status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.Unconfirmed, runAt = 0,
        )
        status == MimiUploadStatus.Backoff || status == MimiUploadStatus.Queued -> copy(
            status = MimiUploadStatus.Queued, runAt = 0, issue = null, sentAt = 0,
        )
        else -> this
    }

    fun finish(outcome: MimiUploadOutcome, now: Long): MimiQueuedUpload = when (outcome) {
        is MimiUploadOutcome.Accepted -> copy(
            status = MimiUploadStatus.Accepted, receipt = outcome.receipt, sighting = null, issue = null,
        )
        is MimiUploadOutcome.Rejected -> when {
            outcome.issue == MimiUploadIssue.SourceChanged -> copy(
                status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.SourceChanged,
            )
            cancelRequested -> stop()
            mayHaveCommitted && outcome.issue != MimiUploadIssue.Conflict -> copy(
                status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.Unconfirmed,
            )
            else -> copy(status = MimiUploadStatus.Failed, sighting = null, issue = outcome.issue)
        }
        is MimiUploadOutcome.Retry -> {
            val next = copy(mayHaveCommitted = mayHaveCommitted || outcome.uncertain)
            if (cancelRequested) next.stop()
            else if (attempts >= MIMI_BATCH_MAX_ATTEMPTS) {
                if (next.mayHaveCommitted) next.copy(
                    status = MimiUploadStatus.Unconfirmed, sighting = null,
                    issue = MimiUploadIssue.Unconfirmed, runAt = 0,
                ) else next.copy(status = MimiUploadStatus.Failed, runAt = 0, issue = outcome.issue, sentAt = 0)
            } else next.copy(
                status = MimiUploadStatus.Backoff,
                runAt = maxOf(now + mimiUploadBackoff(attempts), outcome.retryAt ?: 0),
                issue = outcome.issue,
                sentAt = if (outcome.uncertain) sentAt else 0,
            )
        }
    }

    private fun stop(): MimiQueuedUpload = if (mayHaveCommitted) copy(
        status = MimiUploadStatus.Unconfirmed, sighting = null, issue = MimiUploadIssue.Unconfirmed, runAt = 0,
    ) else copy(status = MimiUploadStatus.Cancelled, sighting = null, issue = null, runAt = 0)
}

internal fun mimiUploadBackoff(attempts: Int): Long = (20_000L shl (attempts - 1).coerceIn(0, 5))
internal fun mimiUploadNewKey(): String = UUID.randomUUID().toString()

internal fun mimiUploadKeyValid(value: String?): Boolean = value != null && mimiUploadKeyPattern.matches(value)

internal fun mimiUploadQueueOrigin(campusRaw: String, stagingRaw: String): String? {
    val base = CampusNetworkContract.origin(campusRaw) ?: return null
    val staged = CampusNetworkContract.origin(stagingRaw) ?: return null
    return if (base == staged) base.toString() else null
}

internal fun mimiUploadQueueEnabled(
    account: String, scopeKey: String, scopeEpoch: String, campusRaw: String, stagingRaw: String,
): Boolean = account.isNotBlank() && scopeKey in mimiUploadScopeKeys && scopeEpoch.isNotBlank() &&
    mimiUploadQueueOrigin(campusRaw, stagingRaw) != null

internal fun mimiUploadQueueKey(account: String, scopeKey: String, scopeEpoch: String, origin: String): String {
    val source = listOf(account, scopeKey, scopeEpoch, origin).joinToString("\u0000")
    return MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
        .take(16).joinToString("") { "%02x".format(Locale.ROOT, it) }
}

internal fun mimiUploadDeviceSupportsIdempotency(data: JSONObject?): Boolean =
    data?.opt("photo_upload_idempotency") == true

internal fun mimiUploadRetryAfter(value: String?, now: Long): Long? {
    val raw = value?.trim().orEmpty()
    if (raw.isEmpty()) return null
    raw.toLongOrNull()?.let { return now + (it.coerceIn(0L, 3_600L) * 1_000L) }
    val date = runCatching {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
            isLenient = false
        }.parse(raw)?.time
    }.getOrNull() ?: return null
    return date.coerceIn(now, now + 3_600_000L)
}

/** Reads one v2 upload response; any uncertain success stays retryable only under the same key. */
internal fun mimiUploadOutcome(status: Int, body: String?, retryAfter: String?, now: Long): MimiUploadOutcome {
    val json = body?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
    if (status in 200..299) {
        val data = json?.takeIf { it.opt("ok") == true }?.optJSONObject("data")
        val photoId = data?.opt("photo_id") as? String
        val state = data?.opt("status") as? String
        if (status == 202 && photoId != null && state != null &&
            panelPhotoId.matches(photoId) && state in setOf("pending", "approved")) {
            return MimiUploadOutcome.Accepted(MimiUploadReceipt(photoId, state))
        }
        return MimiUploadOutcome.Retry(MimiUploadIssue.Unconfirmed, uncertain = true)
    }
    val code = json?.optJSONObject("error")?.opt("code") as? String
    return when (status) {
        429, 503 -> MimiUploadOutcome.Retry(
            if (status == 429) MimiUploadIssue.RateLimited else MimiUploadIssue.TemporarilyUnavailable,
            retryAt = mimiUploadRetryAfter(retryAfter, now),
        )
        408 -> MimiUploadOutcome.Retry(MimiUploadIssue.Network)
        500, 502, 504 -> MimiUploadOutcome.Retry(MimiUploadIssue.TemporarilyUnavailable)
        401, 403 -> MimiUploadOutcome.Rejected(MimiUploadIssue.Forbidden)
        409 -> MimiUploadOutcome.Rejected(MimiUploadIssue.Conflict)
        413, 415 -> MimiUploadOutcome.Rejected(MimiUploadIssue.InvalidPhoto)
        400, 422 -> MimiUploadOutcome.Rejected(
            if (code in setOf("invalid_photo", "payload_too_large", "unsupported_media_type")) MimiUploadIssue.InvalidPhoto
            else MimiUploadIssue.Rejected,
        )
        in 500..599 -> MimiUploadOutcome.Retry(MimiUploadIssue.TemporarilyUnavailable)
        else -> MimiUploadOutcome.Rejected(MimiUploadIssue.Rejected)
    }
}
