package cn.nynu.campusdemo.feature.library

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Read up to the original limit, without keeping an oversized response. Caller closes the body. */
internal fun readLibraryResource(body: InputStream): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = body.read(buffer)
        if (read == -1) return out.toByteArray()
        if (read > LibraryBrowserRules.MAX_CAS_RESOURCE_BYTES - out.size()) return null
        out.write(buffer, 0, read)
    }
}
