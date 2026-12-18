package cn.nynu.campusdemo

import java.util.function.Supplier
import org.json.JSONObject

/** Local host intent projection only; the Android/WebView dispatch stays in MainActivity. */
object HostLocalIntent {
    private val shortcutPage = Regex("[a-z-]{2,16}")

    @JvmStatic
    fun script(
        widgetAction: String,
        shortcutAction: String,
        action: Supplier<String?>,
        requestedPage: Supplier<String?>,
    ): String? {
        val widget = widgetAction == action.get()
        val shortcut = shortcutAction == action.get()
        if (!widget && !shortcut) return null
        val page = requestedPage.get() ?: return null
        if (widget) {
            if (page != "home" && page != "grid") return null
        } else if (!shortcutPage.matches(page)) {
            return null
        }
        val callback = if (widget) "openWidgetPage" else "openShortcutPage"
        return "typeof window.$callback === 'function' && (window.$callback(${JSONObject.quote(page)}),true)"
    }

    @JvmStatic
    fun markHandled(result: String?, acknowledge: Runnable) {
        if (result == "true") acknowledge.run()
    }
}
