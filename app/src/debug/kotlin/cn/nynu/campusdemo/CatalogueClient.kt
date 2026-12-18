package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException

internal class CatalogueClient(
    private val request: (path: String, group: String, body: JSONObject?) -> JSONObject
) {
    @Volatile
    private var group: String? = null
    private val groupLock = Any()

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
