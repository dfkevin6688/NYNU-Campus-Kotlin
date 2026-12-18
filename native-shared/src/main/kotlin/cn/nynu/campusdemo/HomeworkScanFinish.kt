package cn.nynu.campusdemo

import java.util.function.IntFunction

/**
 * Pure scan completion rules shared by both app variants. No authority over the
 * reader's navigation, request generation, or previously committed cache.
 */
object HomeworkScanFinish {
    enum class Status { COMPLETE, PARTIAL, FAILED }

    private val courseKey = Regex("[0-9]{1,20}:[0-9]{1,20}(?::[0-9]{1,20})?")

    @JvmStatic
    fun status(full: Boolean, confirmed: Int, selected: Int, firstIssue: String): Status = when {
        full && confirmed == 0 && firstIssue.isNotEmpty() -> Status.FAILED
        full && confirmed < selected -> Status.PARTIAL
        else -> Status.COMPLETE
    }

    @JvmStatic
    fun validKey(key: String): Boolean = courseKey.matches(key)

    @JvmStatic
    fun checkedKeys(full: Boolean, count: Int, keyAt: IntFunction<String>): List<String> {
        if (full) return emptyList() // Full scans use only the state machine's confirmed keys.
        val kept = ArrayList<String>()
        for (index in 0 until count) {
            val key = keyAt.apply(index)
            if (validKey(key)) kept += key
        }
        return kept
    }
}
