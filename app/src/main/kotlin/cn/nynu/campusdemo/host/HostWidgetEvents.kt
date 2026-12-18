package cn.nynu.campusdemo

import android.content.Intent
import android.webkit.WebView
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier

/** The app-owned widget callbacks only. The Android host owns the window and its existing checks. */
internal object HostWidgetEvents {
    internal fun interface Evaluate {
        fun send(script: String, acknowledged: Consumer<String?>)
    }

    @JvmStatic
    fun openLocalIntent(page: WebView?, intent: Intent?, widgetAction: String) {
        if (page == null || intent == null) return
        routeIntent(widgetAction, Supplier { intent.action }, Supplier { intent.getStringExtra("page") },
            Evaluate { script, callback -> page.evaluateJavascript(script) { callback.accept(it) } },
            Runnable { intent.action = Intent.ACTION_MAIN })
    }

    internal fun routeIntent(
        widgetAction: String,
        action: Supplier<String?>,
        desiredPage: Supplier<String?>,
        evaluate: Evaluate,
        acknowledge: Runnable,
    ) {
        val script = HostLocalIntent.script(widgetAction, "cn.nynu.campusdemo.SHORTCUT", action, desiredPage)
            ?: return
        evaluate.send(script, Consumer { result -> HostLocalIntent.markHandled(result, acknowledge) })
    }

    @JvmStatic
    fun pin(
        postToUi: Consumer<Runnable>,
        mayPin: BooleanSupplier,
        requestExistingPin: BooleanSupplier,
        showExistingFallback: Runnable,
    ) {
        postToUi.accept(Runnable {
            if (!mayPin.asBoolean) return@Runnable
            val requested = try {
                requestExistingPin.asBoolean
            } catch (_: IllegalStateException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            } catch (_: SecurityException) {
                false
            }
            if (!requested) showExistingFallback.run()
        })
    }
}
