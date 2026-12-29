package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

/** Projects the actual fresh cold-open list from the same seed and the two existing stores. */
internal object MimiColdDirectory {
    const val FRESH_MS = 60_000L // same foreground catalogue refresh cadence
    private val idPattern = Regex("[A-Za-z0-9_-]{1,96}")
    private val deliberateCover = Regex("/covers/[^/?#]+\\.webp(?:[?#]|$)",RegexOption.IGNORE_CASE)
    private val labels = mapOf("campus" to "在校","adopted" to "已领养","missing" to "失踪",
        "deceased" to "已离世","pending" to "待确认")

    private fun JSONObject.string(key: String): String = (opt(key) as? String).orEmpty()
    private fun id(row: JSONObject, key: String): String? = row.string(key).takeIf(idPattern::matches)
    private fun rows(items: JSONArray, key: String): LinkedHashMap<String,JSONObject>? {
        if (items.length() > 1000) return null
        val rows = LinkedHashMap<String,JSONObject>()
        for (i in 0 until items.length()) {
            val value = items.optJSONObject(i) ?: return null
            val id = id(value,key) ?: return null
            if (rows.put(id,value) != null) return null
        }
        return rows
    }

    fun project(seed: String, snapshot: JSONObject, notes: JSONObject): List<CatSummary>? = runCatching {
        if (seed.length > 200_000 || notes.string("revision").toLongOrNull()?.let { it > 0 } != true) return null
        val source = seed.trim()
        val tokener = org.json.JSONTokener(source)
        val array = tokener.nextValue() as? JSONArray ?: return null
        if (tokener.nextClean().code != 0) return null
        val base = rows(array,"id") ?: return null
        val public = rows(snapshot.optJSONArray("cats") ?: return null,"cat_id") ?: return null
        val cats = public.filterKeys { !it.startsWith("cat-multi") }
        val seen = notes.optJSONObject("seen") ?: return null
        val follows = notes.optJSONArray("follows") ?: return null
        val storedFollows = (0 until follows.length()).map { follows.getString(it) }.toHashSet()
        // The original fresh page retains the built-in list when the resulting public set is empty.
        val ids = if (cats.isEmpty()) base.keys.toList() else base.keys.filter(cats::containsKey) + cats.keys.filterNot(base::containsKey)
        ids.mapNotNull { id ->
            val original = base[id]
            val item = cats[id]
            val oldName = original?.string("name") ?: id
            val name = (item?.string("name")?.ifEmpty { oldName } ?: oldName).trim().ifEmpty { return@mapNotNull null }
            val oldStatus = original?.string("status") ?: "campus"
            val status = item?.string("status")?.takeIf { it.isNotEmpty() && it != "pending" } ?: oldStatus
            val short = original?.string("shortAlias").orEmpty()
            val aliases = listOf(original?.string("aliases").orEmpty(),short).filter(String::isNotEmpty).joinToString(" ")
            val label = listOf(labels[status].orEmpty(),short).filter(String::isNotEmpty).joinToString(" · ")
            val local = original?.string("photo").orEmpty()
            val remote = item?.string("cover").orEmpty()
            val sourceCover = if (deliberateCover.containsMatchIn(remote) || remote.startsWith("data:image/")) remote
                else local.ifEmpty { remote }
            val photoKey = if (sourceCover.startsWith("https://") && !sourceCover.contains('?')) "$sourceCover|$local" else local
            val count = item?.optInt("photo_count",0)?.coerceAtLeast(0) ?: 0
            val added = if (seen.has(id)) (count.toLong() - seen.getLong(id)).coerceAtLeast(0L).toInt() else 0
            CatSummary(id, name, aliases, status, label, photoKey, id in storedFollows, added, count,
                nickname = mimiDirectoryNickname(name, short, original?.string("aliases")),
                photoCount = mimiCount(item?.opt("photo_count"))?.toInt())
        }
    }.getOrNull()
}

internal data class MimiColdRows(val epoch: String, val scopeKey: String, val exitRevision: Long,
                               val expires: Long, val rows: List<CatSummary>) {
    fun owns(actualEpoch: String, currentExit: Long, pendingLogout: Boolean): Boolean =
        !pendingLogout && epoch == actualEpoch && exitRevision == currentExit
    fun visible(actualEpoch: String, currentExit: Long, pendingLogout: Boolean, now: Long): Boolean =
        owns(actualEpoch,currentExit,pendingLogout) && now >= expires - MimiColdDirectory.FRESH_MS && now < expires
}
