package cn.nynu.campusdemo

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.library.LibraryBrowserAddress
import cn.nynu.campusdemo.feature.library.LibraryBrowserRules
import cn.nynu.campusdemo.feature.library.readLibraryResource

class LibraryBrowserRulesTest {
    private val hosts = listOf("authserver.nynu.edu.cn", "mfindnynu.libsp.cn", "findnynu.libsp.cn",
        "lsp-s.chaoxing.com", "LSP-S.CHAOXING.COM", "other.invalid", null)
    private val ports = listOf(-1, 80, 443, 456)
    private val users = listOf(null, "fixture")

    @Test fun kotlinManualNavigationMatchesPriorJavaPolicy() {
        val paths = listOf(null, "/", "/find/sso/login/nynu/1", "/login_auth/cas/nysfxy/index", "/page")
        for (scheme in listOf("https", "HTTPS", "http", "file", null)) for (host in hosts) for (port in ports)
            for (user in users) for (path in paths) {
                val address = LibraryBrowserAddress(scheme, host, port, user, path)
                assertEquals(address.toString(), LibraryBrowserRuleOracle.navigation(scheme, host, user, port, path),
                    LibraryBrowserRules.navigation(address))
            }
    }

    @Test fun onlyExistingCleartextEntryCanBeUpgraded() {
        val paths = listOf("/login_auth/nysfxy/init", "/login_auth/cas/nysfxy/index", "/js/app.utils.js", null)
        for (scheme in listOf("https", "HTTP", "file", null)) for (host in hosts) for (port in ports)
            for (user in users) for (path in paths) for (main in listOf(true, false))
                for (verb in listOf("GET", "POST")) {
                    val address = LibraryBrowserAddress(scheme, host, port, user, path)
                    assertEquals(address.toString(), LibraryBrowserRuleOracle.upgradeInit(scheme, host, user, port, path, main, verb),
                        LibraryBrowserRules.upgradeInit(address, main, verb))
                    assertEquals(scheme.equals("http", true) && main && verb == "GET" &&
                        LibraryBrowserRuleOracle.navigation(scheme, host, user, port, path),
                        LibraryBrowserRules.cleartextMainFrame(address, main, verb))
                }
    }

    @Test fun staticResourceAndCookieConfirmationRulesMatchPriorJava() {
        val paths = listOf("/login_auth/cas/nysfxy/login", "/js/jquery-3.3.1.min.js", "/js/jquery-3.6.0.min.js",
            "/js/CXJSBridge.js", "/js/app.utils.js", "/other.js", null)
        for (host in hosts) for (port in ports) for (user in users) for (path in paths)
            for (main in listOf(true, false)) for (verb in listOf("GET", "POST")) for (query in listOf(true, false)) {
                val address = LibraryBrowserAddress("http", host, port, user, path)
                assertEquals(address.toString(), LibraryBrowserRuleOracle.resource(host, user, port, path, main, verb, query),
                    LibraryBrowserRules.resource(address, main, verb, query).name)
                assertEquals(LibraryBrowserRules.Resource.Block,
                    LibraryBrowserRules.resource(address.copy(scheme = "https"), main, verb, query))
            }
    }

    @Test fun bodySizeLimitRetainsExactBoundary() {
        val limit = LibraryBrowserRules.MAX_CAS_RESOURCE_BYTES
        val allowed = ByteArray(limit) { (it % 64).toByte() }
        assertArrayEquals(allowed, readLibraryResource(ByteArrayInputStream(allowed)))
        assertNull(readLibraryResource(ByteArrayInputStream(ByteArray(limit + 1))))
        assertArrayEquals(byteArrayOf(1, 2, 3), readLibraryResource(ByteArrayInputStream(byteArrayOf(1, 2, 3))))
        assertArrayEquals(ByteArray(0), readLibraryResource(ByteArrayInputStream(ByteArray(0))))
    }
}
