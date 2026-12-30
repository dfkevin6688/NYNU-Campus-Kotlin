package cn.nynu.campusdemo.compat

import java.util.function.Consumer
import java.util.function.Supplier

/** Local lifetime of the compatibility-only public catalogue client. Does not own its reads. */
internal class PublicCatalogueLifetime<Client : Any>(
    private val create: Supplier<Client>,
    private val release: Consumer<Client>,
) {
    private val lock = Any()
    private var client: Client? = null
    private var closed = false

    /** Legacy still initializes during startup; a native activity waits for an admitted old-page read. */
    fun startForHost(native: Boolean) {
        if (!native) use(Consumer { })
    }

    /** The WebView may request on its bridge thread while the Activity is destroyed on the UI thread. */
    fun use(start: Consumer<Client>) {
        synchronized(lock) {
            if (closed) return
            val current = client ?: create.get().also { client = it }
            start.accept(current)
        }
    }

    /** Close once, never create to shut down, and never reopen after destroy. */
    fun close() {
        val previous = synchronized(lock) {
            if (closed) return
            closed = true
            client.also { client = null }
        }
        previous?.let(release::accept)
    }
}
