package cn.nynu.campusdemo.feature.water

import cn.nynu.campusdemo.core.network.Http

/** Bounded HTTPS download for the login captcha image (timeouts + size cap, never cleartext). */
internal fun waterCaptchaBytes(url: String, open: (String, String, Int, Int, Map<String, String?>?) -> java.net.HttpURLConnection =
    { method, target, connectMs, readMs, headers -> Http.openPlain(method, target, connectMs, readMs, headers) },
): ByteArray? {
    if (!url.startsWith("https://")) return null
    return runCatching {
        val connection = open("GET", url, 8_000, 15_000, mapOf("Accept" to "image/*"))
        try {
            if (connection.responseCode !in 200..299) null else Http.bytes(connection, 2 * 1024 * 1024)
        } finally {
            connection.disconnect()
        }
    }.getOrNull()
}
