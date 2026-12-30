package cn.nynu.campusdemo

import cn.nynu.campusdemo.host.ownsServiceEpoch

import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.core.model.validOwner
import cn.nynu.campusdemo.core.model.campusZone

/** Candidate display proof, intentionally JVM-only until the official result contains a trusted binding. */
internal fun ownsPrivateLoanView(mode: String, owner: String, scope: String, latest: String?, exiting: Boolean,
                                 trustedUpstreamBinding: Boolean = false): Boolean =
    trustedUpstreamBinding && mode == "personal" && validOwner(owner) && ownsServiceEpoch(scope, latest, exiting)

private val loanViewTime = DateTimeFormatter.ofPattern("yyyy/M/d HH:mm", Locale.ROOT).withZone(campusZone)

internal fun projectLibraryPersonal(input: JSONObject): JSONObject {
    val busy = input.optBoolean("busy")
    val message = (input.opt("message") as? String)?.trim()?.take(180).orEmpty()
    val out = JSONObject().put("busy", busy).put("message", message)
    val current = loanViewRows(input.optJSONArray("current"), "due", "到期")
    val history = loanViewRows(input.optJSONArray("history"), "returned", "归还")
    val hasResult = current != null && history != null
    out.put("state", when {
        busy -> "loading"
        !hasResult && (message.isNotBlank() || input.has("current") || input.has("history")) -> "error"
        !hasResult -> "initial"
        message.isNotBlank() -> "stale"
        else -> "ready"
    })
    if (hasResult) {
        val borrowed = checkNotNull(current)
        val returned = checkNotNull(history)
        out.put("current", borrowed).put("history", returned)
        val at = (input.opt("at") as? Number)?.toLong()?.takeIf { it in 1L..8_640_000_000_000_000L }
        at?.let { out.put("lastSync", loanViewTime.format(Instant.ofEpochMilli(it))) }
        out.put("truncated", input.optInt("currentTotal") > borrowed.length() ||
            input.optInt("historyTotal") > returned.length())
    }
    return out
}

private fun loanViewRows(rows: JSONArray?, key: String, dateLabel: String): JSONArray? {
    if (rows == null || rows.length() > 20) return null
    val mapped = JSONArray()
    for (index in 0 until rows.length()) {
        val row = rows.optJSONObject(index) ?: return null
        val title = (row.opt("title") as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 240 } ?: return null
        val date = (row.opt(key) as? String)?.trim()?.take(80).orEmpty()
        mapped.put(JSONObject().put("title", title).put("line", "$dateLabel："+ date.ifBlank { "未提供" }))
    }
    return mapped
}
