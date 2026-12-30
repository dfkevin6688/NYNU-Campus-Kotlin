package cn.nynu.campusdemo.core.model

import org.json.JSONObject

/** Pure validation of an already-read result, with no WebView or transport responsibilities. */
object ShapeGate {
    @JvmStatic
    fun accepts(payload: JSONObject?, key: String, array: Boolean): Boolean {
        if (payload == null) return false
        return if (array) {
            payload.optJSONArray(key) != null
        } else {
            payload.optJSONObject(key) != null
        }
    }
}
