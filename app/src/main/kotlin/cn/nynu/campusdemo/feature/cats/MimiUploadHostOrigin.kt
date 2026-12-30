package cn.nynu.campusdemo.feature.cats

import cn.nynu.campusdemo.CampusNetworkContract

internal fun mimiUploadQueueOrigin(campusRaw: String, stagingRaw: String): String? {
    val base = CampusNetworkContract.origin(campusRaw) ?: return null
    val staged = CampusNetworkContract.origin(stagingRaw) ?: return null
    return if (base == staged) base.toString() else null
}

internal fun mimiUploadQueueEnabled(
    account: String, scopeKey: String, scopeEpoch: String, campusRaw: String, stagingRaw: String,
): Boolean = account.isNotBlank() && scopeKey in mimiUploadScopeKeys && scopeEpoch.isNotBlank() &&
    mimiUploadQueueOrigin(campusRaw, stagingRaw) != null
