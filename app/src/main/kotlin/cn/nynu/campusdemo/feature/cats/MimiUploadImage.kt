package cn.nynu.campusdemo.feature.cats

import cn.nynu.campusdemo.common.UploadCompressionPolicy
import cn.nynu.campusdemo.common.applyExifOrientation
import cn.nynu.campusdemo.common.encodeUploadBitmap
import cn.nynu.campusdemo.common.encodeUploadDataUrl
import cn.nynu.campusdemo.common.jpegHasNoPrivateMetadata
import cn.nynu.campusdemo.common.orientationOf
import cn.nynu.campusdemo.common.readUploadImageFromUri
import cn.nynu.campusdemo.common.stripJpegMetadataSegments
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64 as AndroidBase64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** 咪咪照片投稿压缩规则：最长边 1707px（不放大小图），Base64 前 JPEG 硬上限 1 MiB。 */
internal const val MIMI_UPLOAD_MAX_EDGE = 1_707
internal const val MIMI_UPLOAD_MAX_BYTES = 1_024 * 1_024
internal val MIMI_UPLOAD_QUALITIES: List<Int> = listOf(92, 88, 84, 80, 75, 70, 65, 60, 55)

internal val MIMI_UPLOAD_POLICY = UploadCompressionPolicy(
    maxEdge = MIMI_UPLOAD_MAX_EDGE,
    maxBytes = MIMI_UPLOAD_MAX_BYTES,
    qualities = MIMI_UPLOAD_QUALITIES,
)

/**
 * Reads one selected photo's own EXIF capture evidence before [readMimiUploadImage] re-encodes and
 * strips metadata. Never shares a result between URIs; missing timezone/GPS yields null fields.
 */
internal fun readMimiUploadCapture(context: Context, uri: Uri): MimiUploadCapture {
    if (uri.scheme != "content") return MimiUploadCapture()
    return try {
        val resolver = context.contentResolver
        val exif = resolver.openInputStream(uri)?.use { ExifInterface(it) } ?: return MimiUploadCapture()
        val blank = { value: String? -> value.isNullOrBlank() }
        // 多厂商兼容：优先原始时间，其次数字化时间，再次基础 DateTime；偏移按 Original/Digitized/OffsetTime 顺序，
        // 都没有时先用 GPS UTC 差值推导，仍不行按设备当前时区兜底。
        val time = runCatching {
            val original = listOf(
                exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED),
                exif.getAttribute(ExifInterface.TAG_DATETIME),
            ).firstOrNull { !blank(it) }
            val explicitOffset = listOf(
                exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
                exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED),
                exif.getAttribute(ExifInterface.TAG_OFFSET_TIME),
            ).firstOrNull { !blank(it) }
            val explicit = explicitOffset?.let { mimiUploadCapturedAt(original, it) }
            explicit ?: run {
                val derived = mimiUploadDerivedOffset(
                    original,
                    exif.getAttribute(ExifInterface.TAG_GPS_DATESTAMP),
                    exif.getAttribute(ExifInterface.TAG_GPS_TIMESTAMP),
                )
                val offset = derived ?: original
                    ?.trim { it <= ' ' || it == '\u0000' }
                    ?.let { mimiParseExifLocalDateTime(it) }
                    ?.let { mimiUploadDeviceOffset(it) }
                mimiUploadCapturedAt(original, offset)
            }
        }.getOrNull()
        val gps = runCatching {
            val location = FloatArray(2)
            val base = if (exif.getLatLong(location)) {
                MimiUploadGps.read(location[0].toDouble(), location[1].toDouble(), null)
            } else {
                mimiUploadGpsFromExifText(
                    exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE),
                    exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE_REF),
                    exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE),
                    exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF),
                )
            }
            base?.let { parsed ->
                val accuracy = readMimiExifAccuracyMeters(context, uri, exif)
                if (accuracy != null) parsed.copy(accuracyMeters = accuracy) else parsed
            }
        }.getOrNull()
        MimiUploadCapture(time, gps)
    } catch (_: Exception) {
        MimiUploadCapture()
    }
}

private fun readMimiExifAccuracyMeters(context: Context, uri: Uri, exif: ExifInterface): Double? {
    runCatching {
        mimiUploadParseRational(exif.getAttribute("GPSHPositioningError"))
    }.getOrNull()?.let { return it }
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(8_192)
            var total = 0
            while (total < 256 * 1_024) {
                val count = input.read(chunk)
                if (count < 0) break
                val take = minOf(count, 256 * 1_024 - total)
                out.write(chunk, 0, take)
                total += take
                if (take < count) break
            }
            mimiExifGpsHpError(out.toByteArray())
        }
    }.getOrNull()
}

/**
 * 原生投稿照片读取入口（系统选择器返回的 content URI）：
 * 读取 EXIF 方向并纠正，解码后按统一策略压缩为无元数据的 JPEG data URL；失败或超限返回 null。
 */
internal suspend fun readMimiUploadImage(
    context: Context,
    uri: Uri,
    active: () -> Boolean,
): String? = readUploadImageFromUri(context, uri, active, MIMI_UPLOAD_POLICY)

/**
 * 面板/其它内嵌图片（data URL）投稿入口：与系统选择器统一使用同一套压缩策略与方向/元数据规则。
 * 输入若已是本规则产出的合规 JPEG（≤1MiB、最长边≤1707px、无 EXIF 等额外段）则直接复用，避免二次有损压缩。
 */
internal suspend fun readMimiDataUrlUploadImage(
    data: String,
    active: () -> Boolean = { true },
): String? = withContext(Dispatchers.Default) {
    if (!active() || !mimiPanelIsImageData(data)) return@withContext null
    val raw = runCatching {
        AndroidBase64.decode(data.substringAfter(','), AndroidBase64.NO_WRAP)
    }.getOrNull() ?: return@withContext null
    if (raw.isEmpty()) return@withContext null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
    runCatching { BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds) }
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width !in 1..30_000 || height !in 1..30_000 || width.toLong() * height > 120_000_000L) {
        return@withContext null
    }
    if (raw.size in MIMI_UPLOAD_POLICY.minBytes..MIMI_UPLOAD_POLICY.maxBytes &&
        maxOf(width, height) <= MIMI_UPLOAD_POLICY.maxEdge && jpegHasNoPrivateMetadata(raw)
    ) {
        return@withContext encodeUploadDataUrl(raw)
    }
    val job = currentCoroutineContext()[kotlinx.coroutines.Job]
    val live = { job?.isActive != false && active() }
    var decoded: Bitmap? = null
    var oriented: Bitmap? = null
    try {
        val exif = runCatching { orientationOf(ExifInterface(ByteArrayInputStream(raw))) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val options = BitmapFactory.Options().apply {
            inScaled = false
            inSampleSize = 1
            while (maxOf(width, height) / inSampleSize > MIMI_UPLOAD_POLICY.maxEdge * 2) inSampleSize *= 2
        }
        decoded = runCatching { BitmapFactory.decodeByteArray(raw, 0, raw.size, options) }.getOrNull()
            ?: return@withContext null
        if (!live()) return@withContext null
        oriented = applyExifOrientation(decoded, exif)
        val encoded = encodeUploadBitmap(oriented, MIMI_UPLOAD_POLICY, live) ?: return@withContext null
        if (!live()) return@withContext null
        encodeUploadDataUrl(stripJpegMetadataSegments(encoded.bytes))
    } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } finally {
        if (oriented != null && oriented !== decoded) runCatching { oriented.recycle() }
        decoded?.let { runCatching { it.recycle() } }
    }
}
