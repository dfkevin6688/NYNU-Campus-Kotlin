package cn.nynu.campusdemo

import java.time.LocalDate
import java.util.function.UnaryOperator
import org.json.JSONObject

/** Decodes app-owned assignment filters; has no access to the official reader or storage. */
object HomeworkRequestOptions {
    data class ScopeSeed(val start: LocalDate, val names: List<String>)
    data class Parsed(
        val catalog: Boolean,
        val full: Boolean,
        val inbox: Set<String>?,
        val selected: Set<String>?,
        val scope: ScopeSeed?,
    )

    @JvmStatic
    fun parse(raw: String?, normalize: UnaryOperator<String>): Parsed {
        var catalog = false
        var full = false
        var inbox: Set<String>? = null
        var selected: Set<String>? = null

        // Old callers could see the earlier flags/sets even if a later part was malformed.
        fun state(scope: ScopeSeed? = null) = Parsed(catalog, full, inbox, selected, scope)
        if (raw == null || raw.length > 48_000) return state()
        return try {
            val input = JSONObject(raw)
            catalog = input.optBoolean("catalog")
            full = input.optBoolean("full")
            input.optJSONArray("inboxCourses")?.let { hints ->
                val set = HashSet<String>()
                inbox = set
                for (index in 0 until minOf(hints.length(), 20)) {
                    val name = hints.optString(index)
                    if (name.isNotEmpty() && name.length <= 170) set.add(normalize.apply(name))
                }
            }
            val choices = input.optJSONArray("selected")
            if (choices != null && choices.length() <= 512) {
                val set = HashSet<String>()
                for (index in 0 until choices.length()) {
                    val id = choices.optString(index)
                    if (!HomeworkScanFinish.validKey(id)) return state()
                    set.add(id)
                }
                selected = set
            }
            val items = input.optJSONArray("names") ?: return state()
            if (items.length() > 256 || input.optString("start").isEmpty()) return state()
            val names = ArrayList<String>(items.length())
            for (index in 0 until items.length()) {
                val value = items.get(index)
                if (value !is String || value.length > 170) return state()
                names.add(value)
            }
            state(ScopeSeed(LocalDate.parse(input.getString("start")), names))
        } catch (_: Exception) {
            state()
        } catch (_: LinkageError) {
            state()
        }
    }
}
