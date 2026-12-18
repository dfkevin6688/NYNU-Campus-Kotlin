package cn.nynu.campusdemo

import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier
import org.json.JSONObject

/** App UI adapters only. The existing bridge still classifies and validates the upstream requests. */
internal object HostIlifeBridge {
    @JvmStatic
    fun dispatch(isRead: BooleanSupplier, read: Runnable, other: Runnable) {
        if (isRead.asBoolean) read.run() else other.run()
    }

    /** [launch] is only called by the existing flow after it has validated the user action. */
    @JvmStatic
    fun openBrowser(postToUi: Consumer<Runnable>, launch: Runnable, unavailable: Runnable) {
        postToUi.accept(Runnable {
            try {
                launch.run()
            } catch (_: Exception) {
                unavailable.run()
            }
        })
    }

    class Page<T : Any>(
        private val currentPage: Supplier<T?>,
        private val hostAlive: BooleanSupplier,
        private val postToUi: Consumer<Runnable>,
        private val emit: BiConsumer<T, String>,
    ) {
        fun canReply(extra: BooleanSupplier): Boolean =
            extra.asBoolean && canReply()

        fun canReply(): Boolean = currentPage.get() != null && hostAlive.asBoolean

        fun evaluate(script: String) {
            val target = currentPage.get() ?: return
            if (hostAlive.asBoolean) emit.accept(target, script)
        }

        fun progress(item: JSONObject) {
            try {
                val js = progressScript(item)
                postToUi.accept(Runnable { evaluate(js) })
            } catch (_: Exception) {
                // Match the legacy UI event's best-effort preparation and posting.
            }
        }
    }

    internal fun progressScript(item: JSONObject): String =
        "(function(i){window.waterPointsProgress&&window.waterPointsProgress(i);" +
            "window.pointsProgress&&window.pointsProgress(i)})(JSON.parse(" +
            JSONObject.quote(item.toString()) + "))"
}
