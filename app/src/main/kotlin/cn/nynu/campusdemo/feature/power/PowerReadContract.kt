package cn.nynu.campusdemo.feature.power

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Mode-specific app-owned electricity data; official session and browser routing stay in AccountSync. */
internal object PowerReadContract {
    private val ids = Regex("[0-9]{1,20}")
    private val amount = Regex("[0-9]+(?:[.][0-9]+)?")
    private val modes = setOf("areas", "rooms", "read")
    private val errors = setOf("login_required", "room_missing", "upstream", "busy")

    @JvmStatic fun normalize(mode: String, params: String?): String {
        require(mode in modes && params.orEmpty().length <= 4096)
        val input = if (params.isNullOrEmpty()) JSONObject() else JSONObject(params)
        return JSONObject().apply {
            for (key in listOf("areaId", "buildId", "compCode", "roomId")) {
                val field = input.optString(key)
                if (ids.matches(field)) put(key, field)
            }
            put("mode", mode)
        }.toString()
    }

    data class Result(val data: JSONObject? = null, val auth: Boolean = false,
                      val issue: String = "", val waiting: Boolean = false)

    /** Owns projection of the official page's allowlisted fields; app-owned callers keep decode(). */
    @JvmStatic fun decodeOfficial(mode: String, normalizedParams: String, raw: String?): Result =
        decode(mode, raw, normalizedParams)

    private fun projectOfficial(mode: String, params: String, data: JSONObject): JSONObject {
        return when (mode) {
            "areas" -> {
                val areas = data.getJSONArray("areaFields")
                val buildings = data.getJSONArray("buildingFields")
                JSONObject().put("areas", JSONArray().apply {
                    for (i in 0 until areas.length()) {
                        val row = areas.getJSONArray(i)
                        put(JSONObject().put("id",row.getString(0)).put("name",row.getString(1)))
                    }
                }).put("buildings", JSONArray().apply {
                    for (i in 0 until buildings.length()) {
                        val row = buildings.getJSONArray(i)
                        val pair = row.getString(1).split(',', limit = 3)
                        put(JSONObject().put("areaId",row.getString(0)).put("buildId",pair[0])
                            .put("compCode",pair.getOrNull(1).orEmpty()).put("title",row.getString(2)))
                    }
                })
            }
            "rooms" -> JSONObject().put("rooms", JSONArray().apply {
                val source = data.getJSONArray("roomFields")
                for (i in 0 until source.length()) {
                    val row = source.getJSONArray(i)
                    val pair = row.getString(0).split(',', limit = 3)
                    put(JSONObject().put("roomId", pair[0]).put("title", row.getString(1))
                        .put("power", pair.getOrNull(1) ?: "undefined"))
                }
            })
            "read" -> {
                val row = data.getJSONArray("roomField")
                val pair = row.getString(0).split(',', limit = 3)
                // Bind the one selected row to the exact native request, even if the page sent another row.
                val expected = JSONObject(params).optString("roomId")
                if (!ids.matches(expected) || pair[0] != expected) throw JSONException("room")
                JSONObject().put("power", pair.getOrNull(1) ?: "").put("roomName", row.getString(1))
                    .put("at", data.get("at"))
            }
            else -> throw JSONException("mode")
        }
    }

    @JvmStatic fun decode(mode: String, raw: String?): Result = decode(mode, raw, null)

    private fun decode(mode: String, raw: String?, officialParams: String?): Result {
        if (raw == null || raw == "null" || raw == "undefined") return Result(waiting = true)
        return try {
            if (raw.length > 240_000) throw JSONException("size")
            val packet = JSONObject(raw)
            val code = packet.optString("code")
            if (code.isNotEmpty()) {
                val allowed = code.takeIf(errors::contains) ?: "upstream"
                val issue = packet.optString("error", "读取电费失败").take(140)
                Result(JSONObject().put("code", allowed).put("error", issue), allowed == "login_required", issue)
            } else {
                val data = if (officialParams == null) packet else projectOfficial(mode, officialParams, packet)
                Result(when (mode) {
                    "areas" -> JSONObject().put("areas", data.getJSONArray("areas"))
                        .put("buildings", data.getJSONArray("buildings"))
                    "rooms" -> JSONObject().put("rooms", data.getJSONArray("rooms"))
                    "read" -> {
                        val power = data.optString("power").trim()
                        val time = data.opt("at") as? Number ?: throw JSONException("time")
                        val at = time.toLong()
                        if (time.toDouble() != at.toDouble()) throw JSONException("time")
                        if (power.length > 32 || !amount.matches(power) || power.toDouble() >= 1e9 ||
                            at !in 1..8_640_000_000_000_000L) throw JSONException("reading")
                        JSONObject().put("power", power).put("at", at)
                            .put("roomName", data.optString("roomName").take(140))
                    }
                    else -> throw JSONException("mode")
                })
            }
        } catch (_: JSONException) {
            Result(issue = "电费数据格式异常")
        }
    }
}
