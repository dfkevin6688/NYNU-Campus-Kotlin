package cn.nynu.campusdemo.host

import java.util.function.Consumer
import java.util.function.Supplier
import cn.nynu.campusdemo.HostPageRecovery

/** Single UI-thread slot for an already approved account reader; it makes no login decisions. */
internal class HostAccountReadLifetime<Read : Any>(
    private val onStart: (Read) -> Unit,
    private val onClose: (Read) -> Unit,
) {
    var current: Read? = null
        private set

    fun start(read: Read) {
        current = read
        onStart(read)
    }

    fun clear() { current = null }

    fun close() { current?.let(onClose) }

    fun closeAndClear() {
        close()
        clear()
    }

    fun releaseForRecovery(recovery: HostPageRecovery, clearSibling: Runnable, release: (Read) -> Unit) =
        recovery.releasePageReads(clearSibling, Supplier { current }, Consumer { clear() }, Consumer(release))
}
