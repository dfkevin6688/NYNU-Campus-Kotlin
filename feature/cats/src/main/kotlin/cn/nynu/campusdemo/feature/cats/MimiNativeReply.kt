package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

sealed interface MimiNativeReply {
    data class Json(val data: JSONObject) : MimiNativeReply
    /** A private response. Keep in memory for the accepted view, never put in the public cache. */
    class Media(val bytes: ByteArray, val mimeType: String) : MimiNativeReply
    data class Failure(val code: String, val message: String, val status: Int? = null) : MimiNativeReply
}
