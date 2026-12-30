package cn.nynu.campusdemo

import cn.nynu.campusdemo.host.CompatibilityToolTarget

import cn.nynu.campusdemo.host.CompatibilityToolLaunch

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.library.LibraryLaunchRoute
import cn.nynu.campusdemo.feature.library.nativeLibraryLaunch
import cn.nynu.campusdemo.feature.library.showNativePersonalLibrary

class LibraryLaunchRouteTest {
    @Test fun defaultIsNativeCatalogueAndOnlyExplicitPersonalCanUseCompatibilityHost() {
        assertEquals(LibraryLaunchRoute.PUBLIC_CATALOGUE, nativeLibraryLaunch(""))
        assertEquals("catalogue", nativeLibraryLaunch("")?.module)
        assertEquals(LibraryLaunchRoute.PERSONAL, nativeLibraryLaunch("personal"))
        assertEquals("library", nativeLibraryLaunch("personal")?.module)
        for (retired in listOf(null, "full", "filters", "search:sample", "personal ", "Personal")) {
            assertNull(nativeLibraryLaunch(retired))
        }
    }

    @Test fun compatibilityLaunchAdmitsOnlyCurrentPageAndCanBeReusedAfterReturn() {
        val launcher = CompatibilityToolLaunch()
        val starts = mutableListOf<String>()
        assertFalse(launcher.open(CompatibilityToolTarget.PUBLIC_CATALOGUE, { false }, starts::add))
        assertTrue(launcher.open(CompatibilityToolTarget.PUBLIC_CATALOGUE, { true }, starts::add))
        assertFalse(launcher.open(CompatibilityToolTarget.PUBLIC_CATALOGUE, { true }, starts::add))
        assertEquals(listOf("catalogue"), starts)
        launcher.resume()
        assertFalse(launcher.open(CompatibilityToolTarget.PUBLIC_CATALOGUE, { false }, starts::add))
        assertTrue(launcher.open(CompatibilityToolTarget.PUBLIC_CATALOGUE, { true }, starts::add))
        assertEquals(listOf("catalogue","catalogue"), starts)
    }

    @Test fun fallbackAndMalformedDisplayCannotExposePublicRoot() {
        fun check(raw: String) = showNativePersonalLibrary(JSONObject(raw))
        assertFalse(showNativePersonalLibrary(null))
        assertFalse(check("""{"web":true,"data":{}}"""))
        assertFalse(check("""{"web":true,"libraryPersonalReady":"true","data":{}}"""))
        assertFalse(check("""{"web":"true","libraryPersonalReady":true,"data":{}}"""))
        assertFalse(check("""{"web":false,"libraryPersonalReady":true,"data":{}}"""))
        assertFalse(check("""{"web":true,"libraryPersonalReady":true,"data":null}"""))
        assertTrue(check("""{"web":true,"libraryPersonalReady":true,"data":{}}"""))
    }
}
