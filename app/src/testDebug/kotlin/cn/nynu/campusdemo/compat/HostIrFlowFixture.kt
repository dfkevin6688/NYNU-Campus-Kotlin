package cn.nynu.campusdemo.compat

import java.util.concurrent.Executor
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier
import org.json.JSONObject

// Historical pure test fixture; no real IR driver or WebView browser route.
internal class HostIrFlow(
    private val previewMode: BooleanSupplier,
    private val currentBridge: BooleanSupplier,
    private val worker: Executor,
    private val postToUi: Consumer<Runnable>,
    private val driverFactory: Supplier<Driver>,
    private val currentReplySurface: Supplier<Consumer<String>?>,
) {
    interface Driver {
        fun available(): Boolean
        fun send(payload: String?): String?
    }

    private var driver: Driver? = null

    fun supported(): Boolean = previewMode.asBoolean || ensureDriver().available()

    fun dispatch(request: String?, payload: String?) {
        if (!currentBridge.asBoolean || request == null || !requestId.matches(request)) return
        val preview = previewMode.asBoolean
        val device = ensureDriver()
        worker.execute(Runnable {
            val reply = if (preview) "ok|preview" else device.send(payload)
            postToUi.accept(Runnable {
                currentReplySurface.get()?.accept(
                    "window.acIrResult?.(${JSONObject.quote(request)},${JSONObject.quote(reply)})",
                )
            })
        })
    }

    private fun ensureDriver(): Driver = driver ?: driverFactory.get().also { driver = it }

    private companion object {
        val requestId = Regex("[0-9]{1,16}")
    }
}
