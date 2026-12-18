package cn.nynu.campusdemo

import android.content.Context
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import java.util.function.Consumer
import java.util.function.Supplier

/** App-owned view creation, attachment and assembly order. The host owns all page policies. */
object HostPageAssembly {
    @JvmStatic fun createRoot(context: Context): FrameLayout = FrameLayout(context)

    @JvmStatic
    fun open(
        context: Context,
        root: Supplier<FrameLayout>,
        currentPage: Supplier<WebView>,
        publish: Consumer<WebView>,
        prepareSettingsAndClients: Runnable,
        installExistingBridge: Runnable,
        configureSubclass: Runnable,
        loadApprovedLocalPage: Runnable,
    ) {
        assemble(
            Supplier { WebView(context) },
            publish,
            prepareSettingsAndClients,
            Runnable {
                root.get().addView(currentPage.get(), FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                ))
            },
            installExistingBridge,
            configureSubclass,
            loadApprovedLocalPage,
        )
    }

    /** Synchronous ordering shared by initial, automatic-recovery and manual-reopen paths. */
    @JvmStatic
    fun <Page : Any> assemble(
        create: Supplier<Page>,
        publish: Consumer<Page>,
        prepareSettingsAndClients: Runnable,
        attachCurrentPage: Runnable,
        installExistingBridge: Runnable,
        configureSubclass: Runnable,
        loadApprovedLocalPage: Runnable,
    ) {
        publish.accept(create.get())
        prepareSettingsAndClients.run()
        attachCurrentPage.run()
        installExistingBridge.run()
        configureSubclass.run()
        loadApprovedLocalPage.run()
    }
}
