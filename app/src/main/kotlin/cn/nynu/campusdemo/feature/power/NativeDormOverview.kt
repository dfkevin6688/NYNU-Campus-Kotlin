package cn.nynu.campusdemo.feature.power

import org.json.JSONObject

/** The old picker supplies coordination only. It never supplies the native ledger. */
internal data class NativeDormCompatibility(val busy: Boolean, val issue: String) {
    companion object {
        fun from(wire: JSONObject) = NativeDormCompatibility(
            busy = wire.optBoolean("busy"),
            issue = wire.optString("issue", "").trim(),
        )
    }
}

internal data class NativeDormOverview(
    val display: NativeDormRefresh.Display,
    val compatibilityBusy: Boolean,
    val compatibilityIssue: String,
    val actionsReady: Boolean,
    val historyReady: Boolean,
)

/** An already verified local reading can render while the existing page handoff is still pending. */
internal fun presentNativeDormOverview(
    ownsPage: Boolean,
    ownsBinding: Boolean,
    display: NativeDormRefresh.Display,
    compatibility: NativeDormCompatibility?,
    legacyHint: String,
): NativeDormOverview? {
    if (!ownsPage) return null
    val scoped = if (ownsBinding) display else NativeDormRefresh.Display()
    if (compatibility == null && (scoped.room.isNullOrEmpty() || scoped.ledger?.last == null)) return null
    return NativeDormOverview(
        display = scoped,
        compatibilityBusy = compatibility?.busy == true,
        compatibilityIssue = if (compatibility == null) "" else legacyHint.ifBlank { compatibility.issue },
        actionsReady = compatibility != null,
        historyReady = compatibility != null || scoped.ledger?.last != null,
    )
}
