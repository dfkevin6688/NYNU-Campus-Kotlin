package cn.nynu.campusdemo.core.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import cn.nynu.campusdemo.core.network.HttpStatusFailure

/**
 * Shared classification for read-path failures. Callers may keep their existing state machine;
 * this only guarantees that user-facing text never echoes raw exception class names/messages and
 * that timeout, offline, auth-expiry, rate-limit and malformed replies are distinguishable.
 */
enum class RequestFailureKind {
    CANCELLED,
    OFFLINE,
    TIMEOUT,
    DNS,
    AUTH_EXPIRED,
    RATE_LIMITED,
    HTML_LOGIN,
    EMPTY_RESPONSE,
    INVALID_RESPONSE,
    SERVER_ERROR,
    UNAVAILABLE,
}

object RequestFailures {
    fun classify(error: Throwable): RequestFailureKind = when (error) {
        is CancellationException -> RequestFailureKind.CANCELLED
        is SocketTimeoutException -> RequestFailureKind.TIMEOUT
        is UnknownHostException -> RequestFailureKind.DNS
        is ConnectException, is NoRouteToHostException -> RequestFailureKind.OFFLINE
        is HttpStatusFailure -> classifyStatus(error.statusCode)
        is JSONException -> RequestFailureKind.INVALID_RESPONSE
        is SSLException -> RequestFailureKind.UNAVAILABLE
        is InterruptedIOException -> RequestFailureKind.TIMEOUT
        is IOException -> RequestFailureKind.OFFLINE
        else -> RequestFailureKind.UNAVAILABLE
    }

    fun classifyStatus(status: Int): RequestFailureKind = when (status) {
        401, 403 -> RequestFailureKind.AUTH_EXPIRED
        404 -> RequestFailureKind.EMPTY_RESPONSE
        408 -> RequestFailureKind.TIMEOUT
        429 -> RequestFailureKind.RATE_LIMITED
        in 500..599 -> RequestFailureKind.SERVER_ERROR
        else -> RequestFailureKind.UNAVAILABLE
    }

    /**
     * Detects the two failure shapes that look like HTTP 200 but carry no usable JSON:
     * an HTML login/error page or an empty body. Returns null when the body is not one of them.
     */
    fun classifyUnexpectedBody(contentType: String?, body: String?): RequestFailureKind? {
        val type = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        val text = body?.trimStart().orEmpty()
        if (type == "text/html" || text.startsWith("<html", ignoreCase = true) ||
            text.startsWith("<!doctype html", ignoreCase = true)) {
            return RequestFailureKind.HTML_LOGIN
        }
        if (text.isEmpty()) return RequestFailureKind.EMPTY_RESPONSE
        return null
    }

    fun isRetryable(kind: RequestFailureKind): Boolean = when (kind) {
        RequestFailureKind.TIMEOUT, RequestFailureKind.DNS, RequestFailureKind.OFFLINE,
        RequestFailureKind.RATE_LIMITED, RequestFailureKind.SERVER_ERROR -> true
        else -> false
    }

    fun message(kind: RequestFailureKind): String = when (kind) {
        RequestFailureKind.CANCELLED -> ""
        RequestFailureKind.OFFLINE -> "网络不可用，请检查网络连接后重试"
        RequestFailureKind.TIMEOUT -> "请求超时，请检查网络后重试"
        RequestFailureKind.DNS -> "无法连接服务器，请检查网络后重试"
        RequestFailureKind.AUTH_EXPIRED -> "登录状态已失效，请重新登录"
        RequestFailureKind.RATE_LIMITED -> "操作过于频繁，请稍后再试"
        RequestFailureKind.HTML_LOGIN -> "登录状态已失效，请重新登录"
        RequestFailureKind.EMPTY_RESPONSE -> "暂无数据"
        RequestFailureKind.INVALID_RESPONSE -> "服务器返回的数据无法识别"
        RequestFailureKind.SERVER_ERROR -> "服务暂不可用，请稍后重试"
        RequestFailureKind.UNAVAILABLE -> "服务暂不可用，请稍后重试"
    }

    fun message(error: Throwable): String = message(classify(error)).ifEmpty { "服务暂不可用，请稍后重试" }
}
