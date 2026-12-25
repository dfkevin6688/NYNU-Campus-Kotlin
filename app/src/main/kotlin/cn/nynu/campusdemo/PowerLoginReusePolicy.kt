package cn.nynu.campusdemo

/**
 * Chooses the existing school-session source for an electricity read.
 * The policy never persists or logs a secret.
 */
internal object PowerLoginReusePolicy {
    internal enum class Source {
        WebViewSession,
        SavedAccount,
        InteractiveLoginRequired,
    }

    fun source(
        hasWebViewSession: Boolean,
        requestedAccount: String,
        savedOwner: String?,
        savedSecret: String?,
    ): Source {
        if (hasWebViewSession) return Source.WebViewSession
        val owner = savedOwner?.trim().orEmpty()
        if (owner.isNotEmpty() && !savedSecret.isNullOrEmpty() &&
            requestedAccount.equals(owner, ignoreCase = true)
        ) {
            return Source.SavedAccount
        }
        return Source.InteractiveLoginRequired
    }
}
