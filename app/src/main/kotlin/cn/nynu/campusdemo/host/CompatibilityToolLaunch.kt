package cn.nynu.campusdemo.host
import cn.nynu.campusdemo.feature.library.LibraryLaunchRoute

internal enum class CompatibilityToolTarget(val module: String) {
    PUBLIC_CATALOGUE(LibraryLaunchRoute.PUBLIC_CATALOGUE.module), CLIMATE("ac"), TIMETABLE("grid"),
}

/** Only a currently resumed, owning local page can ask for the fixed native tool. */
internal class CompatibilityToolLaunch {
    private var pending = false

    fun resume() { pending = false }

    fun open(target: CompatibilityToolTarget, current: () -> Boolean, launch: (String) -> Unit): Boolean {
        if (pending || !current()) return false
        pending = true
        return try {
            launch(target.module)
            true
        } catch (_: android.content.ActivityNotFoundException) {
            pending = false
            false
        }
    }
}
