package cn.nynu.campusdemo.feature.trajectory

import java.util.function.Consumer
import org.json.JSONObject

/**
 * Activity-owned state for one read-only trajectory view. The Java host still validates the
 * bridge, owns page/epoch checks, and creates the existing authenticated upstream reader.
 * Start, cancel, and callbacks are delivered on the existing UI path.
 */
internal class HostTrajectoryRead<Page : Any, Read : Any>(
    private val startRead: Consumer<Read>,
    private val closeRead: Consumer<Read>,
) {
    fun interface Complete {
        fun completed(rows: String?, issue: String?)
    }

    fun interface Create<Read> {
        @Throws(Exception::class)
        fun create(completion: Complete): Read
    }

    fun interface Deliver<Page> {
        fun deliver(origin: Page, request: String, rows: String?, issue: String?)
    }

    private class Active<Read>(val request: String) {
        var reader: Read? = null
    }

    private var active: Active<Read>? = null

    fun open(origin: Page, request: String, create: Create<Read>, deliver: Deliver<Page>) {
        if (active != null) {
            deliver.deliver(origin, request, null, "正在读取，请稍后重试")
            return
        }
        val claimed = Active<Read>(request)
        active = claimed
        val reader: Read
        try {
            reader = create.create(Complete { rows, issue ->
                if (active !== claimed) return@Complete
                clear()
                deliver.deliver(origin, request, rows, issue)
            })
        } catch (_: Exception) {
            failIfOwned(claimed, origin, deliver)
            return
        }
        if (active !== claimed) {
            // Completed or canceled during creation; do not start a second or orphan read.
            closeRead.accept(reader)
            return
        }
        claimed.reader = reader
        try {
            startRead.accept(reader)
        } catch (_: Exception) {
            failIfOwned(claimed, origin, deliver)
        }
    }

    private fun failIfOwned(claimed: Active<Read>, origin: Page, deliver: Deliver<Page>) {
        if (active !== claimed) return
        clear()
        deliver.deliver(origin, claimed.request, null, "无法开始读取轨迹，请重试")
    }

    fun cancel(request: String) {
        if (active?.request == request) clear()
    }

    fun clear() {
        val previous = active ?: return
        active = null
        previous.reader?.let(closeRead::accept)
    }

    companion object {
        @JvmStatic
        fun script(request: String, rows: String?, issue: String?): String =
            "window.trajectoryResult?.(${JSONObject.quote(request)},${quoted(rows)},${quoted(issue)})"

        private fun quoted(value: String?): String = value?.let(JSONObject::quote) ?: "null"
    }
}
