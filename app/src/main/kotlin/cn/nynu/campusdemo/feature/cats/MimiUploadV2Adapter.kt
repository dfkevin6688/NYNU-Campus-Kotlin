package cn.nynu.campusdemo.feature.cats

import cn.nynu.campusdemo.common.CatInstallationBinding
import cn.nynu.campusdemo.common.jpegHasNoPrivateMetadata
import cn.nynu.campusdemo.R

import android.content.Context
import java.net.HttpURLConnection
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.CampusNetworkContract
import cn.nynu.campusdemo.core.network.ClientHeaders
import cn.nynu.campusdemo.core.network.Http

internal object MimiUploadV2Adapter {
    private val bindingPattern = Regex("bind-[a-f0-9]{64}")

    fun origin(context: Context): String? = mimiUploadQueueOrigin(
        context.getString(R.string.campus_service_origin), context.getString(R.string.mimi_staging_origin),
    )

    fun available(context: Context): Boolean = origin(context) != null

    suspend fun probeIdempotency(context: Context): MimiUploadCapability = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val origin = origin(app) ?: return@withContext MimiUploadCapability.Unknown
        val binding = CatInstallationBinding.from(app)
        val prepare = runCatching {
            MimiNativeHttp.prepare(MimiNativeOperation.Device, binding, JSONObject(), MimiNativeProtocol.StagedV2)
        }.getOrNull() ?: return@withContext MimiUploadCapability.Unknown
        val base = CampusNetworkContract.origin(origin) ?: return@withContext MimiUploadCapability.Unknown
        val reply = runCatching {
            MimiNativeHttp.exchange(prepare, { true }, null) { path, accept ->
                val target = base.resolve(base.path.removeSuffix("/") + path).toString()
                Http.openPlain(
                    "POST", target, 8_000, 20_000,
                    ClientHeaders.headers(app, mapOf("Accept" to accept)),
                )
            }
        }.getOrNull()
        mimiUploadProbeCapability(reply)
    }

    suspend fun send(context: Context, item: MimiQueuedUpload, bytes: ByteArray?): MimiUploadOutcome =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val origin = origin(app) ?: return@withContext MimiUploadOutcome.Rejected(MimiUploadIssue.SourceChanged)
            if (item.origin != origin) {
                return@withContext MimiUploadOutcome.Rejected(MimiUploadIssue.SourceChanged)
            }
            val binding = CatInstallationBinding.from(app)
            val headers = ClientHeaders.headers(
                app,
                mapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json;charset=UTF-8",
                    "Idempotency-Key" to item.id,
                ),
            )
            sendOnce(origin, binding, item, bytes, headers)
        }

    internal fun sendOnce(
        origin: String,
        binding: String,
        item: MimiQueuedUpload,
        bytes: ByteArray?,
        headers: Map<String, String?>,
        open: (String, Map<String, String?>) -> HttpURLConnection = { url, requestHeaders ->
            Http.openPlain("POST", url, 8_000, 20_000, requestHeaders)
        },
    ): MimiUploadOutcome {
        if (item.origin != origin) return MimiUploadOutcome.Rejected(MimiUploadIssue.SourceChanged)
        if (!bindingPattern.matches(binding) || !mimiUploadKeyValid(item.id) ||
            !panelCatId.matches(item.catId) || item.marks.size > 7 || item.marks.any { !panelCatId.matches(it) }) {
            return MimiUploadOutcome.Rejected(MimiUploadIssue.InvalidPhoto)
        }
        if (bytes == null || bytes.size !in MIMI_UPLOAD_POLICY.minBytes..MIMI_UPLOAD_MAX_BYTES ||
            !jpegHasNoPrivateMetadata(bytes)) {
            return MimiUploadOutcome.Rejected(MimiUploadIssue.InvalidPhoto)
        }
        val base = CampusNetworkContract.origin(origin) ?: return MimiUploadOutcome.Rejected(MimiUploadIssue.SourceChanged)
        val body = JSONObject().apply {
            put("token", binding)
            put("cat_id", item.catId)
            put("cat_name", item.catName.take(60))
            put("image", "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes))
            put("caption", "")
            put("raw", true)
            put("direct", false)
            put("unknown_cats", item.unknownCats)
            put("marks", JSONArray().apply { item.marks.forEach { put(JSONObject().put("cat_id", it)) } })
            put("sighting", item.sighting ?: JSONObject())
        }
        val json = body.toString().toByteArray(Charsets.UTF_8)
        if (json.size > 7 * 1024 * 1024) return MimiUploadOutcome.Rejected(MimiUploadIssue.InvalidPhoto)
        val target = base.resolve(base.path.removeSuffix("/") + "/v2/mimi/photos").toString()
        val requestHeaders = LinkedHashMap<String, String?>()
        headers.forEach { (key, value) -> if (!key.equals("Idempotency-Key", ignoreCase = true)) requestHeaders[key] = value }
        requestHeaders["Accept"] = requestHeaders.entries.firstOrNull { it.key.equals("Accept", true) }?.value ?: "application/json"
        requestHeaders["Content-Type"] = requestHeaders.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value
            ?: "application/json;charset=UTF-8"
        requestHeaders["Idempotency-Key"] = item.id
        var connection: HttpURLConnection? = null
        return try {
            connection = open(target, requestHeaders)
            Http.writeBody(connection, json)
            val status = connection.responseCode
            val response = Http.bytes(connection, 1_048_576).toString(Charsets.UTF_8)
            val retryAfter = connection.getHeaderField("Retry-After")
            mimiUploadOutcome(status, response, retryAfter, System.currentTimeMillis())
        } catch (_: Exception) {
            MimiUploadOutcome.Retry(MimiUploadIssue.Network, uncertain = true)
        } finally {
            runCatching { connection?.disconnect() }
        }
    }
}
