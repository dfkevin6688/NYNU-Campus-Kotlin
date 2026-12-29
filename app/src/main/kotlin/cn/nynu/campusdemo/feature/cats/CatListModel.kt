package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

internal data class CatSummary(
    val id: String,
    val name: String,
    val aliases: String,
    val status: String,
    val label: String,
    val photoKey: String,
    val followed: Boolean,
    val added: Int,
    val count: Int,
    val nickname: String? = null,
    val photoCount: Int? = count.takeIf { it > 0 },
)

private val declaredMimiNickname = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N} ·・_-]{0,59}")
private val singleMimiAlias = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}·・_-]{0,19}")
private val aliasAnnotation = Regex("评论|图中|疑似|可能|待确认|未确认|暂无|无昵称|无外号|没有外号")

/** Legacy searchable aliases sometimes contain prose. Only show an explicit nickname or a clean single-name fallback. */
internal fun mimiDirectoryNickname(name: String, nickname: String?, aliases: String?): String? {
    fun validated(value: String?, pattern: Regex) = value?.trim()?.takeIf {
        pattern.matches(it) && !it.equals(name.trim(), ignoreCase = true) && !aliasAnnotation.containsMatchIn(it)
    }
    return validated(nickname, declaredMimiNickname) ?: validated(aliases, singleMimiAlias)
}

internal fun readCatList(data: JSONObject, confirmedFollows: Set<String>? = null): List<CatSummary> {
    val items = data.optJSONArray("items") ?: return emptyList()
    val result = ArrayList<CatSummary>()
    val seenIds = HashSet<String>()

    for (i in 0 until items.length()) {
        val item = items.optJSONObject(i) ?: continue

        val id = (item.opt("id") as? String)?.trim().orEmpty()
        val name = (item.opt("name") as? String)?.trim().orEmpty()
        if (id.isEmpty() || name.isEmpty()) continue
        if (!seenIds.add(id)) continue

        val aliases = item.optString("aliases", "")
        val status = item.optString("status", "")
        val label = item.optString("label", "")
        val photoKey = item.optString("photoKey", "")
        val rawId = item.opt("id") as? String
        // Use the current activated Kotlin authority for native sessions; keep unready compatibility display.
        val followed = confirmedFollows?.let { rawId != null && rawId in it } ?: item.optBoolean("followed", false)
        val added = item.optInt("added", 0).coerceAtLeast(0)
        val count = item.optInt("count", 0).coerceAtLeast(0)

        result.add(
            CatSummary(
                id = id,
                name = name,
                aliases = aliases,
                status = status,
                label = label,
                photoKey = photoKey,
                followed = followed,
                added = added,
                count = count,
                nickname = mimiDirectoryNickname(name, item.opt("shortAlias") as? String, item.opt("aliases") as? String),
                photoCount = mimiCount(item.opt("count"))?.toInt(),
            )
        )
    }

    return result
}

internal fun selectCats(rows: List<CatSummary>, filter: String, query: String): List<CatSummary> {
    val normalizedFilter = filter.lowercase()
    val trimmedQuery = query.trim()

    val filtered = rows.filter { row ->
        val matchesFilter = when (normalizedFilter) {
            "followed" -> row.followed
            "all" -> true
            "adopted" -> row.status.equals("adopted", ignoreCase = true)
            "missing" -> row.status.equals("missing", ignoreCase = true)
            "pending" -> row.status.equals("pending", ignoreCase = true)
            else -> row.status.equals("campus", ignoreCase = true)
        }

        if (!matchesFilter) {
            false
        } else if (trimmedQuery.isEmpty()) {
            true
        } else {
            row.name.contains(trimmedQuery, ignoreCase = true) ||
                row.aliases.contains(trimmedQuery, ignoreCase = true) ||
                row.label.contains(trimmedQuery, ignoreCase = true)
        }
    }

    val (withPhoto, withoutPhoto) = filtered.partition { it.photoKey.isNotEmpty() }
    return withPhoto + withoutPhoto
}
