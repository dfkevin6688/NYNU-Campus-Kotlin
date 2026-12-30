package cn.nynu.campusdemo.testing

import java.time.ZoneId
import java.time.ZonedDateTime
import org.json.JSONArray
import org.json.JSONObject

/** 合成时间：2026-12-16 12:00（上海，非结算时段）。 */
val TEST_NOON: Long =
    ZonedDateTime.of(2026, 12, 16, 12, 0, 0, 0, ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()

/** 合成时间：2026-12-16 23:00（上海，官方结算时段）。 */
val TEST_SETTLING: Long =
    ZonedDateTime.of(2026, 12, 16, 23, 0, 0, 0, ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()

/** 合成时间：2026-12-17 02:29（上海，仍在结算时段）。 */
val TEST_EARLY: Long =
    ZonedDateTime.of(2026, 12, 17, 2, 29, 0, 0, ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()

fun areasData(): JSONObject = JSONObject()
    .put(
        "areas",
        JSONArray()
            .put(JSONObject().put("id", "1").put("name", "甲校区"))
            .put(JSONObject().put("id", "2").put("name", "乙校区")),
    )
    .put(
        "buildings",
        JSONArray()
            .put(JSONObject().put("areaId", "1").put("buildId", "10").put("compCode", "1").put("title", "甲1楼"))
            .put(JSONObject().put("areaId", "1").put("buildId", "11").put("compCode", "1").put("title", "甲2楼"))
            .put(JSONObject().put("areaId", "1").put("buildId", "12").put("compCode", "1").put("title", "甲3楼")),
    )

fun roomsData(vararg rows: Pair<String, String>): JSONObject = JSONObject().put(
    "rooms",
    JSONArray().apply {
        rows.forEach { (id, title) -> put(JSONObject().put("roomId", id).put("title", title)) }
    },
)

fun readData(power: String, at: Long, roomName: String = ""): JSONObject =
    JSONObject().put("power", power).put("at", at).put("roomName", roomName)

fun loginRequiredData(message: String): JSONObject =
    JSONObject().put("code", "login_required").put("error", message)
