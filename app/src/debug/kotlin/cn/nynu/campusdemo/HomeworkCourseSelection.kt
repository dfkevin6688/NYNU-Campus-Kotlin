package cn.nynu.campusdemo

import java.text.Normalizer
import java.util.function.Function
import org.json.JSONArray
import org.json.JSONObject

/** Kotlin owns course selection; AccountSync remains responsible for official reading and deadlines. */
internal object HomeworkCourseSelection {
    private val spaces = Regex("""[\s\p{Z}]+""")

    @JvmStatic fun normalizeCourseName(name: String) =
        Normalizer.normalize(name, Normalizer.Form.NFKC).replace(spaces, "")

    @JvmStatic fun buildCourseCatalog(
        list: JSONArray, scope: HomeworkCourseScope?, idOf: Function<JSONObject, String>
    ): JSONArray {
        require(list.length() <= 512) { "Too many courses" }
        val seen = HashSet<String>()
        return JSONArray().apply {
            for (i in 0 until list.length()) {
                val item = list.getJSONObject(i)
                val id = idOf.apply(item)
                val name = item.getString("name")
                if (id.isNotEmpty() && !seen.add(id)) continue
                val starts = item.optString("starts")
                put(JSONObject().put("id", id).put("name", name).put("starts", starts)
                    .put("suggested", scope?.matches(name, starts) == true))
            }
        }
    }

    @JvmStatic fun selectInboxCourses(
        candidates: JSONArray, requested: Set<String>, idOf: Function<JSONObject, String>
    ): JSONArray {
        val matches = linkedMapOf<String, Pair<String, JSONObject>>()
        val ambiguous = HashSet<String>()
        for (i in 0 until candidates.length()) {
            val item = candidates.getJSONObject(i)
            val name = normalizeCourseName(item.optString("name"))
            if (name !in requested) continue
            val id = idOf.apply(item)
            if (!LEARNING_ID.matches(id)) continue
            val prior = matches.putIfAbsent(name, id to item)
            if (prior != null && prior.first != id) ambiguous.add(name)
        }
        return JSONArray(matches.filterKeys { it !in ambiguous }.values.map { it.second })
    }

    internal data class Selection(val courses: JSONArray, val skipped: JSONArray? = null)

    @JvmStatic fun selectHomeworkCourses(
        list: JSONArray, full: Boolean, chosen: Set<String>?, scope: HomeworkCourseScope?,
        idOf: Function<JSONObject, String>
    ): Selection {
        if (full) {
            val first = ArrayList<JSONObject>()
            val current = ArrayList<JSONObject>()
            val other = ArrayList<JSONObject>()
            for (i in 0 until list.length()) {
                val item = list.getJSONObject(i)
                when {
                    chosen != null && idOf.apply(item) in chosen -> first.add(item)
                    scope?.matches(item.optString("name"), item.optString("starts")) == true -> current.add(item)
                    else -> other.add(item)
                }
            }
            return Selection(JSONArray(first + current + other))
        }
        if (chosen != null) {
            val selected = JSONArray()
            val seen = HashSet<String>()
            for (i in 0 until list.length()) {
                val entry = list.getJSONObject(i)
                val id = idOf.apply(entry)
                if (id in chosen && seen.add(id)) selected.put(entry)
            }
            return Selection(selected)
        }
        if (scope == null) return Selection(list)
        val selected = JSONArray()
        val names = HashSet<String>()
        val others = LinkedHashSet<String>()
        for (i in 0 until list.length()) {
            val entry = list.getJSONObject(i)
            val name = entry.getString("name")
            if (scope.matches(name, entry.optString("starts"))) {
                selected.put(entry)
                names.add(name)
            } else others.add(name)
        }
        if (selected.length() == 0) return Selection(list)
        return Selection(selected, JSONArray(others - names))
    }
}
