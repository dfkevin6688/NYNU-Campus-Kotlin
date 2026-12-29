package cn.nynu.campusdemo.feature.learning

import org.json.JSONObject

/** Main-thread signals coalesce; becoming busy or hidden never consumes the local reload. */
internal class LearningLocalResume {
    private var visible = false
    private var dirty = false

    fun resume() { visible = true; dirty = true }
    fun stop() { visible = false }
    fun changed() { dirty = true }

    fun drain(current: Boolean, busy: Boolean): Boolean {
        if (!visible || !dirty || !current || busy) return false
        dirty = false
        return true
    }
}

internal class LearningSnapshotVersion {
    private var known = false
    private var previous: String? = null

    /** False means the open UI still represents exactly the same local snapshot. */
    fun observe(raw: String?): Boolean {
        if (known && previous == raw) return false
        known = true
        previous = raw
        return true
    }
}

internal fun learningAuthRestored(state: JSONObject?, scope: String): Boolean =
    state != null && scope.isNotEmpty() && state.optString("scope") == scope &&
        state.opt("connected") == true && state.opt("authRequired") == false
