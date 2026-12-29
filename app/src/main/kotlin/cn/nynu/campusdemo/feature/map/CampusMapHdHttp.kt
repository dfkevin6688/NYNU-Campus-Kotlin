package cn.nynu.campusdemo.feature.map

import android.content.Context
import cn.nynu.campusdemo.CampusNetworkContract
import cn.nynu.campusdemo.feature.cats.CatInstallationBinding
import cn.nynu.campusdemo.core.network.ClientHeaders
import cn.nynu.campusdemo.core.network.Http
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection

/**
 * 高清实景下载凭据来源（G14 设备凭据版）：
 *  - 生产环境直接使用本应用既有的设备绑定 token（`bind-<64位hex>`，与咪咪设备登记相同，
 *    由 [CatInstallationBinding] 派生），以 `Authorization: Bearer <device token>` 发送；
 *  - 不发送学校账号密码、学号、学校 Cookie；本地校园账号登录状态仅作界面门槛，
 *    服务端独立按设备 token 校验（401/403 等由服务端判定）；
 *  - 调试包的可选测试注入只经 [HdHooks] 接口接入，主源码不读取任何测试凭据；
 *  - 退出/切换本地账号或需要重新登记设备时 [invalidate] 停止携带凭据，重新登录后 [reauthorize] 恢复；
 *  - 从未进入咪咪模块的用户也能通过 [ensureRegistered] 独立完成匿名设备登记，不依赖咪咪页面。
 */
internal class HdAuthTokenProvider(private val context: Context) {
    private val app = context.applicationContext

    @Volatile
    private var revoked = false

    @Volatile
    private var registeredToken: String? = null

    @Volatile
    private var lastRegisterAttemptMs: Long = 0L
    private val registerLock = Any()

    fun bearerToken(): String? {
        if (revoked) return null
        HdHooks.test.bearerToken(app)?.let { return it }
        return deviceToken(CatInstallationBinding.from(app))
    }

    /** 退出登录/切换账号/凭据失效时停止携带设备凭据，下一次请求需重新进入已登录态并恢复。 */
    fun invalidate() {
        revoked = true
    }

    /** 重新登录/回到地图页：允许再次读取设备凭据（仍需服务端逐次校验设备状态）。 */
    fun reauthorize() {
        revoked = false
    }

    /**
     * 确保本机设备绑定 token 已在服务端登记（与咪咪模块共用匿名设备登记接口 /v2/mimi/device）。
     * 地图下载不依赖咪咪页面：从未打开过咪咪的用户也能独立完成设备凭据初始化。
     * 返回 true 表示服务端确认该设备 active；网络/限流/封禁等失败返回 false，由调用方给出可读提示。
     */
    fun ensureRegistered(force: Boolean = false): Boolean {
        if (revoked) return false
        if (HdHooks.test.bearerToken(app) != null) return false // Debug 测试夹具令牌不登记真实设备
        val token = deviceToken(CatInstallationBinding.from(app)) ?: return false
        if (!force && registeredToken == token) return true
        synchronized(registerLock) {
            if (!force && registeredToken == token) return true
            val now = System.currentTimeMillis()
            if (!force && now - lastRegisterAttemptMs in 0 until REGISTER_RETRY_MS) return false
            lastRegisterAttemptMs = now
            val origin = CampusNetworkContract.origin(runCatching {
                app.getString(cn.nynu.campusdemo.R.string.campus_service_origin)
            }.getOrDefault("")) ?: return false
            val target = runCatching {
                origin.resolve(origin.path.removeSuffix("/") + "/v2/mimi/device").toString()
            }.getOrNull() ?: return false
            val payload = JSONObject().put("token", token).toString().toByteArray(Charsets.UTF_8)
            var connection: HttpURLConnection? = null
            return try {
                connection = Http.openPlain(
                    "POST", target, REGISTER_CONNECT_MS, REGISTER_READ_MS,
                    ClientHeaders.headers(app, mapOf(
                        "Content-Type" to "application/json",
                        "Accept" to "application/json",
                    )),
                )
                connection.instanceFollowRedirects = false
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(payload.size)
                connection.outputStream.use { it.write(payload) }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.use { readLimited(it, MAX_REGISTER_BYTES) } ?: ByteArray(0)
                val json = runCatching { JSONObject(body.toString(Charsets.UTF_8)) }.getOrNull()
                val active = status in 200..299 && json?.optBoolean("ok") == true &&
                    json.optJSONObject("data")?.optString("status") == "active"
                if (active) registeredToken = token
                active
            } catch (_: Exception) {
                false
            } finally {
                connection?.disconnect()
            }
        }
    }

    companion object {
        private const val REGISTER_RETRY_MS = 30_000L
        private const val REGISTER_CONNECT_MS = 8_000
        private const val REGISTER_READ_MS = 12_000
        private const val MAX_REGISTER_BYTES = 8 * 1024
        private val DEVICE_TOKEN = Regex("^bind-[a-f0-9]{64}$")

        /** 仅接受本应用标准设备绑定 token 格式，避免发送空值/畸形内容。 */
        internal fun deviceToken(binding: String): String? = binding.takeIf { DEVICE_TOKEN.matches(it) }
    }
}

/**
 * 真实 HTTPS 传输：只访问 nynuServiceOrigin 下的受控相对路径，不跟随重定向、不带 Cookie，
 * 仅附加统一客户端标识头和可选的短时 Bearer 凭据。文件下载按有界分段（默认 256 KiB）读取，
 * 每次 Range 只驻留一小段字节，不把整个高清包读进内存。
 */
internal class HdHttpTransport(
    context: Context,
    private val tokens: HdAuthTokenProvider,
    private val chunkBytes: Int = DEFAULT_CHUNK_BYTES,
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 15_000,
    /** 受控地图包路径段：高清扩展包 `oblique-hd`；基础地图包 `base`（同一传输与鉴权实现）。 */
    packSegment: String = "oblique-hd",
) : HdDownloadTransport {
    private val segment: String = packSegment.takeIf { PACK_SEGMENT.matches(it) } ?: "oblique-hd"
    private val app = context.applicationContext
    private val origin = CampusNetworkContract.origin(runCatching {
        app.getString(cn.nynu.campusdemo.R.string.campus_service_origin)
    }.getOrDefault(""))

    private fun url(path: String): String? {
        val root = origin ?: return null
        val prefix = root.path.removeSuffix("/")
        return runCatching { root.resolve(prefix + path).toString() }.getOrNull()
    }

    private fun headers(extra: Map<String, String>): Map<String, String?> =
        buildRequestHeaders(
            ClientHeaders.headers(app, emptyMap()), extra,
            CatInstallationBinding.from(app), tokens.bearerToken(),
        )

    private fun readBounded(connection: HttpURLConnection, limit: Int): ByteArray? {
        val length = connection.getHeaderField("Content-Length")?.toLongOrNull()
        if (length != null && length > limit) return null
        val stream = if (connection.responseCode >= 400) connection.errorStream else connection.inputStream
        if (stream == null) return ByteArray(0)
        return stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (out.size() + n > limit) return null
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
    }

    /**
     * 读取分段响应体：最多读取 limit 字节后停止。
     * 200/206 的 Content-Length 可能大于单段大小（例如服务端按开放式 Range 返回完整剩余内容），
     * 这属于正常的超集响应，只取本段字节即可，绝不能像元数据读取那样判为失败。
     */
    private fun readChunk(connection: HttpURLConnection, limit: Int): ByteArray {
        val stream = if (connection.responseCode >= 400) connection.errorStream else connection.inputStream
        if (stream == null) return ByteArray(0)
        return stream.use { input -> readLimited(input, limit) }
    }

    override fun fetchLatest(ifNoneMatch: String?): HdHttpResponse {
        val target = url("/v1/campus-map/$segment/latest.json") ?: return HdHttpResponse(0)
        var connection: HttpURLConnection? = null
        return try {
            val extra = LinkedHashMap<String, String>()
            extra["Accept"] = "application/json"
            extra["Cache-Control"] = "no-cache"
            if (!ifNoneMatch.isNullOrBlank()) extra["If-None-Match"] = ifNoneMatch
            connection = Http.openPlain("GET", target, connectTimeoutMs, readTimeoutMs, headers(extra))
            connection.instanceFollowRedirects = false
            val status = connection.responseCode
            // 200 读取清单 JSON；G14 错误状态读取小体积错误体（如 {"error":"hd_download_disabled"}）
            // 以区分 503 开关关闭/存储未配置、426 minVersionCode 等；任何错误响应都不会含 ZIP 字节。
            val body = when {
                status == 200 -> readBounded(connection, MAX_META_BYTES) ?: return HdHttpResponse(0)
                status >= 400 -> readBounded(connection, MAX_ERROR_BYTES) ?: ByteArray(0)
                else -> ByteArray(0)
            }
            HdHttpResponse(status, body, etag = connection.getHeaderField("ETag"))
        } catch (_: IOException) {
            HdHttpResponse(0)
        } catch (_: RuntimeException) {
            HdHttpResponse(0)
        } finally {
            connection?.disconnect()
        }
    }

    override fun fetchRange(version: String, file: String, offset: Long, ifRange: String?, totalBytes: Long): HdHttpResponse {
        if (!VERSION.matches(version) || !FILE.matches(file) || offset < 0L || totalBytes <= offset) return HdHttpResponse(0)
        val target = url("/v1/campus-map/$segment/$version/$file") ?: return HdHttpResponse(0)
        val range = rangeHeader(offset, totalBytes, chunkBytes) ?: return HdHttpResponse(0)
        var connection: HttpURLConnection? = null
        return try {
            val extra = LinkedHashMap<String, String>()
            extra["Range"] = range
            extra["Accept"] = "application/zip, application/octet-stream"
            if (!ifRange.isNullOrBlank()) extra["If-Range"] = ifRange
            connection = Http.openPlain("GET", target, connectTimeoutMs, readTimeoutMs, headers(extra))
            connection.instanceFollowRedirects = false
            val status = connection.responseCode
            val body = when {
                status == 200 || status == 206 -> readChunk(connection, chunkBytes)
                status >= 400 -> readBounded(connection, MAX_ERROR_BYTES) ?: ByteArray(0)
                else -> ByteArray(0)
            }
            val contentRange = parseContentRange(connection.getHeaderField("Content-Range"))
            HdHttpResponse(
                status = status,
                body = body,
                etag = connection.getHeaderField("ETag"),
                contentRangeStart = contentRange?.first,
                contentRangeTotal = contentRange?.second,
            )
        } catch (_: IOException) {
            HdHttpResponse(0)
        } catch (_: RuntimeException) {
            HdHttpResponse(0)
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        const val DEFAULT_CHUNK_BYTES = 256 * 1024
        const val MAX_META_BYTES = 64 * 1024
        const val MAX_ERROR_BYTES = 8 * 1024

        /**
         * 组装高清请求头（纯函数便于本地单测）：统一客户端标识 + 请求专属头 +
         * 设备凭据 `Authorization: Bearer <device token>`（与 X-NYNU-Binding 同一绑定值）。
         * 绝不附加学校账号密码、学号、学校 Cookie；也不接受调用方注入 Authorization/Cookie 覆盖。
         */
        internal fun buildRequestHeaders(
            baseHeaders: Map<String, String?>,
            extra: Map<String, String>,
            binding: String?,
            bearerToken: String?,
        ): Map<String, String?> {
            val out = LinkedHashMap<String, String?>()
            out.putAll(baseHeaders)
            for ((key, value) in extra) {
                if (key.equals("Authorization", ignoreCase = true) || key.equals("Cookie", ignoreCase = true)) continue
                out[key] = value
            }
            if (!binding.isNullOrBlank()) out["X-NYNU-Binding"] = binding
            if (tokenValid(bearerToken)) out["Authorization"] = "Bearer $bearerToken"
            return out
        }

        private fun tokenValid(token: String?): Boolean =
            !token.isNullOrBlank() && !token.contains('\n') && !token.contains('\r')
        private val PACK_SEGMENT = Regex("^[a-z][a-z-]{1,31}$")
        private val VERSION = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
        private val FILE = Regex("^[A-Za-z0-9._-]{1,96}$")
        private val CONTENT_RANGE = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)

        /**
         * 构造显式闭合的分段 Range 头（`bytes=start-end`，最多 chunkBytes 字节）：
         * 不依赖服务端对开放式 Range 的分段策略，响应 Content-Length 有界。
         */
        internal fun rangeHeader(offset: Long, totalBytes: Long, chunkBytes: Int = DEFAULT_CHUNK_BYTES): String? {
            if (offset < 0L || chunkBytes <= 0 || totalBytes <= offset) return null
            val end = minOf(offset + chunkBytes - 1L, totalBytes - 1L)
            return "bytes=$offset-$end"
        }

        /** 解析 `Content-Range: bytes start-end/total`，仅接受单个区间；total 为 * 时返回 null。 */
        internal fun parseContentRange(header: String?): Pair<Long, Long>? {
            val m = CONTENT_RANGE.matchEntire(header?.trim().orEmpty()) ?: return null
            val start = m.groupValues[1].toLongOrNull() ?: return null
            val end = m.groupValues[2].toLongOrNull() ?: return null
            val total = m.groupValues[3].toLongOrNull() ?: return null
            if (start < 0 || end < start || total <= end) return null
            return start to total
        }
    }
}

/** 从输入流读取最多 limit 字节后停止（不会因响应体更大而失败）。 */
internal fun readLimited(input: InputStream, limit: Int): ByteArray {
    val out = ByteArrayOutputStream(minOf(limit, 64 * 1024))
    val buffer = ByteArray(8192)
    var remaining = limit
    while (remaining > 0) {
        val n = input.read(buffer, 0, minOf(buffer.size, remaining))
        if (n < 0) break
        out.write(buffer, 0, n)
        remaining -= n
    }
    return out.toByteArray()
}
