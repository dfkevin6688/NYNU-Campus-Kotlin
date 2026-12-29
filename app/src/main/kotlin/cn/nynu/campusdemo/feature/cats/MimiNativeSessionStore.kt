package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

/** Storage seam used by [MimiNativeSession]; production implementation is [MimiNativeStorage]. */
internal interface MimiNativeSessionStore {
    fun ensureNativeNotes(): Boolean
    fun activity(): List<MimiPanelReceipt>
    fun record(receipt: MimiPanelReceipt): List<MimiPanelReceipt>
    fun catalogueSlot(): JSONObject?
    fun saveCatalogue(expected: String, body: JSONObject, receipt: MimiCatalogueBasis): Boolean
    fun notes(): JSONObject?
    fun toggleFollowWithFreshNotes(id: String, displayedRevision: String, before: Boolean): Pair<JSONObject?, Boolean>
    fun seen(id: String, total: Long): JSONObject?
    fun markAlbumPreviewsStale()
    fun clearAlbums(): Boolean
    fun albumSlot(id: String): JSONObject?
    fun saveAlbum(frame: MimiDirectAlbum): String?
}
