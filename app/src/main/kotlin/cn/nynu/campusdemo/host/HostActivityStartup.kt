package cn.nynu.campusdemo

import android.app.Activity
import android.widget.FrameLayout
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier

/** The local Activity startup order; service/vault construction stays with the existing host. */
internal object HostActivityStartup {
    @JvmStatic
    fun beforeServices(
        nativeHost: BooleanSupplier,
        warmLegacyHost: Runnable,
        debuggable: BooleanSupplier,
        applicationId: Supplier<String>,
        enableExistingDebugTools: Runnable,
        restoreAppearance: Runnable,
    ) {
        if (!nativeHost.asBoolean) warmLegacyHost.run()
        if (!nativeHost.asBoolean && debuggable.asBoolean && !applicationId.get().endsWith(".dev.legacy")) {
            enableExistingDebugTools.run()
        }
        restoreAppearance.run()
    }

    @JvmStatic
    fun mount(
        activity: Activity,
        nativeHost: BooleanSupplier,
        publishRoot: Consumer<FrameLayout>,
        openLegacyPage: Runnable,
    ) = mountRoot(Supplier { HostPageAssembly.createRoot(activity) }, nativeHost,
        publishRoot, Consumer { activity.setContentView(it) }, openLegacyPage)

    internal fun <Root : Any> mountRoot(
        makeRoot: Supplier<Root>,
        nativeHost: BooleanSupplier,
        publishRoot: Consumer<Root>,
        attachRoot: Consumer<Root>,
        openLegacyPage: Runnable,
    ) {
        val root = makeRoot.get()
        publishRoot.accept(root)
        attachRoot.accept(root)
        if (!nativeHost.asBoolean) openLegacyPage.run()
    }
}
