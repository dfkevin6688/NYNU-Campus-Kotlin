package cn.nynu.campusdemo

import android.content.Context
import androidx.core.content.edit

/** A lease belongs to a local cache generation, not just to an account. */
internal data class LearningCacheLease(val scope: String, val revision: Long, val raw: String?)

internal fun LearningCacheLease.writeIfCurrent(
    fence: ExitFence, pending: () -> Boolean, currentScope: () -> String?,
    currentRaw: () -> String?, write: () -> Boolean
): Boolean = fence.use(revision, pending, false) {
    scope.isNotBlank() && currentScope() == scope && currentRaw() == raw && write()
}

/** Publish the sync state and the home snapshot in one scoped in-memory preferences edit. */
internal fun Context.publishLearningCache(
    lease: LearningCacheLease, scopeKey: String, state: String?, tasks: String?, seedOnly: Boolean = false
): Boolean {
    val prefs = services()
    return lease.writeIfCurrent(NativeExit.gate, { identityPrefs().getBoolean("pendingLogout", false) },
        { prefs.getString(scopeKey, null) }, { prefs.getString(LEARNING_CACHE, null) }) {
        if (seedOnly && (state != null || tasks == null || prefs.contains("tasks"))) return@writeIfCurrent false
        if (state == null && tasks == null) return@writeIfCurrent false
        prefs.edit {
            if (state != null) putString(LEARNING_CACHE, state)
            if (tasks != null) putString("tasks", tasks)
        }
        true
    }
}
