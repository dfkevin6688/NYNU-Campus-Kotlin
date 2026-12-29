package cn.nynu.campusdemo

import android.app.Activity
import android.widget.FrameLayout
import cn.nynu.campusdemo.LibrarySyncBoundary.Page
import java.lang.reflect.Modifier
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.learning.LearningVault

class LibrarySyncReplacementTest {
    @Test fun onlyTheNativeSessionConstructorAcceptsAnOwnedReadAndDirectResultCallback() {
        val host = LibrarySync.Host::class.java
        val type = LibrarySync::class.java
        val constructor = type.declaredConstructors.single()
        assertArrayEquals(arrayOf(Activity::class.java, host, FrameLayout::class.java,
            BooleanSupplier::class.java, LibrarySync.LoanReadLoop::class.java, Function2::class.java),
            constructor.parameterTypes)
        assertArrayEquals(arrayOf(Exception::class.java), constructor.exceptionTypes)
        assertEquals(Void.TYPE, type.getDeclaredMethod("start").returnType)
        assertTrue(Modifier.isFinal(type.modifiers))
        assertTrue(type.declaredConstructors.all { constructor ->
            constructor.parameterTypes.none { it.simpleName == "MainActivity" }
        })
        assertTrue(host.isAssignableFrom(ServiceActivity::class.java))
        assertFalse(host.isAssignableFrom(NativeServiceHostActivity::class.java))
        assertEquals(setOf("allowsLibraryReadPrincipal", "allowsServiceCallback", "schoolVault"),
            host.declaredMethods.map { it.name }.toSet())
        assertEquals(LearningVault::class.java, host.getMethod("schoolVault").returnType)
        val port = LibrarySync.LoanReadPort::class.java
        assertEquals("LibrarySync" + "$" + "LoanReadPort", port.name.substringAfterLast('.'))
        assertEquals(Void.TYPE, port.getMethod("evaluate", String::class.java, Consumer::class.java).returnType)
        assertEquals(Void.TYPE, LibrarySync.LoanReadLoop::class.java.getMethod(
            "step", String::class.java, port).returnType)
        assertEquals(Void.TYPE, port.getMethod("done", JSONObject::class.java).returnType)
    }

    @Test fun theLocalPageBridgeExposesNoPersonalLibraryActionsOrLegacyResultCallback() {
        val retired = setOf("libraryPersonalSync", "libraryPersonalRenew", "verifyLibraryLogin")
        val bridge = NativeServiceHostActivity.KotlinPageBridge::class.java
        assertTrue(bridge.methods.none { it.name in retired })
        assertTrue(ServiceActivity::class.java.methods.none { it.name == "librarySilentResult" })
    }

    @Test fun existingLibraryAndCasRoutesKeepTheirExactHostAndPort() {
        val rules = LibrarySyncBoundary
        assertEquals(Page.Library, rules.page("https", rules.LIBRARY, -1, null, "/"))
        assertEquals(Page.Cas, rules.page("https", rules.SCHOOL, 443, null, "/authserver/login"))
        assertEquals(Page.Blocked, rules.page("https", rules.LIBRARY, 8443, null, "/"))
        assertEquals(Page.Blocked, rules.page("https", "other.invalid", -1, null, "/"))
        assertEquals(Page.Blocked, rules.page("https", null, -1, null, "/"))
        assertEquals(Page.Blocked, rules.page("https", rules.LIBRARY, 443, "fixture", "/"))
    }

    @Test fun theExistingCleartextReturnIsTopLevelGetOnly() {
        val rules = LibrarySyncBoundary
        val ret = rules.page("http", rules.CALLBACK, 80, null, rules.RETURN_PATH)
        assertEquals(Page.Return, ret)
        assertTrue(rules.navigation(ret, "http", true, "GET"))
        assertFalse(rules.navigation(ret, "http", false, "GET"))
        assertFalse(rules.navigation(ret, "http", true, "POST"))
        assertEquals(Page.Blocked, rules.page("http", rules.CALLBACK, 80, null, "/elsewhere"))
        assertEquals(Page.Blocked, rules.page("http", rules.SCHOOL, 80, null, "/authserver/login"))
    }

    @Test fun credentialPhaseDoesNotApplyToAnotherLibraryPage() {
        val rules = LibrarySyncBoundary
        assertTrue(rules.credentialPage(Page.Cas, "/authserver/login"))
        assertFalse(rules.credentialPage(Page.Cas, "/different"))
        assertFalse(rules.credentialPage(Page.Library, "/authserver/login"))
        assertFalse(rules.credentialPage(Page.Return, "/authserver/login"))
    }

    @Test fun aHandedOffRenewalKeepsPollingOnLibraryPagesAndBlocksMainFrameLoginNavigation() {
        val rules = LibrarySyncBoundary
        assertTrue(rules.navigation(Page.Cas, "https", true, "GET"))
        assertTrue(rules.navigation(Page.Return, "http", true, "GET"))
        assertFalse(rules.navigation(Page.Cas, "https", true, "GET", writeHandedOff = true))
        assertFalse(rules.navigation(Page.Return, "http", true, "GET", writeHandedOff = true))
        assertFalse(rules.navigation(Page.ReturnOther, "https", true, "GET", writeHandedOff = true))
        assertTrue(rules.navigation(Page.Library, "https", true, "GET", writeHandedOff = true))
    }

    @Test fun wrappedAndPlainObjectsKeepLegacyMeaningAndMalformedInputFails() {
        val parse = LibrarySyncBoundary::parseObject
        val fixture = """{"flag":true}"""
        assertTrue(parse(fixture)!!.getBoolean("flag"))
        assertTrue(parse(JSONObject.quote(fixture))!!.getBoolean("flag"))
        assertEquals(0, parse(null)!!.length())
        assertNull(parse("null"))
        assertNull(parse("[]"))
        assertNull(parse("{"))
        assertNull(parse(JSONObject.quote("garbled")))
    }
}
