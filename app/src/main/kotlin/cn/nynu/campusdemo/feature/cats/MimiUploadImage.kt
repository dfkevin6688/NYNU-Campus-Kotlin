package cn.nynu.campusdemo.feature.cats

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64 as AndroidBase64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** 咪咪照片投稿压缩规则：最长边 1707px（不放大小图），Base64 前 JPEG 硬上限 1 MiB。 */
internal const val MIMI_UPLOAD_MAX_EDGE = 1_707
internal const val MIMI_UPLOAD_MAX_BYTES = 1_024 * 1_024
internal val MIMI_UPLOAD_QUALITIES: List<Int> = listOf(92, 88, 84, 80, 75, 70, 65, 60, 55)
internal const val UPLOAD_IMAGE_PREFIX = "data:image/jpeg;base64,"

/**
 * 一次上传图片压缩策略。咪咪投稿使用 [MIMI_UPLOAD_POLICY]（超限只降质量/缩尺寸，绝不兜底上传超限图）；
 * 反馈图片使用 [FEEDBACK_UPLOAD_POLICY] 保持原有 240 KiB 规则与行为不变。
 */
internal data class UploadCompressionPolicy(
    val maxEdge: Int,
    val maxBytes: Int,
    val qualities: List<Int>,
    val shrinkFactor: Double = 0.85,
    val minEdge: Int = 120,
    /** 最多压缩轮数；null 表示持续按比例缩小直到满足上限或达到最小边限制。 */
    val maxPasses: Int? = null,
    /** 仅反馈旧规则：最后一轮最低质量仍超限时按旧行为保留（不超过 hardMaxBytes）。 */
    val lastResortOverLimit: Boolean = false,
    val minBytes: Int = 200,
    val hardMaxBytes: Int = 5 * 1024 * 1024,
)

internal val MIMI_UPLOAD_POLICY = UploadCompressionPolicy(
    maxEdge = MIMI_UPLOAD_MAX_EDGE,
    maxBytes = MIMI_UPLOAD_MAX_BYTES,
    qualities = MIMI_UPLOAD_QUALITIES,
)

/** 反馈图片保持现有 1280px / 240 KiB / 4 轮与失败兜底行为不变。 */
internal val FEEDBACK_UPLOAD_POLICY = UploadCompressionPolicy(
    maxEdge = 1_280,
    maxBytes = 240 * 1024,
    qualities = listOf(70, 64, 58, 52, 46, 40, 34),
    maxPasses = 4,
    lastResortOverLimit = true,
)

internal class EncodedUploadJpeg(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val quality: Int,
    val pass: Int,
)

/** 首轮目标尺寸：最长边超过 maxEdge 时等比缩小，小图保持原尺寸不放大。 */
internal fun uploadInitialSize(width: Int, height: Int, maxEdge: Int): IntArray? {
    if (width <= 0 || height <= 0 || maxEdge <= 0) return null
    val longest = maxOf(width, height)
    if (longest <= maxEdge) return intArrayOf(width, height)
    val scale = maxEdge.toDouble() / longest
    return intArrayOf(
        (width * scale).roundToInt().coerceAtLeast(1),
        (height * scale).roundToInt().coerceAtLeast(1),
    )
}

/** 超限后的按比例缩小：任一边低于 minEdge 时返回 null（停止继续缩小）。 */
internal fun uploadShrunkSize(width: Int, height: Int, factor: Double, minEdge: Int): IntArray? {
    if (width <= 1 || height <= 1 || factor !in 0.0..1.0 || factor == 0.0) return null
    val nextW = (width * factor).roundToInt()
    val nextH = (height * factor).roundToInt()
    if (nextW < minEdge || nextH < minEdge) return null
    if (nextW >= width && nextH >= height) return null
    return intArrayOf(nextW, nextH)
}

/**
 * 统一的 JPEG 压缩阶梯（纯逻辑，便于单测）：
 *  - 先按最长边限制得到首轮尺寸（不放大）；
 *  - 每轮按 [UploadCompressionPolicy.qualities] 依次尝试，字节数（Base64 前）不超过 maxBytes 立即返回；
 *  - 全部质量仍超限则按 shrinkFactor 等比缩小后重新从最高质量开始；
 *  - 咪咪投稿策略不允许返回超过 maxBytes 的图片，缩到最小边仍超限时返回 null。
 */
internal fun encodeUploadJpegLadder(
    policy: UploadCompressionPolicy,
    startWidth: Int,
    startHeight: Int,
    active: () -> Boolean = { true },
    encode: (width: Int, height: Int, quality: Int) -> ByteArray?,
): EncodedUploadJpeg? {
    val initial = uploadInitialSize(startWidth, startHeight, policy.maxEdge) ?: return null
    var width = initial[0]
    var height = initial[1]
    var pass = 0
    var lastBytes: ByteArray? = null
    var lastQuality = policy.qualities.lastOrNull() ?: return null
    while (true) {
        if (!active()) return null
        for (quality in policy.qualities) {
            if (!active()) return null
            val bytes = encode(width, height, quality) ?: return null
            if (bytes.size < policy.minBytes) return null
            lastBytes = bytes
            lastQuality = quality
            if (bytes.size <= policy.maxBytes) {
                return EncodedUploadJpeg(bytes, width, height, quality, pass)
            }
            val finalPass = policy.maxPasses != null && pass == policy.maxPasses - 1
            if (policy.lastResortOverLimit && finalPass && quality == policy.qualities.last()) {
                return if (bytes.size <= policy.hardMaxBytes) {
                    EncodedUploadJpeg(bytes, width, height, quality, pass)
                } else null
            }
        }
        if (policy.maxPasses != null && pass >= policy.maxPasses - 1) return null
        val next = uploadShrunkSize(width, height, policy.shrinkFactor, policy.minEdge)
        if (next == null) {
            // 仅反馈旧规则在无法继续缩小时沿用最后一轮结果；咪咪投稿绝不返回超限图片。
            if (policy.lastResortOverLimit) {
                val kept = lastBytes
                if (kept != null && kept.size in policy.minBytes..policy.hardMaxBytes) {
                    return EncodedUploadJpeg(kept, width, height, lastQuality, pass)
                }
            }
            return null
        }
        width = next[0]
        height = next[1]
        pass++
    }
}

internal fun encodeUploadDataUrl(jpeg: ByteArray): String =
    UPLOAD_IMAGE_PREFIX + Base64.getEncoder().encodeToString(jpeg)

/**
 * 检查 JPEG 字节流是否不携带 EXIF/GPS/XMP/注释等额外元数据段：只接受 SOI、APP0(JFIF)、
 * 常规编码段与 SOS/EOI，且以 EOI 结尾。用于面板上传对已合规图片的原样复用，避免二次有损压缩。
 */
internal fun jpegHasNoPrivateMetadata(bytes: ByteArray): Boolean {
    val n = bytes.size
    if (n < 4) return false
    fun u(index: Int) = bytes[index].toInt() and 0xFF
    if (u(0) != 0xFF || u(1) != 0xD8) return false
    var end = n
    // 部分厂商编码器会在 EOI 后补 0 字节填充，允许尾随 0。
    while (end > 2 && u(end - 1) == 0x00) end--
    if (end < 4 || u(end - 2) != 0xFF || u(end - 1) != 0xD9) return false
    var i = 2
    while (i < end) {
        if (u(i) != 0xFF) return false
        while (i < end && u(i) == 0xFF) i++
        if (i >= end) return false
        val marker = u(i)
        i++
        if (marker == 0xD9) return true
        if (marker == 0x01 || marker in 0xD0..0xD7) continue
        if (marker == 0xDA) return true
        if (i + 1 >= end) return false
        val len = (u(i) shl 8) or u(i + 1)
        if (len < 2 || i + len > end) return false
        when (marker) {
            0xE0 -> Unit // APP0 JFIF 允许
            0xE2 -> if (!segmentStartsWith(bytes, i + 2, len - 2, "ICC_PROFILE\u0000")) return false
            0xEE -> if (!segmentStartsWith(bytes, i + 2, len - 2, "Adobe")) return false
            in 0xE1..0xEF, 0xFE -> return false // EXIF/XMP/其他 APPn 与 COM 注释均判定为含私有元数据
            else -> Unit
        }
        i += len
    }
    return false
}

private fun segmentStartsWith(bytes: ByteArray, offset: Int, length: Int, tag: String): Boolean {
    val expected = tag.toByteArray(Charsets.US_ASCII)
    if (length < expected.size || offset < 0 || offset + expected.size > bytes.size) return false
    for (k in expected.indices) if (bytes[offset + k] != expected[k]) return false
    return true
}

/**
 * 去掉压缩图片中的非 JFIF 段（APP1–APP15、COM），只保留 SOI/APP0 JFIF 与后续编码段、SOS/EOI。
 * 用于压缩后做一次脱敏：即使厂商编码器写入 ICC/Adobe/私有 APP 段，最终上传字节也不含任何元数据。
 * 解析异常时原样返回，再由上传队列的统一校验拦截。
 */
internal fun stripJpegMetadataSegments(bytes: ByteArray): ByteArray {
    val n = bytes.size
    if (n < 4) return bytes
    fun u(index: Int) = bytes[index].toInt() and 0xFF
    if (u(0) != 0xFF || u(1) != 0xD8) return bytes
    val out = ByteArrayOutputStream(n)
    out.write(0xFF); out.write(0xD8)
    var i = 2
    while (i < n) {
        if (u(i) != 0xFF) return bytes
        val start = i
        while (i < n && u(i) == 0xFF) i++
        if (i >= n) return bytes
        val marker = u(i)
        i++
        if (marker == 0xD9) {
            out.write(bytes, start, i - start)
            return out.toByteArray()
        }
        if (marker == 0x01 || marker in 0xD0..0xD7) {
            out.write(bytes, start, i - start)
            continue
        }
        if (marker == 0xDA) {
            out.write(bytes, start, n - start)
            return out.toByteArray()
        }
        if (i + 1 >= n) return bytes
        val len = (u(i) shl 8) or u(i + 1)
        if (len < 2 || i + len > n) return bytes
        // 只丢弃元数据段：APP1–APP15 与 COM；APP0(JFIF)、DQT、SOF、DHT、DRI 等编码必需段必须原样保留。
        if (marker != 0xFE && marker !in 0xE1..0xEF) out.write(bytes, start, i + len - start)
        i += len
    }
    return bytes
}

private fun orientationOf(source: ExifInterface): Int =
    source.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)

private fun applyExifOrientation(bitmap: Bitmap, exif: Int): Bitmap {
    val rotation = when (exif) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Matrix().apply { setScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_180 -> Matrix().apply { setRotate(180f) }
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> Matrix().apply { setScale(1f, -1f) }
        ExifInterface.ORIENTATION_TRANSPOSE -> Matrix().apply { setRotate(90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> Matrix().apply { setRotate(90f) }
        ExifInterface.ORIENTATION_TRANSVERSE -> Matrix().apply { setRotate(-90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> Matrix().apply { setRotate(-90f) }
        else -> return bitmap
    }
    return runCatching { Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, rotation, true) }
        .getOrDefault(bitmap)
}

/**
 * 使用统一策略压缩一张已解码的位图：按需缩放至目标尺寸、依次尝试质量阶梯、超限按比例缩小重试。
 * JPEG 由 Bitmap.compress 全新编码，不包含原始 EXIF/GPS 等元数据。返回的位图由调用方回收。
 */
private fun encodeUploadBitmap(
    source: Bitmap,
    policy: UploadCompressionPolicy,
    active: () -> Boolean,
): EncodedUploadJpeg? {
    var current = source
    try {
        return encodeUploadJpegLadder(policy, source.width, source.height, active) { width, height, quality ->
            if (!active()) return@encodeUploadJpegLadder null
            if (current.width != width || current.height != height) {
                val next = runCatching { Bitmap.createScaledBitmap(current, width, height, true) }.getOrNull()
                    ?: return@encodeUploadJpegLadder null
                if (next !== current) {
                    if (current !== source) runCatching { current.recycle() }
                    current = next
                }
            }
            val out = ByteArrayOutputStream()
            if (current.compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray() else null
        }
    } finally {
        if (current !== source) runCatching { current.recycle() }
    }
}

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

/** Feedback images reuse the Mimi picker pipeline but shrink harder: 1280px, ~240KB target. */
internal suspend fun readFeedbackUploadImage(
    context: Context,
    uri: Uri,
    active: () -> Boolean,
): String? = readUploadImageFromUri(context, uri, active, FEEDBACK_UPLOAD_POLICY)

private suspend fun readUploadImageFromUri(
    context: Context,
    uri: Uri,
    active: () -> Boolean,
    policy: UploadCompressionPolicy,
): String? = withContext(Dispatchers.IO) {
    if (!active() || uri.scheme != "content") return@withContext null
    val resolver = context.contentResolver
    val job = currentCoroutineContext()[kotlinx.coroutines.Job]
    val live = { job?.isActive != false && active() }
    var decoded: Bitmap? = null
    var oriented: Bitmap? = null
    try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val edge = maxOf(bounds.outWidth, bounds.outHeight)
        if (!live() || minOf(bounds.outWidth, bounds.outHeight) < 120 || edge > 12_000) return@withContext null
        val exif = try {
            resolver.openInputStream(uri)?.use { orientationOf(ExifInterface(it)) } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: java.io.IOException) { ExifInterface.ORIENTATION_NORMAL }
        currentCoroutineContext().ensureActive()
        if (!live()) return@withContext null
        val options = BitmapFactory.Options().apply {
            inScaled = false
            inSampleSize = 1
            while (edge / inSampleSize > policy.maxEdge * 2) inSampleSize *= 2
        }
        decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: return@withContext null
        if (!live()) return@withContext null
        oriented = applyExifOrientation(decoded, exif)
        val encoded = encodeUploadBitmap(oriented, policy, live) ?: return@withContext null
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
