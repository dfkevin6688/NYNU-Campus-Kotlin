package cn.nynu.campusdemo

/** Owns the existing WebVPN fallback on the WebView's handler thread. */
internal class SchoolPortalFallback(
    private val post: (Runnable) -> Unit,
    private val postDelayed: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
) {
    private var deadline: Runnable? = null
    private var queued: Runnable? = null

    val directEntryPending: Boolean get() = deadline != null

    fun arm(onTimeout: () -> Unit) {
        cancel()
        val timer = object : Runnable {
            override fun run() {
                if (deadline === this) onTimeout()
            }
        }
        deadline = timer
        postDelayed(timer, 8_000L)
    }

    fun retry(isCurrent: () -> Boolean, openPortal: () -> Unit): Boolean {
        if (!directEntryPending || !isCurrent()) return false
        cancel()
        val action = object : Runnable {
            override fun run() {
                if (queued !== this) return
                queued = null
                if (isCurrent()) openPortal()
            }
        }
        queued = action
        post(action)
        return true
    }

    fun cancel() {
        deadline?.let(remove)
        queued?.let(remove)
        deadline = null
        queued = null
    }
}
