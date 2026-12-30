package cn.nynu.campusdemo.feature.laundry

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
        get: (String, Map<String, String>) -> JSONObject,
    ): JSONObject = LaundryAvailabilityRules.lookup(storeId, deviceTypeId, keyword, nearby, get, UjingApi::succeeded)
}
