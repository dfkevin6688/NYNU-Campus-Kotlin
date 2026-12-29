package cn.nynu.campusdemo.feature.power

import org.json.JSONObject
import cn.nynu.campusdemo.show

/** Compose electricity state. Binding and the authorized read remain in the existing host. */
internal class NativeDormRefresh<Source : Any>(
    private val publish: (Display) -> Unit,
    private val clock: () -> Long,
) {
    data class Display(
        val busy: Boolean = false,
        val room: String? = null,
        val ledger: PowerLedger? = null,
        val issue: String? = null,
    )

    private data class Binding<S : Any>(val source: S, val revision: Long, val raw: String, val meter: DormMeter)
    private data class Pending<S : Any>(val id: String, val binding: Binding<S>)

    private var binding: Binding<Source>? = null
    private var pending: Pending<Source>? = null
    private var view = Display()
    private var serial = 0L
    private var currentSequence = 0L

    fun acceptCache(source: Source, revision: Long, raw: String, op: String, saved: MeterCache.Snapshot) {
        if (saved.sequence <= currentSequence) return
        val previous = binding
        val sameBinding = previous != null && previous.source === source &&
            previous.revision == revision && previous.raw == raw
        if (sameBinding) {
            currentSequence = saved.sequence
            show(view.copy(ledger = saved.ledger, issue = if (op == "record") "" else view.issue))
            return
        }
        // Only the trusted current-page load may establish/change a binding.
        if (op != "load") return
        val room = runCatching {
            require(raw.length <= 4096)
            JSONObject(raw)
        }.getOrNull() ?: return
        val meter = runCatching { DormMeter.from(room) }.getOrNull() ?: return
        val label = listOf("areaName", "buildName", "roomName").mapNotNull { field ->
            room.optString(field, "").trim().take(160).takeIf { !room.isNull(field) && it.isNotEmpty() }
        }.joinToString(" · ")
        pending = null
        binding = Binding(source, revision, raw, meter)
        currentSequence = saved.sequence
        show(Display(room = label, ledger = saved.ledger))
    }

    fun displaysCurrentBinding(source: Source, revision: Long, selected: (String) -> Boolean): Boolean =
        binding?.let { it.source === source && it.revision == revision && selected(it.raw) } == true

    fun clear() {
        binding = null
        pending = null
        currentSequence = 0L
        show(Display())
    }

    fun refresh(
        visible: (Source, Long) -> Boolean,
        oldPageBusy: Boolean,
        settling: Boolean,
        read: (String, String) -> Unit,
        watchdog: (String) -> Unit,
    ) {
        val current = binding ?: return
        if (!visible(current.source, current.revision)) { clear(); return }
        if (pending != null || oldPageBusy) return
        if (settling) {
            show(view.copy(issue = "22:40–02:30 不可用"))
            return
        }
        val id = PREFIX + clock() + "-" + ++serial
        pending = Pending(id, current)
        show(view.copy(busy = true, issue = ""))
        try {
            read(id, current.meter.query())
            if (pending?.id == id) watchdog(id)
        } catch (_: Exception) {
            expire(id, visible)
        }
    }

    fun ownsPendingDispatch(id: String, visible: (Source, Long) -> Boolean): Boolean =
        pending?.takeIf { it.id == id }?.let { owns(it, visible) } == true

    // Native IDs are never forwarded to the legacy JavaScript promise, even after timeout/rebind.
    fun complete(
        id: String?,
        payload: JSONObject?,
        issue: String?,
        visible: (Source, Long) -> Boolean,
        record: (Source, String, JSONObject) -> MeterCache.Snapshot?,
    ): Boolean {
        if (id?.startsWith(PREFIX) != true) return false
        val ticket = pending?.takeIf { it.id == id } ?: return true
        pending = null
        if (!owns(ticket, visible)) {
            clear()
            return true
        }
        val code = payload?.optString("code").orEmpty()
        val accepted = payload != null && issue.isNullOrEmpty() && !payload.has("error") &&
            (code.isEmpty() || code == "ok")
        val saved = if (accepted) {
            runCatching { record(ticket.binding.source, ticket.binding.raw, checkNotNull(payload)) }.getOrNull()
        } else null
        if (saved != null && saved.sequence > currentSequence) {
            currentSequence = saved.sequence
            show(view.copy(busy = false, ledger = saved.ledger, issue = ""))
        } else if (saved != null) {
            show(view.copy(busy = false))
        } else {
            show(view.copy(busy = false, issue = problem(code.ifEmpty { issue.orEmpty() })))
        }
        return true
    }

    fun expire(id: String, visible: (Source, Long) -> Boolean) {
        val ticket = pending?.takeIf { it.id == id } ?: return
        pending = null
        if (!owns(ticket, visible)) { clear(); return }
        show(view.copy(busy = false, issue = problem("")))
    }

    private fun owns(ticket: Pending<Source>, visible: (Source, Long) -> Boolean): Boolean =
        binding === ticket.binding && visible(ticket.binding.source, ticket.binding.revision)

    private fun show(display: Display) {
        view = display
        publish(display)
    }

    private fun problem(code: String): String = when (code) {
        "login_required" -> "电费会话已过期，请在我的页面重新登录"
        "room_missing" -> "找不到房间，请重新选择宿舍"
        "busy" -> "正在同步，请稍后重试"
        "settling" -> "22:40–02:30 不可用"
        else -> if (view.ledger?.last != null) "刷新失败，已保留上次读数" else "查询失败，请稍后重试"
    }

    private companion object {
        const val PREFIX = "native-power-"
    }
}
