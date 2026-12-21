package cn.nynu.campusdemo.feature.laundry

/** Pure nearby-query policy extracted from [LaundrySliceMachine] (no state, no I/O). */
internal object LaundryNearbyPolicy {

    /**
     * Whether the primary building reply should be followed by the plan's fallback keyword query:
     * only non-"other" buildings with a fallback keyword, when the index requires it or primary is empty.
     */
    fun shouldQueryFallback(
        other: Boolean,
        plan: LaundryBuildingQuery?,
        rows: List<LaundryNearbyRow>,
    ): Boolean = !other && plan?.fallback != null && (plan.fallbackAlways || rows.isEmpty())

    /** Union of primary and fallback rows, primary first, deduplicated by store id. */
    fun mergeRows(
        primary: List<LaundryNearbyRow>,
        fallback: List<LaundryNearbyRow>,
    ): List<LaundryNearbyRow> {
        if (primary.isEmpty()) return fallback
        val seen = HashSet<String>(primary.size + fallback.size)
        val rows = ArrayList<LaundryNearbyRow>(primary.size + fallback.size)
        for (row in primary) if (seen.add(row.storeId)) rows += row
        for (row in fallback) if (seen.add(row.storeId)) rows += row
        return rows
    }
}

/** User-facing issue construction shared by nearby/store/favorites reads. */
internal object LaundryIssuePolicy {
    const val QUERY_FALLBACK = "查询失败，请稍后重试。"
    const val FAVORITES_FALLBACK = "收藏暂时无法读取，请稍后重试。"
    const val KEPT_SUFFIX = "（显示上次结果）"

    fun withKeptResult(base: String): String = "$base$KEPT_SUFFIX"

    fun nearbyFailure(hasKeptResult: Boolean, message: String): String {
        val base = message.ifBlank { QUERY_FALLBACK }
        return if (hasKeptResult) withKeptResult(base) else base
    }

    fun storeFailure(hasOldDisplay: Boolean, message: String, fallback: String = QUERY_FALLBACK): String {
        val base = message.ifBlank { fallback }
        return if (hasOldDisplay) withKeptResult(base) else base
    }

    /** `null` when the reply carried devices; an informational issue when it was empty. */
    fun storeSuccessIssue(deviceCount: Int): String? =
        if (deviceCount == 0) "U净暂未返回可显示的洗衣机状态。" else null

    fun storeMissingModelsIssue(hasOldDisplay: Boolean): String =
        storeFailure(hasOldDisplay, "U净没有返回这间洗衣房的设备状态，请刷新重试。")

    fun favoritesFailure(message: String): String = message.ifBlank { FAVORITES_FALLBACK }

    /** Aggregate favorites refresh issue: none, all failed, or partial failure. */
    fun favoritesFinishIssue(failures: Int, succeeded: Int, lastError: String): String? = when {
        failures == 0 -> null
        succeeded == 0 -> lastError.ifBlank { "收藏状态暂时无法读取，请稍后重试。" }
        else -> "部分收藏状态未更新，可刷新重试。"
    }
}
