package cn.nynu.campusdemo.feature.library


/** An explicit zero-result search is a real snapshot, not a failed or missing cache. */
internal fun validPublicCachePage(page: Int, rows: Int, total: Int, more: Boolean): Boolean {
    if (page !in 1..3 || rows !in 0..30 || total < rows) return false
    if (rows == 0) return page == 1 && total == 0 && !more
    if (rows < (page - 1) * 10) return false
    return if (more) rows == page * 10 else rows <= page * 10
}

/** Classifies an already empty public search batch; malformed replies are not authoritative. */
internal enum class EmptyPage {
    First,
    End,
    Malformed
}

internal fun classifyEmptyBatch(page: Int, previousCount: Int?, reported: Int?): EmptyPage {
    val knownEmptyFirst = page == 1 && previousCount == null && reported != null && reported == 0
    val knownEmptyLater = page > 1 && previousCount != null && previousCount > 0 &&
        reported != null && reported >= 0 && reported <= previousCount
    return when {
        knownEmptyFirst -> EmptyPage.First
        knownEmptyLater -> EmptyPage.End
        else -> EmptyPage.Malformed
    }
}
