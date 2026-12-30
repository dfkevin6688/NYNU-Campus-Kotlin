package cn.nynu.campusdemo.host

/** One transport for the mounted Activity, without creating it just to render an app-local native view. */
internal class HostServiceTransportLifetime<Client : Any>(private val release: (Client) -> Unit) {
    private val monitor = Any()
    private var factory: (() -> Client)? = null
    private var client: Client? = null
    private var closed = false

    fun start(nativeHost: Boolean, create: () -> Client) {
        synchronized(monitor) {
            if (closed || factory != null) return
            factory = create
            if (!nativeHost) client = create()
        }
    }

    /** Native bridge threads may request concurrently; only successful initialization is published. */
    fun open(): Client? = synchronized(monitor) {
        if (closed) return@synchronized null
        client ?: factory?.invoke()?.also { client = it }
    }

    /** Cancelling existing work must not start a transport just to cancel it. */
    fun existing(): Client? = synchronized(monitor) { client }

    fun close() {
        val previous = synchronized(monitor) {
            if (closed) return
            closed = true
            factory = null
            client.also { client = null }
        }
        previous?.let(release)
    }
}
