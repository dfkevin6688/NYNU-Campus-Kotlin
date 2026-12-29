package cn.nynu.campusdemo.feature.learning

import android.content.Context
import android.annotation.SuppressLint
import androidx.core.content.edit
import java.util.UUID
import org.json.JSONObject
import cn.nynu.campusdemo.feature.learning.learningAccountConnectedState
import cn.nynu.campusdemo.common.ExitFence
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.common.identityPrefs
import cn.nynu.campusdemo.services

/** A lease belongs to a local cache generation, not just to an account. */
internal const val LEARNING_IDENTITY_LEASE = "learning.identity.lease"
private const val LEARNING_PREVIOUS = "learning.identity.previous"
internal fun learningLoginPending(lease: String?) = lease?.startsWith("pending:") == true

internal data class LearningCacheLease(
    val scope: String, val revision: Long, val raw: String?, val identity: String? = null
)

internal fun learningIdentityConnected(old: JSONObject?, scope: String, principal: String): JSONObject =
    learningAccountConnectedState(old?.takeIf {
        principal.isNotBlank() && it.optString("learningPrincipal") == principal
    }, scope).put("learningPrincipal", principal)

internal data class LearningLoginLease(val scope: String, val revision: Long, val identity: String)

@SuppressLint("UseKtx")
internal fun Context.beginLearningLogin(scope: String): LearningLoginLease? {
    val revision = NativeExit.gate.revision
    val prefs = services()
    return NativeExit.gate.use(revision, { identityPrefs().getBoolean("pendingLogout", false) }, null) {
        if (scope.isBlank() || prefs.getString("scope", null) != scope) return@use null
        val identity = "pending:" + UUID.randomUUID()
        val edit = prefs.edit().putString(LEARNING_IDENTITY_LEASE, identity)
        prefs.getString(LEARNING_CACHE, null)?.let { edit.putString(LEARNING_PREVIOUS, it) }
        if (!edit.remove(LEARNING_CACHE).remove("tasks").commit()) return@use null
        NativeLearningLinks.clear()
        LearningLoginLease(scope, revision, identity)
    }
}

@SuppressLint("UseKtx")
internal fun Context.finishLearningLogin(
    lease: LearningLoginLease,
    phone: String,
    remember: Boolean = true,
    credentials: LearningLoginCredentialGate? = null,
): Boolean {
    val prefs = services()
    val principal = learningPrincipal(lease.scope, phone)
    return NativeExit.gate.use(lease.revision, { identityPrefs().getBoolean("pendingLogout", false) }, false) {
        if (prefs.getString("scope", null) != lease.scope ||
            prefs.getString(LEARNING_IDENTITY_LEASE, null) != lease.identity) return@use false
        // Credential ownership is settled before pending is released, so neither UI callbacks nor
        // a process interruption right after this commit can leave old credentials auto-usable.
        settleLearningLoginCredential(lease.scope, principal, remember, credentials)
        val previous = scopedLearningState(prefs.getString(LEARNING_PREVIOUS, null), lease.scope)
        previous?.put("learningPrincipal", prefs.getString(LEARNING_PRINCIPAL, "").orEmpty())
        val next = learningIdentityConnected(previous, lease.scope, principal)
        val editor = prefs.edit().putString(LEARNING_CACHE, next.toString()).putString(LEARNING_PRINCIPAL, principal)
            .putString(LEARNING_IDENTITY_LEASE, lease.identity.removePrefix("pending:")).remove(LEARNING_PREVIOUS)
        if (editor.commit()) true
        else {
            // SharedPreferences may have accepted the in-memory edit even if disk commit failed.
            prefs.edit().putString(LEARNING_IDENTITY_LEASE, lease.identity).remove(LEARNING_CACHE).apply()
            false
        }
    }
}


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
        if (learningLoginPending(lease.identity) || prefs.getString(LEARNING_IDENTITY_LEASE, null) != lease.identity)
            return@writeIfCurrent false
        if (seedOnly && (state != null || tasks == null || prefs.contains("tasks"))) return@writeIfCurrent false
        if (state == null && tasks == null) return@writeIfCurrent false
        if (state != null) {
            val parsed = runCatching { JSONObject(state) }.getOrNull()
            if (!learningCachePrincipalMatches(parsed, prefs.getString(LEARNING_PRINCIPAL, null)))
                return@writeIfCurrent false
        }
        prefs.edit {
            if (state != null) putString(LEARNING_CACHE, state)
            if (tasks != null) putString("tasks", tasks)
        }
        true
    }
}
