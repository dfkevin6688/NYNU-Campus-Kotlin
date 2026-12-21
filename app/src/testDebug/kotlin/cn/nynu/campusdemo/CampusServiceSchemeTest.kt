package cn.nynu.campusdemo

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class CampusServiceSchemeTest {
    @Test fun lightSurfacesAndSelectedStatesMatchTheServicePalette() {
        val light = campusServiceScheme(false)
        assertEquals(Color(0xFFE3EFFD), light.background)
        assertEquals(Color.White, light.surface)
        assertEquals(Color.White, light.surfaceContainer)
        assertEquals(Color.White, light.surfaceTint)
        assertEquals(Color(0xFF133550), light.onSurface)
        assertEquals(Color(0xFF526D85), light.onSurfaceVariant)
        assertEquals(Color(0xFF0864AC), light.primary)
        assertEquals(Color(0xFFD4E8FC), light.secondaryContainer)
        assertEquals(Color(0xFFDFEAF4), light.outlineVariant)
    }

    @Test fun darkSurfacesAndSelectedStatesMatchTheServicePalette() {
        val dark = campusServiceScheme(true)
        assertEquals(Color(0xFF102338), dark.background)
        assertEquals(Color(0xFF192F46), dark.surface)
        assertEquals(Color(0xFF192F46), dark.surfaceContainer)
        assertEquals(Color(0xFF192F46), dark.surfaceTint)
        assertEquals(Color(0xFFE6F4FF), dark.onSurface)
        assertEquals(Color(0xFFA9C1D7), dark.onSurfaceVariant)
        assertEquals(Color(0xFF9ED1FF), dark.primary)
        assertEquals(Color(0xFF254967), dark.secondaryContainer)
        assertEquals(Color(0xFF304860), dark.outlineVariant)
    }
}
