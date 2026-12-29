package cn.nynu.campusdemo.feature.water

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

private fun session(o: JSONObject?): JSONObject? {
    if (o == null) return null
    val at = o.opt("at") as? Number ?: return null
    val atD = at.toDouble()
    if (!atD.isFinite() || atD <= 0.0) return null
    val did = o.opt("did") as? String ?: return null
    if (did.isEmpty()) return null
    val liters = o.opt("liters") as? Number ?: return null
    val l = liters.toDouble()
    if (!l.isFinite() || l <= 0.0) return null
    return JSONObject().put("at", at).put("did", did).put("liters", liters)
}

internal fun waterSessions(input: JSONObject): JSONObject {
    val all = mutableListOf<JSONObject>()
    input.optJSONArray("sessions")?.let { arr ->
        for (i in 0 until arr.length()) {
            session(arr.optJSONObject(i))?.let { all.add(it) }
        }
    }
    session(input.optJSONObject("append"))?.let { all.add(it) }
    val kept = if (all.size > 80) all.subList(all.size - 80, all.size).toList() else all
    val outSessions = JSONArray()
    kept.forEach { outSessions.put(it) }
    val matched = JSONArray()
    val bills = input.optJSONArray("bills")
    if (bills != null) {
        for (i in 0 until bills.length()) {
            val b = bills.optJSONObject(i)
            var best: JSONObject? = null
            var bestDiff = Double.MAX_VALUE
            if (b != null) {
                val did = b.opt("did") as? String
                val tv = b.opt("time") as? Number
                if (did != null && did.isNotEmpty() && tv != null) {
                    val t = tv.toDouble()
                    if (t.isFinite() && t > 0.0) {
                        val ms = if (t < 1e11) t * 1000.0 else t
                        for (s in kept) {
                            if (s.opt("did") != did) continue
                            val at = (s.opt("at") as? Number)?.toDouble() ?: continue
                            val d = abs(at - ms)
                            if (d <= 900000.0 && d < bestDiff) {
                                bestDiff = d
                                best = s
                            }
                        }
                    }
                }
            }
            matched.put(best?.opt("liters") ?: JSONObject.NULL)
        }
    }
    return JSONObject().put("sessions", outSessions).put("matched", matched)
}
