package cn.nynu.campusdemo

import org.json.JSONObject
import cn.nynu.campusdemo.feature.water.WaterReadSnapshot

/** Existing app-owned read result mapping. The caller still owns the session, request and UI thread. */
internal object IlifeReadResponses {
    data class Result(val data: JSONObject = JSONObject(), val issue: String = "")

    @JvmStatic @Throws(Exception::class)
    fun status(reply: JSONObject): Result =
        checked(reply) { Result(WaterReadSnapshot.status(reply.optJSONObject("data"))) }

    @JvmStatic @Throws(Exception::class)
    fun device(reply: JSONObject): Result =
        checked(reply) { Result(WaterReadSnapshot.device(reply.optJSONObject("data"))) }

    @JvmStatic
    fun score(reply: JSONObject): Result = checked(reply) {
        val value = WaterReadSnapshot.score(reply.optJSONObject("data"))
        if (value == null) Result(issue = "暂时无法读取积分余额")
        else Result(JSONObject().put("score", value))
    }

    @JvmStatic @Throws(Exception::class)
    fun billDetail(reply: JSONObject): Result = checked(reply) {
        val bill = reply.optJSONObject("data")?.optJSONObject("bill")
        if (bill == null) Result(issue = "账单明细为空")
        else Result(WaterReadSnapshot.detail(bill))
    }

    @JvmStatic @Throws(Exception::class)
    fun bills(reply: JSONObject): Result = checked(reply) {
        val rows = WaterReadSnapshot.bills(reply.optJSONArray("data"))
        if (rows == null) Result(issue = "账单格式异常") else Result(rows)
    }

    /** Result data already contains the caller's current signed-in flag before the read. */
    @JvmStatic @Throws(Exception::class)
    fun todaySpend(data: JSONObject, reply: JSONObject): String {
        val code = reply.optInt("code", -999)
        if (code == -21 || code == -99) data.put("loggedIn", false)
        if (code != 0) return CampusServiceMessages.water(code, reply.optString("msg"))
        // Keep the old write order and allow the enclosing catch to classify a malformed successful payload.
        data.put("date", reply.getString("date")).put("cents", reply.getLong("cents"))
        return ""
    }

    private inline fun checked(reply: JSONObject, success: () -> Result): Result {
        val code = reply.optInt("code", -999)
        return if (code == 0) success() else Result(issue = CampusServiceMessages.water(code, reply.optString("msg")))
    }
}
