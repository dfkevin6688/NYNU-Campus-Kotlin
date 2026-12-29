package cn.nynu.campusdemo.feature.laundry

import org.json.JSONArray
import org.json.JSONObject

/** Kotlin owns the read-only catalogue query and display payload, not the U净 session. */
internal object LaundryCatalogue {
    @JvmStatic fun nearbyQuery(latitude: String, longitude: String, radius: String, keyword: String?): Map<String, String> =
        linkedMapOf("lat" to latitude, "lont" to longitude, "scope" to radius,
            "page" to "1", "size" to "100", "mode" to "BA").apply {
            if (keyword != null) put("keyword", keyword)
        }

    @JvmStatic fun snapshot(payload: JSONObject?): JSONObject? {
        if (payload == null) return null
        val source = payload.optJSONArray("storeList") ?: return payload
        val stores = JSONArray()
        for (i in 0 until source.length()) {
            val row = source.optJSONObject(i) ?: continue
            if (row.isNull("id")) continue
            stores.put(JSONObject().put("id", row.optString("id")).put("name", row.optString("name", ""))
                .put("distance", row.optString("distance", "")).put("storeInfo", row.optJSONArray("storeInfo")))
        }
        return JSONObject().put("storeList", stores)
    }
}
