package cn.nynu.campusdemo

import android.webkit.WebView
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier
import org.json.JSONObject

/** The app-owned compatibility page lifecycle. Android and the host still own all access checks. */
object HostLocalPageEvents {
    fun interface Evaluate {
        fun send(script: String, result: Consumer<String?>?)
    }

    @JvmStatic fun systemTheme(page: WebView?) = refreshTheme(page?.evaluator())

    @JvmStatic
    fun onResume(page: Supplier<WebView?>, allowsRefresh: BooleanSupplier) =
        resume(Supplier { page.get()?.evaluator() }, allowsRefresh)

    @JvmStatic
    fun onPageReady(
        page: WebView,
        approvedCurrentPage: Boolean,
        nativeHost: BooleanSupplier,
        markReady: Runnable,
        consumeRecovery: Supplier<String?>,
        openLocalIntent: Runnable,
    ) = ready(approvedCurrentPage, nativeHost, markReady, consumeRecovery, openLocalIntent, page.evaluator())

    @JvmStatic
    fun onBack(
        nativeHost: BooleanSupplier,
        cancelActiveVerificationUi: BooleanSupplier,
        page: Supplier<WebView?>,
        fallback: Runnable,
    ) = back(nativeHost, cancelActiveVerificationUi, Supplier { page.get()?.evaluator() }, fallback)

    @JvmSynthetic
    fun refreshTheme(evaluate: Evaluate?) {
        evaluate?.send("window.refreshSystemTheme && window.refreshSystemTheme()", null)
    }

    @JvmSynthetic
    fun resume(currentPage: Supplier<Evaluate?>, allowsRefresh: BooleanSupplier) {
        refreshTheme(currentPage.get())
        if (currentPage.get() != null && allowsRefresh.asBoolean) {
            currentPage.get()?.send("window.refreshVisibleData && window.refreshVisibleData()", null)
        }
    }

    @JvmSynthetic
    fun ready(
        approvedCurrentPage: Boolean,
        nativeHost: BooleanSupplier,
        markReady: Runnable,
        consumeRecovery: Supplier<String?>,
        openLocalIntent: Runnable,
        evaluate: Evaluate,
    ) {
        if (!approvedCurrentPage) return
        if (nativeHost.asBoolean) markReady.run()
        val recovered = consumeRecovery.get()
        if (recovered == null) {
            openLocalIntent.run()
        } else {
            evaluate.send(
                "window.accountRendererRecovered && window.accountRendererRecovered(${JSONObject.quote(recovered)})",
                null,
            )
        }
    }

    @JvmSynthetic
    fun back(
        nativeHost: BooleanSupplier,
        cancelActiveVerificationUi: BooleanSupplier,
        currentPage: Supplier<Evaluate?>,
        fallback: Runnable,
    ) {
        if (nativeHost.asBoolean) {
            fallback.run()
            return
        }
        if (cancelActiveVerificationUi.asBoolean) return
        val evaluate = currentPage.get()
        if (evaluate == null) fallback.run()
        else evaluate.send("window.dismissOrHome && window.dismissOrHome()", Consumer { outcome ->
            if (outcome != "true") fallback.run()
        })
    }

    private fun WebView.evaluator() = Evaluate { script, callback ->
        evaluateJavascript(script, if (callback == null) null else { value -> callback.accept(value) })
    }
}
