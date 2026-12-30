package cn.nynu.campusdemo.feature.learning

import java.security.MessageDigest
import org.json.JSONObject

/**
 * AND-004: one place for the learning (Chaoxing) principal digest and credential ownership rules.
 *
 * The digest is the existing rule: SHA-256 of the current service scope, NUL, and the trimmed
 * learning account (phone). A saved credential belongs to the confirmed learning principal only
 * when the digest of its stored owner under the same current scope equals that principal.
 */
const val LEARNING_PRINCIPAL = "learning.identity.principal"

fun learningPrincipal(scope: String, phone: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest((scope + "\u0000" + phone.trim()).toByteArray())
        .joinToString("") { "%02x".format(it) }

internal fun learningCredentialOwnedBy(scope: String?, confirmedPrincipal: String?, owner: String?): Boolean {
    if (scope.isNullOrBlank() || confirmedPrincipal.isNullOrBlank() || owner.isNullOrBlank()) return false
    return learningPrincipal(scope, owner) == confirmedPrincipal
}

fun learningLoginPending(lease: String?) = lease?.startsWith("pending:") == true

/** Auto-renew may load a saved learning credential only under a confirmed non-pending lease and owner. */
fun learningSavedOwnerAllowed(
    scope: String?,
    confirmedPrincipal: String?,
    lease: String?,
    owner: String?,
): Boolean = !lease.isNullOrBlank() && !learningLoginPending(lease) &&
    learningCredentialOwnedBy(scope, confirmedPrincipal, owner)

/** A projected cache is attributable only when it carries the exact confirmed principal digest. */
fun learningCachePrincipalMatches(cache: JSONObject?, confirmedPrincipal: String?): Boolean =
    !confirmedPrincipal.isNullOrBlank() && cache != null &&
        cache.optString("learningPrincipal") == confirmedPrincipal

/** Credential operations the login coordinator needs before a newly confirmed account becomes active. */
interface LearningLoginCredentialGate {
    /** Decrypted saved owner (phone), or null when nothing is saved / unreadable. */
    fun savedOwner(): String?

    /** Remove saved credential and remember/auto flags (LearningVault.forget). */
    fun forgetSaved(): Boolean

    /** Disable auto-renew as an additional lock when removal fails or is partial. */
    fun disableAutoRenew(): Boolean
}

data class LearningCredentialSettlement(
    /** True only when remember was requested and the saved owner already matches the confirmed principal. */
    val retained: Boolean,
    /** True when the obsolete/foreign credential was confirmed removed. */
    val cleared: Boolean,
    /** True when auto-renew was confirmed disabled. */
    val autoRenewDisabled: Boolean,
)

/**
 * Settle the credential store for a confirmed login principal before pending is released.
 *
 * - remember + saved owner matches the confirmed principal: keep it untouched.
 * - not remember, save failure, foreign/corrupt owner, or unreadable vault: try to remove the old
 *   credential and disable auto-renew. If physical removal fails, the durable confirmed principal
 *   still differs from the stored owner, so auto-login refuses it until the user retries cleanup
 *   or explicitly authenticates again. Never writes a new owner or relabels an unknown record.
 */
fun settleLearningLoginCredential(
    scope: String,
    principal: String,
    remember: Boolean,
    gate: LearningLoginCredentialGate?,
): LearningCredentialSettlement {
    if (gate == null) return LearningCredentialSettlement(retained = false, cleared = false, autoRenewDisabled = false)
    val owner = try {
        gate.savedOwner()
    } catch (_: Exception) {
        null
    }
    if (remember && learningCredentialOwnedBy(scope, principal, owner)) {
        return LearningCredentialSettlement(retained = true, cleared = false, autoRenewDisabled = false)
    }
    val cleared = try {
        gate.forgetSaved()
    } catch (_: Exception) {
        false
    }
    val disabled = try {
        gate.disableAutoRenew()
    } catch (_: Exception) {
        false
    }
    return LearningCredentialSettlement(retained = false, cleared = cleared, autoRenewDisabled = disabled)
}
