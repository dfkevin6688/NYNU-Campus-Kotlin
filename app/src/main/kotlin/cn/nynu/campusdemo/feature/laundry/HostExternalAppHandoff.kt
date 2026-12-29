package cn.nynu.campusdemo.feature.laundry

import android.content.ActivityNotFoundException
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier
import org.json.JSONException

/** Local UI handoff only. Android targets and approvals are supplied by the existing host. */
object HostExternalAppHandoff {
    data class Target<T : Any>(val approved: T?, val rejection: String)

    fun interface Opened {
        @Throws(JSONException::class)
        fun set()
    }

    @JvmStatic
    fun <T : Any> finish(
        initialIssue: String,
        hasLink: Boolean,
        chooseApprovedTarget: Supplier<Target<T>>,
        shouldReturn: BooleanSupplier,
        restoreExistingTask: BooleanSupplier,
        fallbackIntent: Supplier<T?>,
        start: Consumer<T>,
        opened: Opened,
    ): String {
        if (initialIssue.isNotEmpty()) return initialIssue
        var issue = initialIssue
        if (hasLink) {
            try {
                val choice = chooseApprovedTarget.get()
                val target = choice.approved
                if (target == null) {
                    issue = choice.rejection
                } else {
                    start.accept(target)
                    opened.set()
                }
            } catch (failure: Exception) {
                if (failure !is ActivityNotFoundException && failure !is SecurityException &&
                    failure !is IllegalArgumentException && failure !is JSONException) throw failure
                issue = "无法打开支付宝，请查看原订单后重试"
            }
        }
        if (issue.isEmpty() && shouldReturn.asBoolean) {
            try {
                if (restoreExistingTask.asBoolean) {
                    opened.set()
                } else {
                    val fallback = fallbackIntent.get()
                    if (fallback == null) {
                        issue = "这台设备未安装支付宝"
                    } else {
                        start.accept(fallback)
                        opened.set()
                    }
                }
            } catch (_: Exception) {
                issue = "无法切回支付宝"
            }
        }
        return issue
    }
}
