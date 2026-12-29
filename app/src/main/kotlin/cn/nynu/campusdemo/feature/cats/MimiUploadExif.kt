package cn.nynu.campusdemo.feature.cats

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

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
