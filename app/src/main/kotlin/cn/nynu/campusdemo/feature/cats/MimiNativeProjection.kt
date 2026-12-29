package cn.nynu.campusdemo.feature.cats

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

/** Only already-public Mimi derivative URLs; do not reinterpret remote origins as trusted. */
internal class MimiNativeMedia(origin: String) {
    private val base = origin.trimEnd('/')
    private val uri = runCatching { URI(base) }.getOrNull()
    private val thumbs = CatThumbnailPolicy(base)
    private val browses = CatBrowseUrl(base)
    private fun absolute(value: Any?): String? {
        val raw = value as? String ?: return null
        if (raw.length !in 1..1024) return null
        if (raw.startsWith("https://")) return raw
        if (raw.startsWith("media/")) return "$base/$raw"
        if (raw.startsWith("/")) {
            val root = uri ?: return null
            val path = root.rawPath.trimEnd('/')
            return if (raw.startsWith("$path/media/")) "${root.scheme}://${root.rawAuthority}$raw" else null
        }
        return null
    }
    fun thumb(value: Any?): String? = absolute(value)?.takeIf {
        thumbs.urls(JSONArray().put(it).toString()).singleOrNull() == it
    }
    fun browse(value: Any?): String? = absolute(value)?.let(browses::publicUrl)
}

private val versionPattern = Regex("[0-9]{1,20}")
private val mimiPhotoId = Regex("[a-f0-9]{32}")
private val mimiCursor = Regex("[0-9T:+.Z-]{0,40}\\|[a-f0-9]{32}")
internal fun mimiCount(value: Any?): Long? = (value as? Number)
    ?.takeIf { it is Int || it is Long }?.toLong()?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }

/** Pagination state is live only; cached derivatives never lend cursor or viewer authority. */
internal data class MimiDirectAlbum(
    val album: PublicAlbum,
    val note: String,
    val next: String?,
    val live: Boolean,
    val lease: String?,
    val cards: Map<String, JSONObject>,
) {
    fun storageJson(): JSONObject = JSONObject().put("cat_id", album.id).put("note", note)
        .put("revision", album.revision).put("total", album.total).put("photos", JSONArray().apply {
            album.photos.forEach { row ->
                val card = cards[row.id]
                put(JSONObject().put("id", row.id).put("url", row.thumbnail.substringBefore('|')).put("browse", row.browse)
                    .put("caption", row.caption).put("likes", row.likes)
                    .put("identities", card?.optJSONArray("identities"))
                    .put("unknownCats", card?.optBoolean("unknown_cats") == true))
            }
        })

    fun updateLike(photo: String, liked: Boolean?, likes: Int?): MimiDirectAlbum = copy(
        album = album.copy(photos = album.photos.map { item ->
            if (item.id != photo) item else item.copy(liked = liked, likes = likes ?: item.likes,
                tileBadge = mimiTileBadge(cards[photo], likes ?: item.likes))
        }),
    )
}

// Cross-visit cache is a bounded public projection, not an authenticated gallery lease.
internal fun MimiDirectAlbum.asMimiPublicPreview(): MimiDirectAlbum = MimiDirectAlbum(
    album.copy(photos = album.photos.take(60).map { it.copy(liked = null) },
        info = AlbumPageInfo(false, false, false)),
    note, null, false, null, emptyMap(),
)

// A different revision, order, album or total must replace stale content, never reopen a cursor.
internal fun mimiCachedAlbumCanExtend(preview: MimiDirectAlbum, live: MimiDirectAlbum): Boolean =
    !preview.live && live.live && live.next != null && preview.album.id == live.album.id &&
        preview.album.visit == live.album.visit && live.album.revision?.isNotBlank() == true &&
        live.album.revision == preview.album.revision && live.album.total == preview.album.total &&
        live.album.photos.isNotEmpty() && live.album.photos.size < preview.album.photos.size &&
        live.album.photos.indices.all { live.album.photos[it].id == preview.album.photos[it].id }

private fun mimiTileBadge(row: JSONObject?, likes: Int?): String = listOfNotNull(
    "合照".takeIf { row?.optBoolean("unknown_cats") == true || (row?.optJSONArray("identities")?.length() ?: 0) > 1 },
    likes?.takeIf { it > 0 }?.let { "♥ $it" },
).joinToString(" · ")

internal fun readMimiSavedAlbum(id: String, visit: String, slot: JSONObject, media: MimiNativeMedia): MimiDirectAlbum? {
    val data = slot.optJSONObject("snapshot") ?: return null
    if (data.opt("cat_id") != id) return null
    val rows = data.optJSONArray("photos") ?: return null
    if (rows.length() > 1500) return null
    val photos = List(rows.length()) { i ->
        val value = rows.optJSONObject(i) ?: return null
        val photo = (value.opt("id") as? String)?.takeIf(mimiPhotoId::matches) ?: return null
        val thumb = media.thumb(value.opt("url")) ?: return null
        val likes = mimiCount(value.opt("likes"))?.toInt()
        PublicAlbumPhoto(photo, "$thumb|", media.browse(value.opt("browse")).orEmpty(),
            value.optString("caption").take(160), "", mimiTileBadge(value, likes), "查看照片", likes = likes)
    }
    if (photos.map { it.id }.toSet().size != photos.size) return null
    val total = mimiCount(data.opt("total"))?.takeIf { it >= photos.size } ?: return null
    return MimiDirectAlbum(PublicAlbum(id, photos, AlbumPageInfo(false, false, false), visit, true,
        total, data.optString("revision")), data.optString("note"), null, false, slot.optString("lease"), emptyMap())
}

internal fun readMimiDirectAlbum(
    id: String, visit: String, data: JSONObject, media: MimiNativeMedia,
    previous: MimiDirectAlbum?, requestedBefore: String?, lease: String?,
): MimiDirectAlbum? {
    val append = data.opt("append") as? Boolean ?: return null
    val reset = data.opt("reset") as? Boolean ?: false
    val revision = (data.opt("photo_revision") as? String)?.takeIf { it.isEmpty() || versionPattern.matches(it) }
        ?: return null
    val total = mimiCount(data.opt("total")) ?: return null
    val rows = data.optJSONArray("photos") ?: return null
    if (rows.length() > 24 || rows.length() > total) return null
    val cursor = if (data.isNull("next_cursor")) null
        else (data.opt("next_cursor") as? String)?.takeIf(mimiCursor::matches) ?: return null
    if (cursor != null && (cursor == requestedBefore || rows.length() == 0 || revision.isBlank())) return null
    if (append && (reset || requestedBefore == null || previous?.live != true ||
        previous.next != requestedBefore || previous.album.revision != revision || previous.album.total != total)) return null
    if (!append && requestedBefore != null && !reset && previous?.album?.revision == revision) return null
    val photoIds = HashSet<String>()
    val photos = if (append) previous!!.album.photos.toMutableList() else mutableListOf()
    photos.mapTo(photoIds) { it.id }
    val cards = if (append) previous!!.cards.toMutableMap() else mutableMapOf()
    repeat(rows.length()) { i ->
        val row = rows.optJSONObject(i) ?: return null
        val photo = (row.opt("photo_id") as? String)?.takeIf(mimiPhotoId::matches) ?: return null
        if (!photoIds.add(photo)) return null
        val thumb = media.thumb(row.opt("thumb")).orEmpty()
        val browse = media.browse(row.opt("browse")).orEmpty()
        val liked = row.opt("liked") as? Boolean ?: return null
        val likes = mimiCount(row.opt("likes"))?.toInt() ?: return null
        photos.add(PublicAlbumPhoto(photo, thumb.takeIf(String::isNotEmpty)?.plus("|").orEmpty(), browse, row.optString("caption").take(160), "",
            mimiTileBadge(row, likes), "查看照片", liked, likes))
        cards[photo] = row
    }
    if (photos.size > total || photos.size > 4096 || cursor != null && photos.size >= total) return null
    // A validated head refresh on exactly the same snapshot must not throw away later pages.
    // Never retain a tail across visits, revision/total changes, reset, or reordered first-page IDs.
    if (!append && !reset && requestedBefore == null && cursor != null && previous?.live == true &&
        previous.album.id == id && previous.album.visit == visit && revision.isNotBlank() &&
        previous.album.revision == revision && previous.album.total == total && previous.album.photos.size > photos.size &&
        photos.indices.all { previous.album.photos[it].id == photos[it].id }) {
        return previous.copy(album = previous.album.copy(photos = photos + previous.album.photos.drop(photos.size)),
            cards = previous.cards + cards, note = data.optString("note").take(8000), lease = lease)
    }
    return MimiDirectAlbum(
        PublicAlbum(id, photos, AlbumPageInfo(cursor != null, false, false), visit, true, total, revision),
        data.optString("note").take(8000), cursor, true, lease, cards,
    )
}

internal fun mimiCatalogueWithSafeMedia(data: JSONObject, media: MimiNativeMedia): JSONObject {
    val rows = data.optJSONArray("cats") ?: return data
    return JSONObject(data.toString()).put("cats", JSONArray().apply {
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i)
            if (row == null) { put(JSONObject.NULL); continue }
            put(JSONObject(row.toString()).put("cover", media.thumb(row.opt("cover")).orEmpty()))
        }
    })
}

internal fun mergeMimiDirectDelta(snapshot: JSONObject, delta: JSONObject): JSONObject? {
    val before = MimiCatalogueBasis.fromSnapshot(snapshot) ?: return null
    val next = before.reconcileOrdinaryDelta(delta) ?: return null
    if (before.version.toString().toLongOrNull()?.let { version ->
        next.version.toString().toLongOrNull()?.let { it < version }
    } == true) return null
    val rows = LinkedHashMap<String, JSONObject>()
    for (src in listOf(snapshot.getJSONArray("cats"), delta.getJSONArray("cats"))) {
        repeat(src.length()) { i -> val row = src.getJSONObject(i); rows[row.getString("cat_id")] = row }
    }
    return JSONObject().put("version", next.version).put("cats", JSONArray(next.known.keys.map { rows.getValue(it) }))
}
