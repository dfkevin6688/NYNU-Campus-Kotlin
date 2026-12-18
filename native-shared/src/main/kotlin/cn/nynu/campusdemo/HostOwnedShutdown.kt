package cn.nynu.campusdemo

import java.util.concurrent.ExecutorService
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Synchronous host teardown. The Android caller owns physical view calls and super.onDestroy().
 * This deliberately keeps the old stopping-on-exception and repeat-cleanup behavior.
 */
object HostOwnedShutdown {
    @JvmStatic
    fun <Page : Any> run(
        closeInbox: Runnable,
        invalidateBridge: Runnable,
        reportWorker: ExecutorService,
        closePageServices: Runnable,
        takeCurrentPage: Supplier<Page?>,
        disposePage: Consumer<Page>,
    ) {
        closeInbox.run()
        invalidateBridge.run()
        reportWorker.shutdownNow()
        closePageServices.run()
        val old = takeCurrentPage.get() ?: return
        disposePage.accept(old)
    }
}
