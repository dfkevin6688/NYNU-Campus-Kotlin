package cn.nynu.campusdemo.feature.library

import org.json.JSONObject

@ConsistentCopyVisibility
data class CataloguePage internal constructor(
    val rows: List<JSONObject>,
    val total: Int,
    internal val page: Int,
    val more: Boolean,
    // Set only when the holdings endpoint supplies a consistent total throughout this read.
    val confirmedHoldingsTotal: Int? = null,
)

internal fun searchPage(reply: JSONObject, page: Int, previous: CataloguePage?) =
    parsePage(reply, page, previous, search = true)

internal fun shelfPage(
    reply: JSONObject,
    page: Int,
    previous: CataloguePage?,
    searchReportsNoCopies: Boolean = false,
): CataloguePage {
    // For records with no physical copies, groupitems can return a successful null payload.
    // Require the selected search row to corroborate it. No live stock count was returned.
    if (page == 1 && previous == null && searchReportsNoCopies &&
        reply.opt("success") == true && reply.opt("errCode")?.toString() == "200" &&
        reply.opt("data") === JSONObject.NULL
    ) return CataloguePage(emptyList(), 0, page, false)
    return parsePage(reply, page, previous, search = false)
}

private fun parsePage(reply: JSONObject, page: Int, previous: CataloguePage?, search: Boolean): CataloguePage {
    val prior = if (page == 1) null else requireNotNull(previous)
    require(page == (prior?.page ?: 0) + 1 && prior?.more != false)
    val data = requireNotNull(reply.optJSONObject("data"))
    val items = requireNotNull(data.optJSONArray(if (search) "searchResult" else "list"))
    val batch = List(items.length()) { index -> requireNotNull(items.optJSONObject(index)) }
    val rawTotal = data.opt(if (search) "numFound" else "totalCount")
    val count = rawTotal?.toString()?.toLongOrNull()?.takeIf { it >= 0 }
        ?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
    val reported = count ?: prior?.total ?: 0
    if (search && batch.isEmpty()) {
        return when (classifyEmptyBatch(page, prior?.rows?.size, count)) {
            EmptyPage.First -> CataloguePage(emptyList(), 0, page, false)
            EmptyPage.End -> {
                val existing = requireNotNull(prior).rows
                CataloguePage(existing, existing.size, page, false)
            }
            EmptyPage.Malformed -> throw IllegalArgumentException("Incomplete public catalogue page")
        }
    }
    require(batch.isNotEmpty() || (prior == null && count == 0))
    val rows = prior?.rows.orEmpty() + batch
    val hasMore = if (search) {
        // A missing count or zero on a full result can mean that the upstream omitted the total.
        val unknown = reported == 0 || (count == null && prior != null && prior.total <= prior.rows.size)
        batch.size >= 10 && (unknown || rows.size < reported)
    } else rows.size < reported
    val shelfTotal = if (search) null else if (prior == null) count
        else prior.confirmedHoldingsTotal?.takeIf { count == null || count == it }
    return CataloguePage(rows, maxOf(rows.size, reported), page, hasMore, shelfTotal)
}
