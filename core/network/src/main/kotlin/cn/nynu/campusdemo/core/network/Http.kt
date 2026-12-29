package cn.nynu.campusdemo.core.network

import android.webkit.CookieManager
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL

/** Shared transport only. Business callers still choose routes, credentials and response schemas. */
object Http {
    const val CONNECT_TIMEOUT = 8000
    const val READ_TIMEOUT = 15000
    const val MAX_BYTES = 4 * 1024 * 1024

    @JvmStatic @Throws(IOException::class)
    fun open(method: String, url: String, headers: Map<String, String?>?) =
        open(method, url, CONNECT_TIMEOUT, READ_TIMEOUT, headers)

    @JvmStatic @Throws(IOException::class)
    fun open(method: String, url: String, connectMs: Int, readMs: Int, headers: Map<String, String?>?) =
        configure(connection(url), method, connectMs, readMs, headers) { cookiesFor(url) }

    /** Static resources must not inherit the WebView session. */
    @JvmStatic @Throws(IOException::class)
    fun openPlain(method: String, url: String, connectMs: Int, readMs: Int, headers: Map<String, String?>?) =
        configure(connection(url), method, connectMs, readMs, headers)

    private fun connection(url: String) = URL(url).openConnection() as HttpURLConnection

    fun configure(
        connection: HttpURLConnection,
        method: String,
        connectMs: Int,
        readMs: Int,
        headers: Map<String, String?>?,
        cookie: (() -> String)? = null
    ): HttpURLConnection {
        try {
            connection.requestMethod = method
            connection.connectTimeout = connectMs
            connection.readTimeout = readMs
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            headers?.forEach { (key, value) ->
                if (value != null) connection.setRequestProperty(key, value)
            }
            val supplied = headers.orEmpty().any { it.key.equals("Cookie", true) && it.value != null }
            if (cookie != null && !supplied && connection.getRequestProperty("Cookie") == null) {
                val value = cookie()
                if (value.isNotEmpty()) connection.setRequestProperty("Cookie", value)
            }
            return connection
        } catch (e: Exception) {
            connection.disconnect()
            throw e
        }
    }

    @JvmStatic fun cookiesFor(url: String): String = try {
        CookieManager.getInstance().getCookie(url).orEmpty()
    } catch (_: RuntimeException) { "" }

    @JvmStatic @Throws(IOException::class)
    fun writeBody(connection: HttpURLConnection, body: ByteArray) {
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(body.size)
        connection.outputStream.use { it.write(body) }
    }

    @JvmStatic @Throws(IOException::class)
    fun writeJson(connection: HttpURLConnection, json: String) {
        connection.setRequestProperty("Content-Type", "application/json;charset=UTF-8")
        writeBody(connection, json.toByteArray(Charsets.UTF_8))
    }

    private class OversizedBody : IOException("response too large")

    /** Raw callers inspect error JSON themselves, without turning status codes into retries. */
    @JvmStatic @Throws(IOException::class)
    fun text(connection: HttpURLConnection): String = bytes(connection, MAX_BYTES).toString(Charsets.UTF_8)

    /** Bounded binary body read (same error-stream rule and size guard as [text]). */
    @JvmStatic @Throws(IOException::class)
    fun bytes(connection: HttpURLConnection, maxBytes: Int = MAX_BYTES): ByteArray {
        val stream = if (connection.responseCode >= 400) connection.errorStream else connection.inputStream
        if (stream == null) return ByteArray(0)
        return stream.use {
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val count = it.read(chunk)
                if (count < 0) break
                if (count > maxBytes - buffer.size()) throw OversizedBody()
                buffer.write(chunk, 0, count)
            }
            buffer.toByteArray()
        }
    }

    // A substring in the query, fragment or a longer operation name must not authorize a replay.
    private val readOnlyPaths = setOf(
        "/find/homePage/getGroupCode",
        "/find/loanInfo/loanList",
        "/find/loanInfo/loanHistoryList",
        "/execCardMethod/8093480480929783/CUS_CARD_ZZFW",
        "/v1/update",
        "/v1/cats/catalog",
        "/v1/cats/updates"
    )

    @JvmStatic fun retryablePost(url: String?): Boolean {
        if (url == null) return false
        return try {
            val endpoint = URI(url)
            endpoint.scheme == "https" && endpoint.host != null && endpoint.rawUserInfo == null &&
                endpoint.rawPath in readOnlyPaths
        } catch (_: URISyntaxException) { false }
    }

    class HttpStatusException(@JvmField val code: Int) : IOException("http $code"), HttpStatusFailure { override val statusCode: Int get() = code }

    @JvmStatic @Throws(IOException::class)
    fun getText(url: String, headers: Map<String, String?>?) =
        request(url, null) { method -> open(method, url, headers) }

    @JvmStatic @Throws(IOException::class)
    fun postText(url: String, json: String, headers: Map<String, String?>?) =
        request(url, json) { method -> open(method, url, headers) }

    /** At most one retry for GET or confirmed read-only POST. Never replay a rejected write. */
    fun request(url: String, json: String?, connect: (String) -> HttpURLConnection): String {
        val attempts = if (json == null || retryablePost(url)) 2 else 1
        for (attempt in 1..attempts) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("interrupted")
            var connection: HttpURLConnection? = null
            try {
                connection = connect(if (json == null) "GET" else "POST")
                if (json != null) writeJson(connection, json)
                val code = connection.responseCode
                if (code >= 400) throw HttpStatusException(code)
                return text(connection)
            } catch (error: IOException) {
                if (attempt == attempts || error is HttpStatusException || error is OversizedBody ||
                    (error is InterruptedIOException && error !is SocketTimeoutException)) throw error
            } finally {
                connection?.disconnect()
            }
        }
        throw IOException("request failed")
    }
}
