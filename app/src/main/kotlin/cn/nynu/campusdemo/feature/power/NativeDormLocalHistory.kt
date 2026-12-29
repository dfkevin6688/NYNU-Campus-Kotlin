package cn.nynu.campusdemo.feature.power

import org.json.JSONObject

/** A view of an existing, same-room native store; this object never saves or binds anything. */
internal data class NativeDormLocalHistory(
    val owner: String, val epoch: String, val exitRevision: Long, val binding: NativeDormBinding,
    val storeKey: String, val snapshot: MeterCache.Snapshot,
) {
    fun matches(activeOwner: String, activeEpoch: String, activeExit: Long, currentRoom: String?, encoded: String?): Boolean =
        owner == activeOwner && epoch == activeEpoch && exitRevision == activeExit &&
            binding.raw == currentRoom && snapshot.encoded == encoded

    fun overview(): NativeDormOverview {
        val room = JSONObject(binding.raw)
        val label = listOf("areaName","buildName","roomName").mapNotNull { key ->
            room.optString(key).takeIf(String::isNotEmpty)
        }.joinToString(" · ")
        return NativeDormOverview(NativeDormRefresh.Display(room=label,ledger=snapshot.ledger),
            compatibilityBusy=false,compatibilityIssue="",actionsReady=false,historyReady=true)
    }
}

internal fun prepareNativeDormLocalHistory(
    owner: String, epoch: String, revision: Long, sourceCurrent: () -> Boolean,
    currentBinding: () -> NativeDormBinding?, meters: MeterCache,
): NativeDormLocalHistory? {
    if (nativeDormScope(owner,epoch) == null || !sourceCurrent()) return null
    val saved = currentBinding() ?: return null
    if (!sourceCurrent()) return null
    val key = meters.readStoreKey(saved.raw) ?: return null
    val snapshot = meters.currentSnapshot(saved.raw)?.takeIf { it.ledger.last != null } ?: return null
    if (!sourceCurrent() || currentBinding()?.raw != saved.raw) return null
    return NativeDormLocalHistory(owner,epoch,revision,saved,key,snapshot)
}
