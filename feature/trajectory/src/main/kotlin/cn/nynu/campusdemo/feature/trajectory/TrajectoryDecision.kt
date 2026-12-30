package cn.nynu.campusdemo.feature.trajectory

enum class TimelineDecision { Mismatch, Rows, Empty, Retry }

fun trajectoryApiDecision(rows: String?, mismatch: Boolean): TimelineDecision = when {
    mismatch -> TimelineDecision.Mismatch
    rows == null -> TimelineDecision.Retry
    rows == "[]" -> TimelineDecision.Empty
    else -> TimelineDecision.Rows
}
