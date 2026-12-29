package cn.nynu.campusdemo.feature.library

import java.util.Locale

/** Exact provider navigation boundary for the manual library authentication window. */
internal data class LibraryBrowserAddress(
    val scheme: String?, val host: String?, val port: Int, val userInfo: String?, val path: String?
)

internal object LibraryBrowserRules {
    const val SCHOOL = "authserver.nynu.edu.cn"
    const val CALLBACK = "lsp-s.chaoxing.com"
    const val LIBRARY = "mfindnynu.libsp.cn"
    private const val SSO = "findnynu.libsp.cn"
    private const val RETURN_PATH = "/login_auth/cas/nysfxy/index"
    private const val INIT_PATH = "/login_auth/nysfxy/init"
    private const val CONFIRM_PATH = "/login_auth/cas/nysfxy/login"
    private val scripts = setOf("/js/jquery-3.3.1.min.js", "/js/jquery-3.6.0.min.js", "/js/CXJSBridge.js", "/js/app.utils.js")
    const val MAX_CAS_RESOURCE_BYTES = 512 * 1024

    enum class Resource { Block, Script, Confirm }

    private fun LibraryBrowserAddress.httpsPort() = port == -1 || port == 443
    private fun LibraryBrowserAddress.httpPort() = port == -1 || port == 80
    private fun LibraryBrowserAddress.callback() = CALLBACK.equals(host, ignoreCase = true)

    fun navigation(url: LibraryBrowserAddress): Boolean {
        val scheme = url.scheme?.lowercase(Locale.ROOT).orEmpty()
        if (url.host == null || url.userInfo != null) return false
        if (SCHOOL.equals(url.host, ignoreCase = true) || LIBRARY.equals(url.host, ignoreCase = true))
            return scheme == "https" && url.httpsPort()
        if (SSO.equals(url.host, ignoreCase = true))
            return scheme == "https" && url.httpsPort() && url.path == "/find/sso/login/nynu/1"
        if (!url.callback()) return false
        return if (scheme == "https") url.httpsPort()
            else scheme == "http" && url.httpPort() && url.path == RETURN_PATH
    }

    fun cleartextMainFrame(url: LibraryBrowserAddress, main: Boolean, method: String) =
        url.scheme.equals("http", ignoreCase = true) && main && method == "GET" && navigation(url)

    fun upgradeInit(url: LibraryBrowserAddress, main: Boolean, method: String): Boolean =
        main && method == "GET" && url.scheme.equals("http", ignoreCase = true) && url.callback() &&
            url.userInfo == null && url.httpPort() && url.path == INIT_PATH

    fun resource(url: LibraryBrowserAddress, main: Boolean, method: String, hasQuery: Boolean): Resource {
        if (!url.scheme.equals("http", ignoreCase = true) || main || method != "GET" || !url.callback() ||
            url.userInfo != null || !url.httpPort()) return Resource.Block
        if (url.path == CONFIRM_PATH && hasQuery) return Resource.Confirm
        return if (url.path in scripts) Resource.Script else Resource.Block
    }
}
