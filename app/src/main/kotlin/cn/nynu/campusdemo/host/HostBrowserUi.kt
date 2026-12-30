package cn.nynu.campusdemo

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import java.util.function.BiFunction
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Predicate
import java.util.function.Supplier
import cn.nynu.campusdemo.host.HostPickerCallbacks

/** Local Chrome UI only; the host retains its approved-page checks and platform grant creation. */
internal object HostBrowserUi {
    fun interface LaunchActivity {
        fun start(intent: Intent, request: Int)
    }

    @JvmStatic
    fun chrome(
        lease: HostPickerCallbacks<WebView, Array<Uri>>,
        ownsPage: Predicate<WebView>,
        authorizedCapture: Supplier<Intent>,
        activityRequest: Int,
        launch: LaunchActivity,
    ): WebChromeClient = object : WebChromeClient() {
        override fun onShowFileChooser(
            web: WebView?,
            callback: ValueCallback<Array<Uri>>,
            params: FileChooserParams,
        ): Boolean {
            return lease.launch(web, Consumer { callback.onReceiveValue(it) },
                BooleanSupplier { web != null && ownsPage.test(web) },
                Runnable {
                    dispatchChooser(
                        Supplier { params.createIntent() },
                        Consumer { it.addCategory(Intent.CATEGORY_OPENABLE) },
                        BooleanSupplier { params.isCaptureEnabled },
                        authorizedCapture,
                        BiFunction { pick, extra ->
                            Intent.createChooser(pick, "扫一扫")
                                .putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(extra))
                        },
                        Consumer { launch.start(it, activityRequest) },
                    )
                })
        }
    }

    internal fun <Choice : Any> dispatchChooser(
        create: Supplier<Choice>,
        markOpenable: Consumer<Choice>,
        wantsAuthorizedCapture: BooleanSupplier,
        capture: Supplier<Choice>,
        compose: BiFunction<Choice, Choice, Choice>,
        launch: Consumer<Choice>,
    ) {
        val primary = create.get()
        markOpenable.accept(primary)
        if (wantsAuthorizedCapture.asBoolean) {
            val approvedExtra = capture.get()
            val chooser = compose.apply(primary, approvedExtra)
            launch.accept(chooser)
        } else {
            launch.accept(primary)
        }
    }

    @JvmStatic
    fun changeBarTheme(host: Activity, light: Boolean, currentLocalPage: BooleanSupplier) {
        queueAppearance(light, Consumer { host.runOnUiThread(it) }, currentLocalPage, Consumer { chosen ->
            HostWindowAppearance.choose(chosen, Supplier { host.window }, Supplier {
                host.getPreferences(Context.MODE_PRIVATE)
            })
        })
    }

    internal fun queueAppearance(
        light: Boolean,
        postToUi: Consumer<Runnable>,
        currentLocalPage: BooleanSupplier,
        applyExistingChoice: Consumer<Boolean>,
    ) {
        postToUi.accept(Runnable {
            if (currentLocalPage.asBoolean) {
                applyExistingChoice.accept(light)
            }
        })
    }
}
