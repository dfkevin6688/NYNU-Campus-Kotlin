package cn.nynu.campusdemo

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Compatibility-only file naming and bounded copying for public catalog thumbnails.
 * The host owns admission and the request; the app-local cache owns complete-file publication.
 */
object LegacyCatCache {
    private const val HEX = "0123456789abcdef"

    @JvmStatic
    fun fileName(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val out = CharArray(digest.size * 2 + 5)
        var i = 0
        for (byte in digest) {
            val value = byte.toInt() and 0xff
            out[i++] = HEX[value ushr 4]
            out[i++] = HEX[value and 0x0f]
        }
        for (char in ".webp") out[i++] = char
        return String(out)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun copyBody(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(16_384)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            total += count
            if (total > 4_000_000L) throw IOException("too large")
            output.write(buffer, 0, count)
        }
    }
}
