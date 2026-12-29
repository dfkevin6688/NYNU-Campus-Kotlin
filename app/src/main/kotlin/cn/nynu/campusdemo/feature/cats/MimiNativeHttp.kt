package cn.nynu.campusdemo.feature.cats

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.util.Base64
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.core.request.CallScope
import cn.nynu.campusdemo.CampusNetworkContract
import cn.nynu.campusdemo.core.network.Http
import cn.nynu.campusdemo.core.network.RequestFailures

internal enum class MimiNativeProtocol { LegacyV1, StagedV2 }

/** The only Mimi business routes reachable from the native HTTP client. */
internal enum class MimiNativeOperation(
    val alternate: String,
    val legacy: String,
    val fields: Set<String> = emptySet(),
    val required: Set<String> = emptySet(),
    val mayWrite: Boolean = false,
) {
    Device("device", "device", setOf("code", "legacy_token"), mayWrite = true),
    Catalogue("catalog", "catCatalog", setOf("cover_ids")),
    Updates("updates", "catUpdates", setOf("known", "version", "sightings_cat_id")),
    Detail("detail", "catCatalog", setOf("cat_id"), setOf("cat_id")),
    Sightings("sightings", "catCatalog", setOf("cat_id", "limit", "cursor", "sightings_version"), setOf("cat_id")),
    Gallery("gallery", "catGallery", setOf("cat_id", "before", "limit", "revision"), setOf("cat_id")),
    Ranking("ranking", "catRanking"),
    Vote("vote", "catVote", setOf("cat_id", "cat_name", "votes", "cancel"), setOf("cat_id"), true),
    Original("photo/original", "catPhoto", setOf("photo_id"), setOf("photo_id")),
    Preview("photo/preview", "catPreview", setOf("photo_id"), setOf("photo_id")),
    Upload("photos", "catUpload", setOf("cat_id", "cat_name", "image", "caption", "raw", "direct", "marks",
        "unknown_cats"), setOf("image"), true),
    Submissions("submissions", "catSubmissions"),
    CancelSubmission("photo/cancel", "catCancelSubmission", setOf("photo_id"), setOf("photo_id"), true),
    Tag("photo/tag", "catTag", setOf("photo_id", "cat_id", "mark"), setOf("photo_id", "cat_id"), true),
    Like("photo/like", "catLike", setOf("photo_id", "liked", "previous_liked"), setOf("photo_id", "liked"), true),
    Note("note", "catNote", setOf("cat_id", "cat_name", "text"), setOf("cat_id", "text"), true),
    Appeal("appeals", "catAppeal", setOf("target_type", "target_id", "reason_type", "detail", "contact",
        "suggest_name", "suggest_status", "cat_id"), setOf("target_type", "target_id", "reason_type"), true),
    CancelAppeal("appeals/cancel", "catAppealCancel", setOf("ticket"), setOf("ticket"), true),
    ReviewNext("review/next", "reviewNext", setOf("kind", "viewed"), setOf("kind")),
    ReviewReferences("review/references", "reviewReferences", setOf("task_id", "offset"), setOf("task_id")),
    ReviewVote("review/vote", "reviewVote", setOf("task_id", "vote"), setOf("task_id", "vote"), true),
    AdminCat("admin/cat", "catAdmin", setOf("action", "cat_id", "name", "status", "note"), setOf("action"), true),
    AdminIdentities("admin/photo/identities", "catManageIdentities", setOf("photo_id", "cat_ids", "unknown_cats",
        "version"), setOf("photo_id")),
    AdminDelete("admin/photo/delete", "catDelete", setOf("photo_id", "cat_id"), setOf("photo_id"), true),
    AdminCover("admin/cover", "catCover", setOf("cat_id", "image"), setOf("cat_id", "image"), true);

    val media get() = this == Original || this == Preview
    val large get() = this == Upload || this == AdminCover
}

internal sealed interface MimiNativeReply {
    data class Json(val data: JSONObject) : MimiNativeReply
    /** A private response. Keep in memory for the accepted view, never put in the public cache. */
    class Media(val bytes: ByteArray, val mimeType: String) : MimiNativeReply
    data class Failure(val code: String, val message: String, val status: Int? = null) : MimiNativeReply
}

internal data class MimiNativeDevice(val code: String, val role: String, val status: String) {
    val admin get() = status == "active" && role == "admin"

    companion object {
        fun read(data: JSONObject): MimiNativeDevice? {
            val code = (data.opt("code") as? String)?.takeIf(Regex("[A-Z2-9]{3}-[A-Z2-9]{3}")::matches)
                ?: return null
            val role = (data.opt("role") as? String)?.takeIf { it in setOf("user", "reviewer", "admin") }
                ?: return null
            val status = (data.opt("status") as? String)?.takeIf { it in setOf("active", "blocked") }
                ?: return null
            return MimiNativeDevice(code, role, status)
        }
    }
}

internal data class MimiNativeLike(val photoId: String, val liked: Boolean, val likes: Long) {
    companion object {
        fun read(data: JSONObject, expectedPhoto: String): MimiNativeLike? {
            if (!MimiNativeHttp.isPhotoId(expectedPhoto) || data.opt("photo_id") != expectedPhoto) return null
            val liked = data.opt("liked") as? Boolean ?: return null
            val count = when (val n = data.opt("likes")) {
                is Int -> n.toLong()
                is Long -> n
                else -> return null
            }
            return count.takeIf { it in 0..9_007_199_254_740_991L }
                ?.let { MimiNativeLike(expectedPhoto, liked, it) }
        }
    }
}

internal object MimiNativeHttp {
    // HTTP dispatch takes only these fixed targets relative to the existing trusted HTTPS origin.
    class Request(
        val operation: MimiNativeOperation,
        val protocol: MimiNativeProtocol,
        val path: String,
        val body: ByteArray,
        val detailId: String?,
        val extraHeaders: Map<String, String>,
        val mutation: Boolean,
        val identityMigration: Boolean,
    )

    private val bindingFormat = Regex("bind-[a-f0-9]{64}")
    private val photoId = Regex("[a-f0-9]{32}")
    private val catId = Regex("[A-Za-z0-9_-]{1,64}")
    private val opaqueToken = Regex("[A-Za-z0-9_-]{16,128}")
    private const val JSON_REQUEST_MAX = 24_000
    private const val LARGE_REQUEST_MAX = 7 * 1024 * 1024
    private const val MAX_MEDIA = 8 * 1024 * 1024
    private const val MAX_JSON = 8 * 1024 * 1024
    private const val MAX_ERROR = 4_096
    private val idempotencyKey = Regex("[A-Za-z0-9._-]{16,128}")
    private val areas = setOf("east", "central", "west")
    private const val MAX_SIGHTINGS = 100
    private const val MEDIA_JSON_LIMIT = ((MAX_MEDIA + 2) / 3) * 4 + 512

    fun isPhotoId(value: String) = photoId.matches(value)
    fun identityMigrationConfirmed(device: JSONObject) = device.opt("identity_migrated") == true

    private fun envelope(binding: String, payload: JSONObject) = JSONObject().apply {
        for (key in payload.keys()) put(key, payload.get(key))
        put("token", binding)
    }

    internal fun fitsOrdinaryRequest(binding: String, payload: JSONObject): Boolean {
        val raw = envelope(binding, payload).toString()
        return raw.length <= JSON_REQUEST_MAX && raw.toByteArray(Charsets.UTF_8).size <= JSON_REQUEST_MAX
    }

    fun prepare(
        operation: MimiNativeOperation,
        binding: String,
        payload: JSONObject,
        protocol: MimiNativeProtocol = MimiNativeProtocol.LegacyV1,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Request? = runCatching {
        if (extraHeaders.keys.any { it != "Idempotency-Key" } ||
            extraHeaders["Idempotency-Key"]?.let { !idempotencyKey.matches(it) } == true) return null
        if (extraHeaders.isNotEmpty() &&
            (operation != MimiNativeOperation.Upload || protocol != MimiNativeProtocol.StagedV2)) return null
        if (!bindingFormat.matches(binding)) return null
        if (payload.keys().asSequence().any { it !in operation.fields } ||
            operation.required.any { !payload.has(it) || payload.isNull(it) }) return null
        val body = envelope(binding, payload)
        val identityMigration = body.has("legacy_token")
        if (identityMigration) {
            val older = body.opt("legacy_token") as? String ?: return null
            if (!opaqueToken.matches(older) || older == binding) return null
            // Legacy registration moves only the device row, not its history. The guarded field
            // is rejected by older strict v2 servers before registration and cannot be supplied by callers.
            if (protocol != MimiNativeProtocol.StagedV2) return null
            body.put("identity_migration", "preserve_history_v1")
        }
        for (key in listOf("photo_id", "task_id")) {
            if (body.has(key) && (body.opt(key) as? String)?.matches(photoId) != true) return null
        }
        if (body.has("cat_id") && !body.isNull("cat_id")) {
            val id = body.opt("cat_id") as? String ?: return null
            if (!catId.matches(id) && !(id.isEmpty() && operation in
                        setOf(MimiNativeOperation.Upload, MimiNativeOperation.AdminCat))) return null
        }
        if (body.has("sightings_cat_id")) {
            // Only the staged v2 updates request may ask for one cat's sightings version.
            if (operation != MimiNativeOperation.Updates || protocol != MimiNativeProtocol.StagedV2) return null
            val id = body.opt("sightings_cat_id") as? String ?: return null
            if (!catId.matches(id)) return null
        }
        // No request is dispatched from caller-supplied token, path, auth, or retry choices.
        val detail = if (operation == MimiNativeOperation.Detail) body.getString("cat_id") else null
        if (operation == MimiNativeOperation.Like) {
            val desired = body.opt("liked") as? Boolean ?: return null
            val previous = body.remove("previous_liked")
            if (previous != null && previous !is Boolean) return null
            if (protocol == MimiNativeProtocol.LegacyV1) {
                // v1 is a toggle, not set-state; require evidence of the opposite rendered state.
                if (previous !is Boolean || previous == desired) return null
                body.remove("liked")
            }
        }
        if (operation == MimiNativeOperation.AdminDelete && body.has("cat_id") && body.isNull("cat_id")) {
            // Only explicit omission means delete the whole photo; null cannot silently widen scope.
            return null
        }
        if (operation == MimiNativeOperation.AdminIdentities && body.has("cat_ids") && body.isNull("cat_ids"))
            return null
        if (operation == MimiNativeOperation.Sightings) {
            val limit = if (body.has("limit")) body.opt("limit") as? Int ?: return null else 20
            if (limit !in 1..MAX_SIGHTINGS) return null
            // 首屏只带 sightings_version（无 cursor）是合法请求：服务端按版本差异返回 reset。
            // cursor 仍然必须与版本成对出现。
            if (body.has("cursor") && !body.has("sightings_version")) return null
            for (key in listOf("cursor", "sightings_version")) if (body.has(key) &&
                ((body.opt(key) as? String)?.takeIf { it.isNotBlank() && it.length in 1..512 } == null)) return null
        }
        if (operation == MimiNativeOperation.AdminIdentities && body.has("cat_ids") &&
            (body.opt("version") as? String)?.matches(Regex("[a-f0-9]{24}")) != true) return null
        if (operation == MimiNativeOperation.Gallery && body.has("before") && !body.isNull("before")) {
            if (body.opt("before") !is String || (body.opt("revision") as? String).isNullOrEmpty()) return null
        }
        if (operation == MimiNativeOperation.Sightings && protocol == MimiNativeProtocol.LegacyV1)
            return null
        if (operation == MimiNativeOperation.Detail && protocol == MimiNativeProtocol.LegacyV1) {
            body.remove("cat_id")
            body.put("cover_ids", JSONArray().put(detail))
        }
        val raw = body.toString()
        val maximum = if (operation.large) LARGE_REQUEST_MAX else JSON_REQUEST_MAX
        if (raw.length > maximum) return null
        val bytes = raw.toByteArray(Charsets.UTF_8)
        if (bytes.size > maximum) return null
        val path = if (protocol == MimiNativeProtocol.LegacyV1)
            CampusNetworkContract.route(operation.legacy, raw).path else "/v2/mimi/" + operation.alternate
        val writes = operation.mayWrite || operation == MimiNativeOperation.AdminIdentities && body.has("cat_ids")
        Request(operation, protocol, path, bytes, detail, extraHeaders.toMap(), writes, identityMigration)
    }.getOrNull()

    /** No retries or automatic cross-protocol fallback, even after a malformed successful reply. */
    fun exchange(
        request: Request,
        active: () -> Boolean,
        cancel: CallScope? = null,
        open: (String, String) -> HttpURLConnection,
    ): MimiNativeReply? {
        fun alive() = active() && cancel?.isCancelled() != true
        if (!alive()) return null
        var connection: HttpURLConnection? = null
        var unregister: (() -> Unit)? = null
        return try {
            val accepts = if (request.operation.media && request.protocol == MimiNativeProtocol.StagedV2)
                "image/jpeg,image/webp,image/png,image/gif,application/json" else "application/json"
            connection = open(request.path, accepts)
            val opened = connection
            // Page teardown disconnects the socket immediately instead of waiting for the read timeout.
            unregister = cancel?.register { runCatching { opened.disconnect() } }
            if (!alive()) return null
            connection.setRequestProperty("Content-Type", "application/json;charset=UTF-8")
            request.extraHeaders.forEach(connection::setRequestProperty)
            Http.writeBody(connection, request.body)
            val status = connection.responseCode
            if (!alive()) return null
            if (status !in 200..299) {
                val errorBody = connection.errorStream?.use { readBounded(it, MAX_ERROR) { alive() } }
                if (!alive()) null else responseFailure(request, status, errorBody)
            } else {
                val maximum = when {
                    !request.operation.media -> MAX_JSON
                    request.protocol == MimiNativeProtocol.StagedV2 -> MAX_MEDIA
                    else -> MEDIA_JSON_LIMIT
                }
                if (connection.contentLengthLong > maximum) return badReply(request)
                val payload = connection.inputStream.use { readBounded(it, maximum) { alive() } }
                if (!alive()) null
                else if (payload == null) badReply(request)
                else decode(request, status, connection.contentType, payload)
            }
        } catch (e: Exception) {
            // A deliberate page cancellation is not a network failure and must not create a
            // failure/confirmation banner, especially for writes that never reached the server.
            if (!alive()) null
            else if (request.mutation) unconfirmed()
            else MimiNativeReply.Failure("unavailable", RequestFailures.message(e))
        } finally {
            unregister?.invoke()
            runCatching { connection?.disconnect() }
        }
    }

    fun decode(request: Request, status: Int, contentType: String?, payload: ByteArray): MimiNativeReply {
        if (status !in 200..299) return responseFailure(request, status, payload)
        if (request.operation.media && request.protocol == MimiNativeProtocol.StagedV2) {
            return safeMedia(payload, contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT))
                ?: badReply(request)
        }
        val json = parse(payload) ?: return badReply(request)
        val data = if (request.protocol == MimiNativeProtocol.StagedV2) {
            if (json.opt("ok") != true) return badReply(request)
            json.optJSONObject("data") ?: return badReply(request)
        } else json
        if (request.identityMigration && !identityMigrationConfirmed(data)) return unconfirmed(status)
        if (request.operation.media) {
            val url = data.opt("image") as? String ?: return badReply(request)
            return mediaDataUrl(url) ?: badReply(request)
        }
        if (request.operation == MimiNativeOperation.Sightings)
            return validateSightings(data, request.body)
        if (request.detailId != null) {
            val cat = if (request.protocol == MimiNativeProtocol.StagedV2) data.optJSONObject("cat") else {
                val matches = data.optJSONArray("cats") ?: return badReply(request)
                if (matches.length() == 0) return failure(404, null)
                if (matches.length() != 1) return badReply(request)
                matches.optJSONObject(0)
            } ?: return badReply(request)
            if (cat.opt("cat_id") != request.detailId) return badReply(request)
            if (request.protocol == MimiNativeProtocol.StagedV2) {
                listOf("sightings_version", "latest_photo_area", "latest_sighting").forEach { key ->
                    if (data.has(key)) cat.put(key, data.opt(key))
                }
            }
            return MimiNativeReply.Json(JSONObject().put("cat", cat).put("version", data.opt("version")))
        }
        if (request.operation == MimiNativeOperation.AdminIdentities && data.opt("conflict") == true)
            return failure(409, null)
        return MimiNativeReply.Json(data)
    }

    private fun validateSightings(data: JSONObject, body: ByteArray): MimiNativeReply {
        val request = parse(body) ?: return sightingsMalformed()
        val catId = request.optString("cat_id")
        if (data.opt("cat_id") != catId) return failure(404, null)
        val version = data.opt("sightings_version") as? String ?: return sightingsMalformed()
        if (version.isBlank() || data.opt("reset") !is Boolean) return sightingsMalformed()
        val rawItems = data.optJSONArray("items") ?: return sightingsMalformed()
        val items = JSONArray()
        for (index in 0 until rawItems.length()) {
            val item = rawItems.optJSONObject(index) ?: return sightingsMalformed()
            val date = item.opt("date") as? String ?: return sightingsMalformed()
            val area = item.opt("area") as? String ?: return sightingsMalformed()
            if (!isDate(date) || area !in areas) return sightingsMalformed()
            items.put(JSONObject().put("date", date).put("area", area))
        }
        if (items.length() > request.optInt("limit", 20)) return sightingsMalformed()
        val cursor = when (val value = data.opt("next_cursor")) {
            null, JSONObject.NULL -> null
            is String -> value.takeIf { it.isNotBlank() && it.length <= 512 } ?: return sightingsMalformed()
            else -> return sightingsMalformed()
        }
        return MimiNativeReply.Json(JSONObject().put("cat_id", catId).put("sightings_version", version)
            .put("items", items).put("next_cursor", cursor).put("reset", data.optBoolean("reset")))
    }

    private fun isDate(value: String) = runCatching {
        val parsed = java.time.LocalDate.parse(value)
        parsed.toString() == value && value.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))
    }.getOrDefault(false)

    private fun sightingsMalformed() = MimiNativeReply.Failure(
        "invalid_response", "目击记录暂时无法读取",
    )

    private fun parse(bytes: ByteArray): JSONObject? = runCatching {
        JSONObject(bytes.toString(Charsets.UTF_8))
    }.getOrNull()

    private fun badReply(request: Request) = if (request.mutation) unconfirmed()
        else MimiNativeReply.Failure("invalid_response", "服务器返回的数据无法识别")

    private fun unconfirmed(status: Int? = null) = MimiNativeReply.Failure(
        "confirmation_missing", "操作结果未确认，请先刷新，不要重复提交", status,
    )

    private fun responseFailure(request: Request, status: Int, body: ByteArray?): MimiNativeReply.Failure {
        if (request.identityMigration && status == 503) {
            val envelope = body?.takeIf { it.size <= MAX_ERROR }?.let(::parse)
            if (envelope?.opt("ok") == false &&
                envelope.optJSONObject("error")?.opt("code") == "identity_migration_paused"
            ) return MimiNativeReply.Failure("identity_migration_paused", "服务已暂停旧设备迁移", status)
        }
        return if (request.mutation && (status == 408 || status >= 500 || status in 300..399))
            unconfirmed(status)
        else failure(status, body)
    }

    private fun failure(status: Int, body: ByteArray?): MimiNativeReply.Failure {
        val candidate = body?.takeIf { it.size <= MAX_ERROR }?.let(::parse)
            ?.optJSONObject("error")?.opt("code") as? String
        val (code, message) = when (status) {
            400 -> "invalid_request" to "请求参数或资源无效"
            401 -> "device_token_required" to "需要有效的咪咪设备身份"
            403 -> "forbidden" to "当前设备没有操作权限"
            404 -> when (candidate) {
                "legacy_identity_not_found" -> "legacy_identity_not_found" to "未找到可迁移的旧设备"
                "route_not_found" -> "route_not_found" to "未找到请求的内容"
                else -> "resource_not_found" to "未找到请求的内容"
            }
            409 -> when (candidate) {
                "identity_migration_conflict" -> "identity_migration_conflict" to "设备记录有冲突，已暂停迁移"
                "vote_limit" -> "vote_limit" to "今日投票次数已用完"
                "state_conflict" -> "state_conflict" to "状态已变化，请刷新"
                else -> "revision_conflict" to "数据已更新，请重新读取"
            }
            413 -> "payload_too_large" to "文件过大，请压缩后再上传"
            415 -> "unsupported_media_type" to "文件格式不受支持"
            426 -> "upgrade_required" to "需要更新客户端"
            429 -> "rate_limited" to "请求过于频繁，请稍后重试"
            503 -> "temporarily_unavailable" to "服务繁忙，请稍后重试"
            else -> "unavailable" to "服务暂不可用，请稍后重试"
        }
        return MimiNativeReply.Failure(code, message, status)
    }

    private fun mediaDataUrl(url: String): MimiNativeReply.Media? {
        val comma = url.indexOf(',')
        if (comma !in 15..40 || !url.startsWith("data:image/") || url.length > MEDIA_JSON_LIMIT) return null
        val type = url.substring(5, comma).removeSuffix(";base64")
        if (!url.substring(0, comma).endsWith(";base64")) return null
        val bytes = try { Base64.getDecoder().decode(url.substring(comma + 1)) }
        catch (_: IllegalArgumentException) { return null }
        return safeMedia(bytes, type)
    }

    private fun safeMedia(bytes: ByteArray, declared: String?): MimiNativeReply.Media? {
        if (bytes.size !in 16..MAX_MEDIA) return null
        fun ascii(start: Int, value: String) =
            start + value.length <= bytes.size && value.indices.all { value[it].code == bytes[start + it].toInt() }
        val type = when {
            bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte() &&
                bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte() -> "image/jpeg"
            ascii(0, "RIFF") && ascii(8, "WEBP") && run {
                val length = (0..3).sumOf { i -> ((bytes[4 + i].toInt() and 255).toLong() shl (i * 8)) }
                length + 8 == bytes.size.toLong()
            } -> "image/webp"
            bytes[0] == 0x89.toByte() && ascii(1, "PNG\r\n\u001a\n") -> "image/png"
            ascii(0, "GIF87a") || ascii(0, "GIF89a") -> "image/gif"
            else -> return null
        }
        return if (declared == type) MimiNativeReply.Media(bytes, type) else null
    }

    internal fun readBounded(input: InputStream, maximum: Int, active: () -> Boolean): ByteArray? {
        val output = ByteArrayOutputStream()
        val bytes = ByteArray(8192)
        while (active()) {
            val count = input.read(bytes)
            if (count == -1) return output.toByteArray()
            if (count == 0) throw IOException("no response progress")
            if (count > maximum - output.size()) return null
            output.write(bytes, 0, count)
        }
        return null
    }
}
