package cn.nynu.campusdemo.feature.library

import org.json.JSONObject

internal enum class LibraryLaunchRoute(val module: String) {
    PUBLIC_CATALOGUE("catalogue"),
    PERSONAL("library"),
}

// The original public web search is no longer a Debug destination.
internal fun nativeLibraryLaunch(command: String?): LibraryLaunchRoute? = when (command) {
    "" -> LibraryLaunchRoute.PUBLIC_CATALOGUE
    "personal" -> LibraryLaunchRoute.PERSONAL
    else -> null
}

// The currently scoped page must explicitly confirm the retained personal UI before it is shown.
internal fun showNativePersonalLibrary(payload: JSONObject?): Boolean =
    payload != null && payload.opt("libraryPersonalReady") == true && payload.opt("web") == true &&
        payload.optJSONObject("data") != null
