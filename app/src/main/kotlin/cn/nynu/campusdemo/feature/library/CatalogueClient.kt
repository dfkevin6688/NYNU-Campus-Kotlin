package cn.nynu.campusdemo.feature.library

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class CatalogueClient(
    private val request: (path: String, group: String, body: JSONObject?) -> JSONObject
) {
    @Volatile
    private var group: String? = null
    private val groupLock = Any()
    private val groupMutex = Mutex()

    fun query(op: String, params: String?): JSONObject {
        if (op !in OPS) throw IllegalArgumentException("Unsupported op: $op")
        if (params != null && params.length > 8192) {
            throw IllegalArgumentException("params too long")
        }
        return when (op) {
            "search" -> queryWithParams(CatalogueRoute.Search.path, params)
            "items" -> queryWithParams(CatalogueRoute.Items.path, params)
            "covers" -> queryWithParams(CatalogueRoute.Covers.path, params)
            else -> queryDict()
        }
    }

    /** Suspend variant used by the Android view model so page exit cancels the HTTP call. */
    suspend fun queryAsync(
        op: String, params: String?,
        request: suspend (path: String, group: String, body: JSONObject?) -> JSONObject,
    ): JSONObject {
        if (op !in OPS) throw IllegalArgumentException("Unsupported op: $op")
        if (params != null && params.length > 8192) throw IllegalArgumentException("params too long")
        return when (op) {
            "search" -> queryWithParamsAsync(CatalogueRoute.Search.path, params, request)
            "items" -> queryWithParamsAsync(CatalogueRoute.Items.path, params, request)
            "covers" -> queryWithParamsAsync(CatalogueRoute.Covers.path, params, request)
            else -> {
                val reply = request(CatalogueRoute.Locations.path, getGroupAsync(request), null)
                checkSuccess(reply)
                val data = reply.optJSONObject("data")
                JSONObject().put("locations", data?.optJSONArray("locationId") ?: JSONArray())
            }
        }
    }

    private suspend fun queryWithParamsAsync(
        path: String, params: String?,
        request: suspend (String, String, JSONObject?) -> JSONObject,
    ): JSONObject {
        val body = parseParams(params)
        val reply = request(path, getGroupAsync(request), body)
        checkSuccess(reply)
        return reply
    }

    private suspend fun getGroupAsync(
        request: suspend (String, String, JSONObject?) -> JSONObject,
    ): String {
        group?.let { return it }
        return groupMutex.withLock {
            group ?: run {
                val reply = request(CatalogueRoute.Group.path, "", JSONObject().put("mappingPath", ""))
                checkSuccess(reply)
                val code = reply.optJSONObject("data")?.opt("groupCode")
                if (code !is String || code.isBlank() || code.any { it == '\r' || it == '\n' }) {
                    throw IOException("Missing groupCode")
                }
                group = code
                code
            }
        }
    }

    private fun queryWithParams(path: String, params: String?): JSONObject {
        val body = parseParams(params)
        val reply = request(path, getGroup(), body)
        checkSuccess(reply)
        return reply
    }

    private fun queryDict(): JSONObject {
        val reply = request(CatalogueRoute.Locations.path, getGroup(), null)
        checkSuccess(reply)
        val data = reply.optJSONObject("data")
        return JSONObject().put("locations", data?.optJSONArray("locationId") ?: JSONArray())
    }

    private fun getGroup(): String {
        group?.let { return it }
        return synchronized(groupLock) {
            group ?: run {
                val reply = request(
                    CatalogueRoute.Group.path,
                    "",
                    JSONObject().put("mappingPath", "")
                )
                checkSuccess(reply)
                val code = reply.optJSONObject("data")?.opt("groupCode")
                if (code !is String || code.isBlank() || code.any { it == '\r' || it == '\n' }) {
                    throw IOException("Missing groupCode")
                }
                group = code
                code
            }
        }
    }

    private fun parseParams(params: String?): JSONObject {
        if (params == null) return JSONObject()
        val tokener = JSONTokener(params)
        val value = tokener.nextValue()
        if (value !is JSONObject) throw JSONException("params must be a JSONObject")
        if (tokener.nextClean() != 0.toChar()) {
            throw JSONException("Unexpected trailing characters")
        }
        return value
    }

    private fun checkSuccess(reply: JSONObject) {
        if (reply.opt("success") != true) throw IOException("Request failed")
    }

    companion object {
        private val OPS = setOf("search", "items", "covers", "dict")
    }
}
