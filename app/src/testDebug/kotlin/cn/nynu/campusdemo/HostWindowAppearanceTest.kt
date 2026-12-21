package cn.nynu.campusdemo

import android.content.SharedPreferences
import android.content.res.Configuration
import android.view.View
import android.view.Window
import java.lang.reflect.Proxy
import java.util.function.Supplier
import org.junit.Assert.*
import org.junit.Test

class HostWindowAppearanceTest {
    @Test fun darkModeOnlyReadsTheSystemNightBits() {
        assertTrue(HostWindowAppearance.systemDark(Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_DESK))
        assertFalse(HostWindowAppearance.systemDark(Configuration.UI_MODE_NIGHT_NO or Configuration.UI_MODE_TYPE_CAR))
        assertFalse(HostWindowAppearance.systemDark(Configuration.UI_MODE_NIGHT_UNDEFINED))
    }

    @Suppress("DEPRECATION")
    @Test fun previousExactColorsAndAndroidBarFlagMaskStayUnchanged() {
        assertEquals(
            HostWindowAppearance.Bars(0xffe7edf7.toInt(),
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR),
            HostWindowAppearance.style(true),
        )
        assertEquals(HostWindowAppearance.Bars(0xff2b3036.toInt(), 0), HostWindowAppearance.style(false))
    }

    @Test fun coldStartReadsSamePrivatePreferenceAndDefaultBeforeTouchingWindow() {
        val order = mutableListOf<String>()
        val prefs = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            assertEquals("getBoolean", method.name)
            assertEquals("lightBars", args[0])
            assertEquals(true, args[1])
            order += "read"
            false
        } as SharedPreferences
        val stopped = IllegalStateException("synthetic window unavailable")
        try {
            HostWindowAppearance.restore(prefs, Supplier<Window> {
                order += "window"
                throw stopped
            })
            fail("window exceptions still propagate")
        } catch (error: IllegalStateException) {
            assertSame(stopped, error)
        }
        assertEquals(listOf("read","window"),order)
    }

    @Test fun choosingDoesNotPersistBeforeTheBarsAreApplied() {
        val stopped = IllegalStateException("synthetic window unavailable")
        var preferencesCalled = false
        var windowAttempts = 0
        repeat(2) { // Equal successive choices are still applied, just as on the old bridge.
            try {
                HostWindowAppearance.choose(true, Supplier<Window> {
                    windowAttempts++
                    throw stopped
                }, Supplier {
                    preferencesCalled = true
                    error("legacy preference write must not run after appearance failure")
                })
                fail("window exceptions still propagate")
            } catch (error: IllegalStateException) {
                assertSame(stopped, error)
            }
        }
        assertEquals(2, windowAttempts)
        assertFalse(preferencesCalled)
    }
}
