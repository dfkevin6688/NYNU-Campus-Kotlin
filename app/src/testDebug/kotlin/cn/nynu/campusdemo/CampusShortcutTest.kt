package cn.nynu.campusdemo

import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.widget.CAMPUS_SHORTCUT_ACTION
import cn.nynu.campusdemo.widget.CampusShortcut
import cn.nynu.campusdemo.widget.CampusShortcutRoute
import cn.nynu.campusdemo.widget.parseCampusShortcut
import cn.nynu.campusdemo.widget.routeCampusShortcut

class CampusShortcutTest {
    @Test fun strictActionAndPageAllowlistSeparatesWidgetAndLauncher() {
        assertEquals(CampusShortcut.GRID, parseCampusShortcut(CampusWidget.OPEN, "grid"))
        assertEquals(CampusShortcut.HOME, parseCampusShortcut(CampusWidget.OPEN, "home"))
        assertEquals(CampusShortcut.LIBRARY, parseCampusShortcut(CAMPUS_SHORTCUT_ACTION, "library"))
        assertEquals(CampusShortcut.CLIMATE, parseCampusShortcut(CAMPUS_SHORTCUT_ACTION, "ac"))
        assertEquals(CampusShortcut.WATER, parseCampusShortcut(CAMPUS_SHORTCUT_ACTION, "water"))
        assertNull(parseCampusShortcut(CampusWidget.OPEN, "library"))
        assertNull(parseCampusShortcut(CampusWidget.OPEN, "water"))
        assertNull(parseCampusShortcut(CAMPUS_SHORTCUT_ACTION, "home"))
        assertNull(parseCampusShortcut(CAMPUS_SHORTCUT_ACTION, "library/personal"))
        assertNull(parseCampusShortcut("android.intent.action.MAIN", "library"))
        assertNull(parseCampusShortcut(CAMPUS_SHORTCUT_ACTION, null))
    }

    @Test fun waitingForCampusIdentityDoesNotLoadAFormerAccountOrDispatchAnything() {
        for (shortcut in CampusShortcut.entries)
            assertEquals(CampusShortcutRoute.Wait, routeCampusShortcut(shortcut, LoginState.Restoring, "previous"))
    }

    @Test fun signedOutOnlyOpensExplicitPublicAndLocalScreens() {
        assertEquals(CampusShortcutRoute.PublicTool("guestCatalogue"),
            routeCampusShortcut(CampusShortcut.LIBRARY, LoginState.SignedOut, ""))
        assertEquals(CampusShortcutRoute.PublicTool("ac"),
            routeCampusShortcut(CampusShortcut.CLIMATE, LoginState.SignedOut, ""))
        for (shortcut in listOf(CampusShortcut.WATER, CampusShortcut.GRID, CampusShortcut.HOME))
            assertEquals(CampusShortcutRoute.Wait, routeCampusShortcut(shortcut, LoginState.SignedOut, ""))
    }

    @Test fun corruptOrLaggingIdentityCannotOpenTheMemberBranch() {
        for (status in listOf(LoginState.ReadFailure, LoginState.SignedOut)) {
            assertEquals(CampusShortcutRoute.Wait, routeCampusShortcut(CampusShortcut.WATER, status, "previous"))
            assertEquals(CampusShortcutRoute.PublicTool("guestCatalogue"),
                routeCampusShortcut(CampusShortcut.LIBRARY, status, "previous"))
        }
        assertEquals(CampusShortcutRoute.Wait, routeCampusShortcut(CampusShortcut.WATER, LoginState.SignedIn, ""))
    }

    @Test fun verifiedMemberUsesExistingNavigationForEachTarget() {
        for (shortcut in CampusShortcut.entries)
            assertEquals(CampusShortcutRoute.CampusPage(shortcut),
                routeCampusShortcut(shortcut, LoginState.SignedIn, "synthetic-member"))
    }
}
