package cn.nynu.campusdemo.feature.library

import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import cn.nynu.campusdemo.common.AnonymousReadPlan
import cn.nynu.campusdemo.core.network.Http
import cn.nynu.campusdemo.core.request.SingleFlight
import cn.nynu.campusdemo.common.planAnonymousRead

internal enum class CatalogueRoute(val path: String, val verb: String) {
    Group("/find/homePage/getGroupCode", "POST"),
    Search("/find/unify/search", "POST"),
    Items("/find/physical/groupitems", "POST"),
    Covers("/find/unify/getPItemAndOnShelfCountAndDuxiuImageUrl", "POST"),
    Locations("/find/groupResource/dict", "GET")
}

internal object CatalogueHttp {
    private const val ORIGIN = "https://mfindnynu.libsp.cn"
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 13; Pixel 6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private val publicRoutes = CatalogueRoute.entries.associate { it.path to it.verb }

    fun request(path: String, group: String, body: JSONObject?): JSONObject {
        // The library mobile site issues a sticky `route` cookie; the covers endpoint rejects
        // cookie-less requests (errCode 9999). HttpURLConnection on Android drops that second
        // Set-Cookie header, so catalogue reads use OkHttp with a small in-memory cookie jar.
        val plan = planAnonymousRead(ORIGIN, path, body != null, group, publicRoutes, USER_AGENT)
        val attempts = if (body == null || Http.retryablePost(plan.url)) 2 else 1
        var lastError: IOException? = null
        for (attempt in 1..attempts) {
            try {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("interrupted")
                val request = Request.Builder().url(plan.url).apply {
                    for ((key, value) in plan.headers) if (value != null) header(key, value)
                    if (body != null) post(body.toString().toRequestBody("application/json;charset=UTF-8".toMediaType()))
                }.build()
                client.newCall(request).execute().use { response ->
                    if (response.code >= 400) throw Http.HttpStatusException(response.code)
                    val text = response.body?.string().orEmpty()
                    if (text.length > 768 * 1024) throw IOException("Catalogue unavailable")
                    return JSONObject(text)
                }
            } catch (e: IOException) {
                lastError = e
                if (attempt == attempts || e is Http.HttpStatusException ||
                    (e is java.io.InterruptedIOException && e !is java.net.SocketTimeoutException)) throw e
            }
        }
        throw lastError ?: IOException("Catalogue unavailable")
    }

    /**
     * Cancellation-aware catalogue read. OkHttp's blocking execute() ignores coroutine
     * cancellation; this variant enqueues the call so a page leaving cancels the socket and
     * releases the response body immediately. Retry policy is identical to [request].
     *
     * Catalogue endpoints are anonymous and cookie-only (no account credentials), so identical
     * concurrent reads are coalesced by route and exact body. The returned JSON is read-only to
     * callers; cancellation of the last waiter cancels the underlying OkHttp call.
     */
    suspend fun requestCancellable(path: String, group: String, body: JSONObject?): JSONObject {
        val key = "anon|$path|$group|${body?.toString().orEmpty()}"
        return sharedReads.run(key) { requestOnce(path, group, body) }.getOrThrow()
    }

    private val sharedReads = SingleFlight<String, JSONObject>(
        CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.IO),
    )

    private suspend fun requestOnce(path: String, group: String, body: JSONObject?): JSONObject {
        val plan = planAnonymousRead(ORIGIN, path, body != null, group, publicRoutes, USER_AGENT)
        val attempts = if (body == null || Http.retryablePost(plan.url)) 2 else 1
        var lastError: IOException? = null
        for (attempt in 1..attempts) {
            try {
                currentCoroutineContext().ensureActive()
                return awaitCall(plan, body)
            } catch (e: IOException) {
                lastError = e
                if (attempt == attempts || e is Http.HttpStatusException ||
                    (e is java.io.InterruptedIOException && e !is java.net.SocketTimeoutException)) throw e
                currentCoroutineContext().ensureActive()
            }
        }
        throw lastError ?: IOException("Catalogue unavailable")
    }

    private suspend fun awaitCall(plan: AnonymousReadPlan, body: JSONObject?): JSONObject =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(plan.url).apply {
                for ((key, value) in plan.headers) if (value != null) header(key, value)
                if (body != null) post(body.toString().toRequestBody("application/json;charset=UTF-8".toMediaType()))
            }.build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWith(Result.failure(e))
                }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    val result = runCatching {
                        response.use { r ->
                            if (r.code >= 400) throw Http.HttpStatusException(r.code)
                            val text = r.body?.string().orEmpty()
                            if (text.length > 768 * 1024) throw IOException("Catalogue unavailable")
                            JSONObject(text)
                        }
                    }
                    if (continuation.isActive) continuation.resumeWith(result)
                }
            })
        }

    suspend fun queryCancellable(client: CatalogueClient, op: String, params: String?): JSONObject =
        client.queryAsync(op, params, ::requestCancellable)

    private val cookies = java.util.concurrent.ConcurrentHashMap<String, String>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookieList: List<Cookie>) {
                for (cookie in cookieList) cookies[cookie.name] = cookie.value
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> =
                cookies.map { (name, value) ->
                    Cookie.Builder().hostOnlyDomain("mfindnynu.libsp.cn").path("/").name(name).value(value).build()
                }
        })
        .build()

    internal fun request(
        path: String, group: String, body: JSONObject?,
        connect: (AnonymousReadPlan) -> java.net.HttpURLConnection
    ): JSONObject {
        val plan = planAnonymousRead(ORIGIN, path, body != null, group, publicRoutes, USER_AGENT)
        if (body != null && Http.retryablePost(plan.url)) {
            // Retain the existing initialization retry policy, with the same anonymous request each time.
            return JSONObject(Http.request(plan.url, body.toString()) { method ->
                check(method == plan.method)
                connect(plan)
            })
        }
        val connection = connect(plan)
        try {
            if (body != null) Http.writeJson(connection, body.toString())
            if (connection.responseCode != 200) throw IOException("Catalogue unavailable")
            return JSONObject(Http.text(connection))
        } finally {
            connection.disconnect()
        }
    }
}
