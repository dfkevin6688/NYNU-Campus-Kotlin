package cn.nynu.campusdemo.host

import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier

/** Only UI transport, lifecycle, and the caller's existing display gate. */
internal class HostPageReadReply<Page : Any>(
    private val postToUi: Consumer<Runnable>,
    private val allowsCallback: BooleanSupplier,
    private val currentPage: Supplier<Page?>,
    private val hostAlive: BooleanSupplier,
    private val emit: BiConsumer<Page, String>,
) {
    fun post(block: Runnable) = postToUi.accept(block)

    fun allowsDisplay(): Boolean = allowsCallback.asBoolean

    fun deliver(script: () -> String) {
        val page = currentPage.get() ?: return
        if (hostAlive.asBoolean) emit.accept(page, script())
    }
}
