package cn.nynu.campusdemo.feature.trajectory

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Pure part of the authorized portal fallback. The bridge returns an identity verdict, not an account. */
internal data class TrajectoryDomResult(val decision: TimelineDecision, val rows: String? = null)
private val portalPlaceDecoration = Regex("[\uE000-\uF8FF]")
private fun String.trimPortalText() = trim { it in '\u0009'..'\u000D' || it in '\u2000'..'\u200A' ||
    it in " \u00A0\u1680\u2028\u2029\u202F\u205F\u3000\uFEFF" }

internal fun decodeTrajectoryDom(value: String?, apiEmpty: Boolean): TrajectoryDomResult {
    val retry = TrajectoryDomResult(TimelineDecision.Retry)
    if (value == null || value.length > 120_000) return retry
    return try {
        val packet = JSONObject(value)
        if (packet.opt("accountMismatch") == true) return TrajectoryDomResult(TimelineDecision.Mismatch)
        if (packet.opt("accountVerified") != true) return retry
        val candidates = packet.optJSONArray("fields") ?: return retry
        val rows = JSONArray()
        for (i in 0 until candidates.length()) {
            val pair = candidates.optJSONArray(i) ?: continue
            val time = (pair.opt(0) as? String)?.trimPortalText() ?: continue
            val place = (pair.opt(1) as? String)?.replace(portalPlaceDecoration, "")?.trimPortalText() ?: continue
            if (!validTrajectoryFields(time, place)) continue
            rows.put(JSONObject().put("time", time).put("place", place))
            if (rows.length() == 200) break
        }
        when {
            rows.length() == 0 -> if (apiEmpty) TrajectoryDomResult(TimelineDecision.Empty) else retry
            else -> rows.toString().takeIf { it.length <= 40_000 }
                ?.let { TrajectoryDomResult(TimelineDecision.Rows, it) } ?: retry
        }
    } catch (_: JSONException) {
        retry
    }
}
