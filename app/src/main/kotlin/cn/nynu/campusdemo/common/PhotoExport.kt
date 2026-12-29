package cn.nynu.campusdemo.common

import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.CancellationException

private const val photoHeader = "data:image/jpeg;base64,"

internal fun decodePhotoExport(
    raw: String?,
    minBytes: Int = 1024,
    maxBytes: Int = 12 * 1024 * 1024,
): ByteArray? {
    if (raw == null || !raw.startsWith(photoHeader)) return null
    val limit = ((maxBytes.toLong() + 2) / 3) * 4
    if (raw.length.toLong() > photoHeader.length + limit) return null
    val data = try { Base64.getDecoder().decode(raw.substring(photoHeader.length)) }
        catch (_: IllegalArgumentException) { return null }
    return validatePhotoExportBytes(data, minBytes, maxBytes)
}

internal fun validatePhotoExportBytes(
    data: ByteArray,
    minBytes: Int = 1024,
    maxBytes: Int = 12 * 1024 * 1024,
): ByteArray? {
    if (data.size !in minBytes..maxBytes || data.size < 3) return null
    if (data[0] != 0xff.toByte() || data[1] != 0xd8.toByte() || data[2] != 0xff.toByte()) return null
    return data
}

internal fun photoExportName(raw: String): String {
    // Leave UTF-8 room for the older Files path's duplicate suffix and extension.
    val limited = raw.take(512)
    val sanitized = buildString {
        var offset = 0
        while (offset < limited.length) {
            val cp = limited.codePointAt(offset)
            offset += Character.charCount(cp)
            val type = Character.getType(cp)
            if (type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() ||
                type == Character.SURROGATE.toInt() || Character.isWhitespace(cp) ||
                cp <= Char.MAX_VALUE.code && cp.toChar() in "\\/:*?\"<>|") append('_')
            else appendCodePoint(cp)
        }
    }.trimEnd('.', '_', ' ')
    var base = sanitized
    while (base.endsWith(".jpg", ignoreCase = true)) base = base.dropLast(4).trimEnd('.', '_', ' ')
    base = base.trimStart('.', '_', ' ')
    val name = buildString {
        var offset = 0
        var used = 0
        while (offset < base.length) {
            val cp = base.codePointAt(offset)
            val size = when {
                cp <= 0x7f -> 1
                cp <= 0x7ff -> 2
                cp <= 0xffff -> 3
                else -> 4
            }
            if (used + size > 216) break
            used += size
            offset += Character.charCount(cp)
            appendCodePoint(cp)
        }
    }.trimEnd('.', '_', ' ')
    return name.ifEmpty { "猫咪" } + ".jpg"
}

internal interface PendingPhotoExport {
    fun output(): OutputStream?
    fun publish(): Boolean
    fun discard()
}

/** Until commit succeeds, also discard open/close failures and any lease invalidation. */
internal fun writePhotoExport(
    jpeg: ByteArray,
    active: () -> Boolean,
    commit: (() -> Boolean) -> Boolean,
    open: () -> PendingPhotoExport?,
): Boolean {
    if (!active()) return false
    var pending: PendingPhotoExport? = null
    var published = false
    return try {
        val handle = open() ?: return false
        pending = handle
        val out = handle.output() ?: return false
        out.use { it.write(jpeg) }
        val accepted = commit { handle.publish().also { published = it } }
        accepted && published
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    } finally {
        if (!published) try { pending?.discard() } catch (_: Exception) {
            // Always preserve the original failure. No publish or storage retry.
        }
    }
}
