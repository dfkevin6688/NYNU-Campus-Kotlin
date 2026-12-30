package cn.nynu.campusdemo

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Toast
import java.util.function.BooleanSupplier
import androidx.core.net.toUri

/** Local Android presentation only: opens the existing fixed project link or changes the app underlay. */
internal object HostViewPresentation {
    @JvmStatic
    fun openProjectRepository(host: Activity, ownsLocalPage: BooleanSupplier) {
        host.runOnUiThread {
            launchProjectLink({ ownsLocalPage.asBoolean }, ActivityNotFoundException::class.java, {
                host.startActivity(
                    Intent(Intent.ACTION_VIEW, "https://github.com/dfkevin6688/NYNU-Campus-Kotlin".toUri())
                        .addCategory(Intent.CATEGORY_BROWSABLE),
                )
            }, {
                Toast.makeText(host, "找不到可打开 GitHub 的浏览器", Toast.LENGTH_SHORT).show()
            })
        }
    }

    internal fun launchProjectLink(
        ownsLocalPage: () -> Boolean,
        noHandler: Class<out Exception>,
        launch: () -> Unit,
        unavailable: () -> Unit,
    ) {
        if (!ownsLocalPage()) return
        try {
            launch()
        } catch (error: Exception) {
            if (!noHandler.isInstance(error)) throw error
            unavailable()
        }
    }

    @JvmStatic
    fun showUnderlay(page: View?, overlayVisible: Boolean) {
        updateUnderlay(page, overlayVisible,
            { view, visible -> view.visibility = if (visible) View.VISIBLE else View.INVISIBLE },
            { view, enabled ->
                view.importantForAccessibility = if (enabled) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            },
            View::bringToFront,
        )
    }

    internal fun <Page : Any> updateUnderlay(
        page: Page?,
        overlayVisible: Boolean,
        show: (Page, Boolean) -> Unit,
        enableAccessibility: (Page, Boolean) -> Unit,
        raise: (Page) -> Unit,
    ) {
        if (page == null) return
        show(page, !overlayVisible)
        enableAccessibility(page, !overlayVisible)
        if (!overlayVisible) raise(page)
    }
}
