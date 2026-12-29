package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.library.nativeLibraryLaunch

class CampusServiceSurfaceTest {
    @Test fun routedUserEntrancesDoNotMountLocalWebUiForLearningToolsOrLibrary() {
        assertEquals(CampusServiceSurface.LEARNING, campusServiceSurface("tasks"))
        for (module in listOf("feedback", "settings", "catalogue", "guestCatalogue", "ac"))
            assertEquals(module, CampusServiceSurface.TOOL, campusServiceSurface(module))
        assertEquals("catalogue", nativeLibraryLaunch("")?.module)
        assertEquals("library", nativeLibraryLaunch("personal")?.module)
        for (module in listOf("power", "library", "water", "ujing", "cats"))
            assertEquals(module, CampusServiceSurface.FEATURE, campusServiceSurface(module))
        for (module in listOf("", "credentials", "home", "classroom", "curriculum", "trajectory"))
            assertNull(module, campusServiceSurface(module))
    }
}
