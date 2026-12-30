package cn.nynu.campusdemo.feature.map


/**
 * P4.13.2 最近搜索记录：仅本机 SharedPreferences 保存、可清除、不上传；空词/超长/控制字符被忽略或清洗。
 */
data class MapSearchHistory(val entries: List<String> = emptyList()) {
    fun add(raw: String): MapSearchHistory {
        val q = sanitize(raw) ?: return this
        val next = (listOf(q) + entries.filter { it != q }).take(MAX_ENTRIES)
        return MapSearchHistory(next)
    }

    fun encode(): String = entries.joinToString("\n")

    companion object {
        const val MAX_ENTRIES = 8
        const val MAX_LENGTH = 40
        val EMPTY = MapSearchHistory()

        fun sanitize(raw: String): String? {
            val q = raw.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(MAX_LENGTH)
            return q.takeIf { it.isNotEmpty() }
        }

        fun decode(text: String?): MapSearchHistory {
            if (text.isNullOrBlank()) return EMPTY
            val list = text.lineSequence().mapNotNull { sanitize(it) }.distinct().take(MAX_ENTRIES).toList()
            return MapSearchHistory(list)
        }
    }
}

fun searchMatchRanges(text: String, query: String): List<IntRange> {
    val q = query.trim()
    if (q.isEmpty() || text.isEmpty()) return emptyList()
    val out = ArrayList<IntRange>()
    fun addAll(term: String) {
        val t = term.trim()
        if (t.isEmpty()) return
        var from = 0
        while (true) {
            val idx = text.indexOf(t, from, ignoreCase = true)
            if (idx < 0) break
            out.add(idx until idx + t.length)
            from = idx + t.length
        }
    }
    addAll(q)
    if (out.isEmpty()) {
        q.split(' ', '　', ',', '，', '·', '/').forEach { addAll(it) }
    }
    if (out.isEmpty()) return emptyList()
    val sorted = out.sortedBy { it.first }
    val merged = ArrayList<IntRange>()
    for (r in sorted) {
        val last = merged.lastOrNull()
        if (last != null && r.first <= last.last + 1) {
            merged[merged.size - 1] = last.first..maxOf(last.last, r.last)
        } else merged.add(r)
    }
    return merged
}
