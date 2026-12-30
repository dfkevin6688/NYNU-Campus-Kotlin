package cn.nynu.campusdemo.host

import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier
import org.json.JSONObject

/** Local UI wiring. Permissions, origin and account decisions are retained in MainActivity. */
internal object HostMainCallbacks {
    @JvmStatic
    fun postPageAction(enabled: Boolean, post: Consumer<Runnable>, allowed: BooleanSupplier, action: Runnable) {
        if (enabled) post.accept(Runnable { if (allowed.asBoolean) action.run() })
    }

    @JvmStatic
    fun accountFinished(
        release: Runnable, allow: BooleanSupplier, sink: Supplier<Consumer<String>?>,
        data: JSONObject?, issue: String?, auth: Boolean,
    ) {
        release.run()
        if (allow.asBoolean) show(sink) {
            "window.accountResult(${data?.toString() ?: "null"},${JSONObject.quote(issue)},$auth)"
        }
    }

    @JvmStatic
    fun accountStage(sink: Supplier<Consumer<String>?>, text: String?) =
        show(sink) { "window.accountStage(${JSONObject.quote(text)})" }

    @JvmStatic
    fun accountStep(sink: Supplier<Consumer<String>?>, text: String?) =
        show(sink) { "window.accountStep(${JSONObject.quote(text)})" }

    @JvmStatic
    fun accountIdentity(sink: Supplier<Consumer<String>?>, data: JSONObject?) =
        show(sink) { "window.accountProgress && window.accountProgress(${data?.toString() ?: "null"})" }

    private inline fun show(sink: Supplier<Consumer<String>?>, script: () -> String) {
        val target = sink.get() ?: return
        target.accept(script())
    }
}
