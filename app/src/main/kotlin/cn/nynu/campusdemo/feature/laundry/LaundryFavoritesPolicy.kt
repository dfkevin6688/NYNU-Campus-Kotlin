package cn.nynu.campusdemo.feature.laundry

import org.json.JSONObject

/** Deduplicated availability-query plan for a favorites refresh. */
internal class FavoriteQueryPlan(
    val groups: Map<Pair<String, Int>, List<LaundryFavoriteQuery>>,
    val queries: List<LaundryFavoriteQuery>,
)

/**
 * Pure favorites scheduling/status propagation rules extracted from [LaundrySliceMachine].
 * One real `storeAvailability` read answers every favorite item sharing (storeId, deviceTypeId).
 */
internal object LaundryFavoritePlanner {
    const val FAILED_STATUS = "查询失败"

    fun plan(all: List<LaundryFavoriteQuery>): FavoriteQueryPlan {
        val groups = all.groupBy { it.storeId to it.deviceTypeId }
        return FavoriteQueryPlan(groups, groups.values.map { it.first() })
    }

    /** Marks every favorite item in the query's (store, deviceType) group as failed. */
    fun markGroupFailed(
        plan: FavoriteQueryPlan,
        query: LaundryFavoriteQuery,
        statuses: MutableMap<String, String>,
    ) {
        plan.groups[query.storeId to query.deviceTypeId]?.forEach { statuses[it.key] = FAILED_STATUS }
    }

    /** Applies one real store reply to every favorite item in the query's group. */
    fun applyGroupSuccess(
        plan: FavoriteQueryPlan,
        query: LaundryFavoriteQuery,
        data: JSONObject,
        statuses: MutableMap<String, String>,
    ) {
        plan.groups[query.storeId to query.deviceTypeId]?.forEach { item ->
            statuses[item.key] = if (item.washer) laundryWasherFavoriteStatus(data)
            else laundryStoreFavoriteStatus(data)
        }
    }
}
