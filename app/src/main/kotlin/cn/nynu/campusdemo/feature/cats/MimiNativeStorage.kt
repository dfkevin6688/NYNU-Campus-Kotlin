package cn.nynu.campusdemo.feature.cats

import android.content.Context
import org.json.JSONObject
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.services

internal class MimiNativeStorage(
    context: Context,
    private val epoch: String,
    private val revision: Long,
    private val pendingLogout: () -> Boolean,
    private val scopeCurrent: () -> Boolean,
    private val catalogue: NativeCatCatalogCache,
    private val notes: NativeCatNotes?,
    private val media: MimiNativeMedia,
) : MimiNativeSessionStore {
    private val prefs = context.services()
    private val albums = NativeCatAlbumCache(NativeCatAlbumDatabase.inApp(context),
        { media.thumb(it) == it }, { media.browse(it) == it })
    private fun <T> checked(fallback: T, block: () -> T): T = runCatching {
        NativeExit.gate.use(revision, pendingLogout, fallback) { if (scopeCurrent()) block() else fallback }
    }.getOrDefault(fallback)

    /** Kotlin-owned notes and receipts are kept. A new independent install starts with an empty native notebook. */
    override fun ensureNativeNotes(): Boolean = checked(false) {
        val store = notes ?: return@checked false
        val slot = store.handle("load", "", "") ?: return@checked false
        if (slot.optString("revision") != "0") return@checked true
        store.handle("activate","0",JSONObject().put("follows",org.json.JSONArray()).put("seen",JSONObject()).toString()) != null
    }

    private val activityKey = "mimi.activity.v1.$epoch"
    override fun activity(): List<MimiPanelReceipt> = checked(emptyList()) {
        decodeMimiReceipts(prefs.getString(activityKey, null).orEmpty())
    }
    override fun record(receipt: MimiPanelReceipt): List<MimiPanelReceipt> = checked(emptyList()) {
        val current = decodeMimiReceipts(prefs.getString(activityKey, null).orEmpty())
        val next = when {
            MimiReceiptEffect.RevokeTicket in receipt.effects ->
                current.filterNot { receipt.ticket.isNotEmpty() && it.ticket == receipt.ticket }
            MimiReceiptEffect.UpsertRecord in receipt.effects -> (listOf(receipt) + current.filterNot {
                receipt.ticket.isNotEmpty() && it.ticket == receipt.ticket ||
                    receipt.photoId.isNotEmpty() && it.photoId == receipt.photoId
            }).take(50)
            else -> return@checked current
        }
        prefs.edit().putString(activityKey, encodeMimiReceipts(next)).apply()
        next
    }

    override fun catalogueSlot(): JSONObject? = checked(null) { JSONObject(catalogue.load()) }
    override fun saveCatalogue(expected: String, body: JSONObject, receipt: MimiCatalogueBasis): Boolean = checked(false) {
        val draft = catalogue.prepare(mimiCatalogueWithSafeMedia(body, media).toString()) ?: return@checked false
        if (MimiCatalogueBasis.fromSnapshot(draft.snapshot) != receipt) return@checked false
        if (expected == "0" && catalogue.activate("0", null).isBlank()) return@checked false
        val lease = if (expected == "0") "1" else expected
        catalogue.save(lease, draft, receipt).isNotBlank()
    }

    override fun notes(): JSONObject? = checked(null) { notes?.handle("load", "", "") }
    override fun toggleFollowWithFreshNotes(id: String, displayedRevision: String, before: Boolean): Pair<JSONObject?, Boolean> =
        checked(null to false) { notes?.toggleDetailFollow(displayedRevision, id, before) ?: (null to false) }

    override fun seen(id: String, total: Long): JSONObject? = checked(null) {
        val store = notes ?: return@checked null
        val now = store.handle("load", "", "") ?: return@checked null
        store.handle("seen", now.optString("revision"), JSONObject().put("id", id).put("value", total).toString())
    }

    // A confirmed change can be followed by immediate Back, before the view coroutine
    // clears the disk lease. Mask that epoch's public preview until a still-scoped owner clears it.
    override fun markAlbumPreviewsStale() {
        staleAlbumScopes[epoch] = Any()
    }

    private fun clearMarkedAlbums(mark: Any?): Boolean = synchronized(albumClearLocks[(epoch.hashCode() ushr 1) % albumClearLocks.size]) {
        if (mark != null && staleAlbumScopes[epoch] !== mark) return@synchronized staleAlbumScopes[epoch] == null
        if (!albums.clear(epoch)) return@synchronized false
        if (mark != null) staleAlbumScopes.remove(epoch, mark)
        true
    }

    override fun clearAlbums(): Boolean = checked(false) { clearMarkedAlbums(staleAlbumScopes[epoch]) }

    override fun albumSlot(id: String): JSONObject? = checked(null) {
        staleAlbumScopes[epoch]?.let(::clearMarkedAlbums)
        JSONObject(albums.load(epoch, id)).apply {
            if (staleAlbumScopes.containsKey(epoch)) remove("snapshot")
        }
    }
    override fun saveAlbum(frame: MimiDirectAlbum): String? = checked(null) {
        val lease = frame.lease ?: return@checked null
        val id = frame.album.id
        val body = albums.publicSnapshot(id, frame.storageJson().toString()) ?: return@checked null
        val leaseToSave = if (lease.endsWith(":0")) {
            val activated = albums.activate(epoch, id, lease, null).ifBlank { return@checked null }
            JSONObject(activated).getString("lease")
        } else lease
        JSONObject(albums.save(epoch, id, leaseToSave, body).ifBlank { return@checked null }).getString("lease")
    }

    private companion object {
        val staleAlbumScopes = java.util.concurrent.ConcurrentHashMap<String, Any>()
        val albumClearLocks = Array(16) { Any() }
    }
}

private val receiptKinds = setOf("照片投稿", "介绍修改", "信息纠错")
private val receiptTicket = Regex("[A-F0-9]{16}")

internal fun decodeMimiReceipts(raw: String): List<MimiPanelReceipt> = runCatching {
    val rows = org.json.JSONArray(raw.takeIf { it.length <= 65536 }.orEmpty())
    (0 until minOf(rows.length(),50)).mapNotNull { i ->
        val value = rows.optJSONObject(i) ?: return@mapNotNull null
        val kind = value.optString("kind").takeIf { it in receiptKinds } ?: return@mapNotNull null
        val at = (value.opt("time") as? Number)?.toLong()?.takeIf { it > 0 } ?: return@mapNotNull null
        MimiPanelReceipt(value.optString("cat").take(60), kind, value.optString("message").take(300),
            value.optString("ticket").takeIf(receiptTicket::matches).orEmpty(), at,
            value.optString("catId").takeIf(::validPublicAlbumId).orEmpty(),
            value.optString("photoId").takeIf(::validPublicAlbumId).orEmpty(),
            effects = mimiReceiptEffectsForLegacyKind(kind))
    }
}.getOrDefault(emptyList())

internal fun encodeMimiReceipts(rows: List<MimiPanelReceipt>): String = org.json.JSONArray(
    rows.take(50).map {
        JSONObject().put("cat", it.catName.take(60)).put("kind", it.kind).put("message", it.message.take(300))
            .put("ticket", it.ticket).put("time", it.at).put("catId", it.catId).put("photoId", it.photoId)
    },
).toString()
