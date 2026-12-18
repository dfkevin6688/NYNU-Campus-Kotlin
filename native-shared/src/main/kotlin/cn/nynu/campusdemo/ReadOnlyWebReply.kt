package cn.nynu.campusdemo

import org.json.JSONObject

/** Wire format only for two read-only service replies; never evaluates scripts. */
object ReadOnlyWebReply {
    @JvmStatic
    fun librarySearch(id: String, data: JSONObject?, issue: String?): String =
        "window.libraryResult && window.libraryResult(${args(id, data, issue)})"

    @JvmStatic
    fun dormReading(id: String, data: JSONObject?, issue: String?): String =
        "window.powerResult(${args(id, data, issue)})"

    @JvmStatic
    fun dormIssue(code: String?, text: String?): JSONObject = try {
        JSONObject().put("code", code).put("error", text)
    } catch (_: Exception) {
        JSONObject()
    }

    private fun args(id: String, data: JSONObject?, issue: String?): String =
        "${JSONObject.quote(id)},${data?.toString() ?: "null"},${JSONObject.quote(issue ?: "")}"
}
