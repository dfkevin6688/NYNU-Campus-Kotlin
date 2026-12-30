package cn.nynu.campusdemo

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.Locale
import cn.nynu.campusdemo.feature.laundry.HostExternalAppHandoff
import androidx.core.net.toUri

/**
 * Kotlin host helpers extracted from MainActivity (host exit stage A): external-app targets and
 * the local camera capture intent/URI policy. Pure local handoff; no network or account state.
 */
object HostExternalIntents {
    /** Brings an existing Alipay mini-program task to the front if one is running. */
    @Suppress("DEPRECATION")
    @JvmStatic
    fun bringAlipayTaskToFront(context: Context): Boolean {
        return try {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
            val tasks = manager.getRunningTasks(30)
            var fallback: ActivityManager.RunningTaskInfo? = null
            for (task in tasks) {
                val top = task.topActivity ?: task.baseActivity ?: continue
                if (top.packageName != "com.eg.android.AlipayGphone") continue
                if (top.className.contains("XRiverActivity")) {
                    manager.moveTaskToFront(task.id, 0)
                    return true
                }
                if (fallback == null) fallback = task
            }
            if (fallback != null) {
                manager.moveTaskToFront(fallback.id, 0)
                true
            } else false
        } catch (_: Exception) {
            false
        }
    }

    /** Allow-list for U净 Alipay links: the alipays scheme, or https on a *.alipay.com host (≤ 8192). */
    @JvmStatic
    fun chooseAlipayTarget(paymentLink: String): HostExternalAppHandoff.Target<Intent> {
        val link = paymentLink.toUri()
        val scheme = link.scheme?.lowercase(Locale.ROOT) ?: ""
        val host = link.host?.lowercase(Locale.ROOT) ?: ""
        return when {
            paymentLink.length > 8192 -> HostExternalAppHandoff.Target(null, "U净返回的支付链接过长")
            scheme == "alipays" -> HostExternalAppHandoff.Target(
                Intent(Intent.ACTION_VIEW, link).setPackage("com.eg.android.AlipayGphone"), "",
            )
            scheme == "https" && host.endsWith(".alipay.com") ->
                HostExternalAppHandoff.Target(Intent(Intent.ACTION_VIEW, link), "")
            else -> HostExternalAppHandoff.Target(null, "U净返回的支付链接不可用")
        }
    }

    /** `ACTION_IMAGE_CAPTURE` targeting the existing UpdateFileProvider `shot.jpg` slot. */
    @JvmStatic
    fun cameraCaptureIntent(context: Context): Intent {
        val target = "content://${context.packageName}.updates/shot.jpg".toUri()
        return Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(android.provider.MediaStore.EXTRA_OUTPUT, target)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    /** Result URI for the camera fallback if the shot file exists and is non-empty. */
    @JvmStatic
    fun cameraFallbackUri(context: Context): Uri? {
        val shot = java.io.File(context.cacheDir, "shot.jpg")
        if (!shot.isFile || shot.length() <= 0L) return null
        return "content://${context.packageName}.updates/shot.jpg".toUri()
    }
}
