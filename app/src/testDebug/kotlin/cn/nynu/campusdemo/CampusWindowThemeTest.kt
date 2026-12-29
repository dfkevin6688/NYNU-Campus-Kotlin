package cn.nynu.campusdemo

import android.app.UiModeManager
import org.junit.Assert.assertEquals
import org.junit.Test
import cn.nynu.campusdemo.common.CampusWindowTheme

class CampusWindowThemeTest {
    @Test fun storedAppearanceMapsToTheMatchingPerAppNightMode() {
        assertEquals(UiModeManager.MODE_NIGHT_YES, CampusWindowTheme.desiredSystemNightMode("深色"))
        assertEquals(UiModeManager.MODE_NIGHT_NO, CampusWindowTheme.desiredSystemNightMode("浅色"))
        assertEquals(UiModeManager.MODE_NIGHT_AUTO, CampusWindowTheme.desiredSystemNightMode("跟随系统"))
        assertEquals(UiModeManager.MODE_NIGHT_AUTO, CampusWindowTheme.desiredSystemNightMode(""))
    }

    @Test fun windowBackgroundsMatchTheExistingLightPaletteAndDarkFirstFrame() {
        assertEquals(0xFFFFFFFF.toInt(), CampusWindowTheme.windowBackgroundColor(dark = false))
        assertEquals(0xFFF4F2E8.toInt(), CampusWindowTheme.windowBackgroundColor(dark = false, launch = true))
        assertEquals(0xFF102338.toInt(), CampusWindowTheme.windowBackgroundColor(dark = true))
        assertEquals(0xFF102338.toInt(), CampusWindowTheme.windowBackgroundColor(dark = true, launch = true))
    }
}
