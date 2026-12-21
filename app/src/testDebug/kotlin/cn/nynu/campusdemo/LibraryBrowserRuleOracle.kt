package cn.nynu.campusdemo

import java.util.Locale

/**
 * Reference predicates copied from the legacy Java activity, with Android Uri getters as inputs.
 * Kotlin port (the old Java oracle is retired); the test keeps the same parity inputs.
 */
internal object LibraryBrowserRuleOracle {
    private val SCRIPTS = setOf(
        "/js/jquery-3.3.1.min.js", "/js/jquery-3.6.0.min.js", "/js/CXJSBridge.js", "/js/app.utils.js",
    )

    fun navigation(schemeValue: String?, host: String?, userInfo: String?, port: Int, path: String?): Boolean {
        val scheme = (schemeValue ?: "").lowercase(Locale.ROOT)
        if (host == null || userInfo != null) return false
        if (host.equals("authserver.nynu.edu.cn", ignoreCase = true) ||
            host.equals("mfindnynu.libsp.cn", ignoreCase = true)
        ) {
            return scheme == "https" && (port == -1 || port == 443)
        }
        if (host.equals("findnynu.libsp.cn", ignoreCase = true)) {
            return scheme == "https" && (port == -1 || port == 443) && path == "/find/sso/login/nynu/1"
        }
        if (!host.equals("lsp-s.chaoxing.com", ignoreCase = true)) return false
        if (scheme == "https") return port == -1 || port == 443
        return scheme == "http" && (port == -1 || port == 80) && path == "/login_auth/cas/nysfxy/index"
    }

    fun upgradeInit(
        scheme: String?, host: String?, userInfo: String?, port: Int, path: String?,
        mainFrame: Boolean, method: String?,
    ): Boolean = mainFrame && method == "GET" && scheme.equals("http", ignoreCase = true) &&
        host.equals("lsp-s.chaoxing.com", ignoreCase = true) && userInfo == null &&
        (port == -1 || port == 80) && path == "/login_auth/nysfxy/init"

    fun resource(
        host: String?, userInfo: String?, port: Int, path: String?, mainFrame: Boolean,
        method: String?, hasQuery: Boolean,
    ): String {
        val confirmLogin = path == "/login_auth/cas/nysfxy/login" && hasQuery
        if (mainFrame || method != "GET" || !host.equals("lsp-s.chaoxing.com", ignoreCase = true) ||
            userInfo != null || (port != -1 && port != 80) ||
            (!confirmLogin && (path == null || path !in SCRIPTS))
        ) {
            return "Block"
        }
        return if (confirmLogin) "Confirm" else "Script"
    }
}
