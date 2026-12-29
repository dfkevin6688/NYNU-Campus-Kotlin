package cn.nynu.campusdemo.feature.laundry

import java.io.InterruptedIOException
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.UjingApi

/** Read-only favorite-store lookup. Keep the token out of projections and error handling. */
internal object LaundryAvailability {
    @JvmStatic @Throws(Exception::class)
    fun storeAvailability(token: String, storeId: String, deviceTypeId: Int, keyword: String?): JSONObject =
        lookup(storeId, deviceTypeId, keyword,
            nearby = { name -> UjingApi.buildingStores(token, name) },
            get = { path, query -> UjingApi.getBus(path, query, token) })

    internal fun lookup(
        storeId: String,
        deviceTypeId: Int,
        keyword: String?,
        nearby: (String) -> JSONObject,
        get: (String, Map<String, String>) -> JSONObject
    ): JSONObject {
        fun checkActive() {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("interrupted")
        }
        checkActive()
        val name = keyword.orEmpty().trim { it <= ' ' }
        if (deviceTypeId <= 0 && name.isNotEmpty()) {
            val reply = nearby(name)
            if (reply.optInt("code", -999) == 401) return reply
            val stores = reply.optJSONObject("data")?.optJSONArray("storeList")
            for (i in 0 until (stores?.length() ?: 0)) {
                val store = stores?.optJSONObject(i) ?: continue
                if (store.optString("id") != storeId) continue
                val devices = project(store.optJSONArray("storeInfo"), nearby = true)
                if (devices.length() > 0) return success(devices)
            }
        }
        checkActive()
        val query = linkedMapOf("storeId" to storeId)
        if (deviceTypeId > 0) query["deviceTypeId"] = deviceTypeId.toString()
        val result = get("devices/reserve", query)
        if (result.optInt("code", -999) == 401) return result
        val rows = result.optJSONObject("data")?.optJSONArray("devices")
        if (UjingApi.succeeded(result) && rows != null && rows.length() > 0) return result

        checkActive()
        val detail = get("app/washer/store/info", mapOf("storeId" to storeId))
        if (detail.optInt("code", -999) == 401) return detail
        if (!UjingApi.succeeded(detail)) return result
        val tags = detail.optJSONObject("data")?.optJSONArray("deviceTags")
        val devices = project(tags, nearby = false)
        return if (devices.length() == 0) result else success(devices)
    }

    private fun project(source: JSONArray?, nearby: Boolean): JSONArray {
        val devices = JSONArray()
        if (source == null) return devices
        for (i in 0 until source.length()) {
            val tag = source.optJSONObject(i) ?: continue
            if (nearby && tag.optInt("category", -1) != 1) continue
            val name = if (nearby) tag.optString("deviceTypeName", "").ifEmpty { "洗衣机" }
                else tag.opt("deviceTypeName")
            val device = JSONObject().put("deviceTypeName", name)
                .put("free", tag.opt(if (nearby) "access" else "idleNum"))
                .put("total", tag.opt(if (nearby) "num" else "totalNum"))
            devices.put(JSONObject().put("device", device))
        }
        return devices
    }

    private fun success(devices: JSONArray) =
        JSONObject().put("code", 0).put("data", JSONObject().put("devices", devices))
}
