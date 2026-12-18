package cn.nynu.campusdemo

import java.net.HttpURLConnection
import java.net.URLEncoder
import org.json.JSONObject

/** Ordinary HTTP mechanics only. Caller chooses the connection, address, headers and response policy. */
internal object IlifeStandardHttp {
    fun interface ReadResponse {
        @Throws(Exception::class)
        fun read(connection: HttpURLConnection): JSONObject
    }

    @JvmStatic @Throws(Exception::class)
    fun querySuffix(path: String?, query: Map<String, String>?): String {
        if (query.isNullOrEmpty()) return ""
        var separator = if (path!!.contains('?')) '&' else '?'
        return buildString {
            for ((key, value) in query) {
                append(separator)
                append(URLEncoder.encode(key, Charsets.UTF_8.name()))
                append('=')
                append(URLEncoder.encode(value, Charsets.UTF_8.name()))
                separator = '&'
            }
        }
    }

    @JvmStatic @Throws(Exception::class)
    fun receive(connection: HttpURLConnection, response: ReadResponse): JSONObject =
        using(connection) {
            connection.requestMethod = "GET"
            response.read(connection)
        }

    @JvmStatic @Throws(Exception::class)
    fun sendJson(connection: HttpURLConnection, body: JSONObject?, response: ReadResponse): JSONObject =
        using(connection) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val bytes = (body?.toString() ?: "").toByteArray(Charsets.UTF_8)
            connection.outputStream.use { it.write(bytes) }
            response.read(connection)
        }

    private inline fun using(connection: HttpURLConnection, block: () -> JSONObject): JSONObject =
        try {
            block()
        } finally {
            connection.disconnect()
        }
}
