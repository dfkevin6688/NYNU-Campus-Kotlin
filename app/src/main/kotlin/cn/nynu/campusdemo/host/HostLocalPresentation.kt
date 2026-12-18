package cn.nynu.campusdemo

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Predicate

/** Purely local widgets and system feedback. The host still owns the trusted-page checks. */
internal object HostLocalPresentation {
    @JvmStatic
    fun showRendererRetry(
        host: Activity,
        parent: FrameLayout,
        canReopen: BooleanSupplier,
        reopen: Runnable,
    ) {
        val button = Button(host).apply { text = "页面已中断 · 点此重新打开" }
        val accept = retryOnce(Runnable { parent.removeView(button) }, canReopen, reopen)
        button.setOnClickListener { accept.run() }
        parent.addView(button, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER,
        ))
    }

    internal fun retryOnce(detach: Runnable, stillCurrent: BooleanSupplier, reopen: Runnable): Runnable {
        var consumed = false
        return Runnable {
            if (!consumed) {
                consumed = true
                detach.run()
                if (stillCurrent.asBoolean) reopen.run()
            }
        }
    }

    @JvmStatic
    fun copyCallNumber(host: Activity, value: String?, currentLocalPage: BooleanSupplier) {
        enqueueCopy(value, Consumer { host.runOnUiThread(it) }, currentLocalPage, Predicate { exact ->
            val clipboard = host.getSystemService(ClipboardManager::class.java)
            if (clipboard == null) false
            else {
                clipboard.setPrimaryClip(ClipData.newPlainText("索书号", exact))
                true
            }
        }, BooleanSupplier { Build.VERSION.SDK_INT < 33 }, Runnable {
            Toast.makeText(host, "已复制索书号", Toast.LENGTH_SHORT).show()
        })
    }

    internal fun enqueueCopy(
        value: String?,
        ui: Consumer<Runnable>,
        currentLocalPage: BooleanSupplier,
        copy: Predicate<String>,
        needsFeedback: BooleanSupplier,
        feedback: Runnable,
    ) {
        // Keep the original Java trim eligibility and UTF-16 limit; don't alter the clipboard text.
        if (value == null || value.length > 256 || value.all { it <= ' ' }) return
        ui.accept(Runnable {
            if (currentLocalPage.asBoolean && copy.test(value) && needsFeedback.asBoolean) feedback.run()
        })
    }
}
