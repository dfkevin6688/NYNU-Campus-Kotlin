package cn.nynu.campusdemo

internal const val CAMPUS_SHORTCUT_ACTION = "cn.nynu.campusdemo.SHORTCUT"

internal enum class CampusShortcut(val page: String) {
    HOME("home"), GRID("grid"), WATER("water"), LIBRARY("library"), CLIMATE("ac");
}

internal fun parseCampusShortcut(action: String?, page: String?): CampusShortcut? {
    val shortcut = CampusShortcut.entries.firstOrNull { it.page == page } ?: return null
    return when (action) {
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
