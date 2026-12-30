package cn.nynu.campusdemo.widget
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.core.model.validOwner
import cn.nynu.campusdemo.CampusWidget

internal const val CAMPUS_SHORTCUT_ACTION = "cn.nynu.campusdemo.SHORTCUT"

internal const val PANEL_ACTION = "cn.nynu.campusdemo.PANEL"

internal enum class CampusShortcut(val page: String) {
    HOME("home"), GRID("grid"), WATER("water"), LIBRARY("library"), CLIMATE("ac"),
    POWER("power"), WASH("ujing"), TASKS("tasks"), GRADES("grades"), ROOMS("rooms"),
    CATS("cats"), MAP("campus_map"), DRYER("dryer");
}

internal fun parseCampusShortcut(action: String?, page: String?): CampusShortcut? {
    val shortcut = CampusShortcut.entries.firstOrNull { it.page == page } ?: return null
    return when (action) {
        PANEL_ACTION -> shortcut.takeUnless { it == CampusShortcut.HOME }
        CampusWidget.OPEN -> shortcut.takeIf { it == CampusShortcut.HOME || it == CampusShortcut.GRID }
        CAMPUS_SHORTCUT_ACTION -> shortcut.takeIf {
            it == CampusShortcut.WATER || it == CampusShortcut.LIBRARY || it == CampusShortcut.CLIMATE
        }
        else -> null
    }
}

internal sealed interface CampusShortcutRoute {
    data object Wait : CampusShortcutRoute
    data class PublicTool(val module: String) : CampusShortcutRoute
    data class CampusPage(val destination: CampusShortcut) : CampusShortcutRoute
}

internal fun routeCampusShortcut(shortcut: CampusShortcut, login: LoginState, owner: String): CampusShortcutRoute {
    if (login == LoginState.Restoring) return CampusShortcutRoute.Wait
    if (validOwner(owner) && (login == LoginState.SignedIn || login == LoginState.Expired))
        return CampusShortcutRoute.CampusPage(shortcut)
    return when (shortcut) {
        CampusShortcut.LIBRARY -> CampusShortcutRoute.PublicTool("guestCatalogue")
        CampusShortcut.CLIMATE -> CampusShortcutRoute.PublicTool("ac")
        else -> CampusShortcutRoute.Wait
    }
}
