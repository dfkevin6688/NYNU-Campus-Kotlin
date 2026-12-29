package cn.nynu.campusdemo.feature.trajectory

import android.os.Handler
import android.os.Looper
import java.util.function.BiConsumer
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.core.network.Http

/** Reads the ehall trajectory card over HTTPS using the WebView's session. */
internal class TrajectoryApi private constructor() {
    companion object {
        private const val ENDPOINT =
            "https://ehall.nynu.edu.cn/execCardMethod/8093480480929783/CUS_CARD_ZZFW"
        private const val BODY =
            "{\"cardWid\":\"8093480480929783\",\"cardId\":\"CUS_CARD_ZZFW\",\"method\":\"getChartInfo\"," +
                "\"param\":{\"interfaceName\":\"getXssyGrgj\",\"lang\":\"zh_CN\",\"platformType\":0},\"n\":\"0.1\"}"

        @JvmStatic
        fun fetch(account: String, completion: BiConsumer<String?, Boolean>) {
            Thread({
                val result = try {
                    if (Http.cookiesFor(ENDPOINT).isEmpty()) TrajectoryReply(null)
                    else decodeTrajectoryPayload(
                        Http.postText(ENDPOINT, BODY, mapOf("Accept" to "application/json, text/plain, */*")),
                        account
                    )
                } catch (_: Exception) {
                    TrajectoryReply(null)
                }
                Handler(Looper.getMainLooper()).post {
                    completion.accept(result.rows, result.mismatch)
                }
            }, "ehall-trajectory").start()
        }
    }
}

internal data class TrajectoryReply(val rows: String?, val mismatch: Boolean = false)

private val trajectoryTime = Pattern.compile("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")
private val trajectoryTravel = Pattern.compile("^(?:.*?[-－]\\s*)?([进出])\\s*(.*)$")

internal fun validTrajectoryFields(time: String, place: String): Boolean =
    trajectoryTime.matcher(time).matches() && place.isNotEmpty() && place.length <= 120

// Use Java String.trim() limits; date validity and deduplication are downstream.
private fun JSONObject.trajectoryField(key: String): String =
    if (isNull(key)) "" else optString(key, "").trim { it <= ' ' }

internal fun decodeTrajectoryPayload(text: String, account: String): TrajectoryReply {
    if (text.length > 1_048_576) return TrajectoryReply(null)
    val list = JSONObject(text).optJSONObject("data")?.optJSONArray("list") ?: return TrajectoryReply(null)
    if (list.length() == 0) return TrajectoryReply("[]")
    val rows = JSONArray()
    var missingOwner = false
    for (index in 0 until list.length()) {
        val item = list.optJSONObject(index) ?: continue
        val owner = item.trajectoryField("xh")
        if (owner.isEmpty()) missingOwner = true
        else if (!owner.equals(account, ignoreCase = true)) return TrajectoryReply(null, mismatch = true)
        // Verify ownership even beyond the display cap.
        if (rows.length() >= 500) continue
        val time = item.trajectoryField("cssj")
        val place = item.trajectoryField("jzwmc").ifEmpty { item.trajectoryField("gisdlsj") }
        if (!validTrajectoryFields(time, place)) continue
        val travel = trajectoryTravel.matcher(item.trajectoryField("csdd"))
        val row = JSONObject().put("time", time).put("place", place)
        if (travel.matches()) {
            row.put("direction", if (travel.group(1) == "进") "in" else "out")
            val gate = travel.group(2).orEmpty().trim { it <= ' ' }
            if (gate.isNotEmpty() && gate.length <= 40) row.put("gate", gate)
        }
        rows.put(row)
    }
    return TrajectoryReply(if (missingOwner || rows.length() == 0) null else rows.toString())
}
