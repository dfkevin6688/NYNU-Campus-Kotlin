package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

/** Pure JSON projections of typed archive rows (snapshot rows, SQLite public cache, profile page). */
internal object MimiArchiveJson {

    fun identitiesJson(marks: List<ArchiveIdentity>): JSONArray {
        val array = JSONArray()
        for (mark in marks) {
            val item = JSONObject().put("cat_id", mark.catId).put("name", mark.name)
            if (mark.x != null && mark.y != null) item.put("x", mark.x).put("y", mark.y)
            array.put(item)
        }
        return array
    }

    /** One live snapshot row (JS ledger field names; `liked` only when confirmed). */
    fun rowJson(row: ArchiveRow): JSONObject = JSONObject().apply {
        put("url", row.thumbnail)
        put("browse", row.browse)
        put("id", row.id)
        put("caption", row.caption)
        put("likes", row.likes)
        row.liked?.let { put("liked", it) }
        put("identities", identitiesJson(row.identities))
        put("unknownCats", row.unknownCats)
        if (row.likeUnconfirmed) put("likeUnconfirmed", true)
    }

    /** SQLite public-cache photo row: no `liked`, `likeUnconfirmed`, cursor or overlay fields. */
    fun publicPhotoJson(row: ArchiveRow): JSONObject = JSONObject()
        .put("id", row.id)
        .put("url", row.thumbnail)
        .put("browse", row.browse)
        .put("caption", row.caption)
        .put("likes", row.likes)
        .put("identities", identitiesJson(row.identities))
        .put("unknownCats", row.unknownCats)

    /** `writeGalleryCache` input (`cat_id`, public photos, `note` string, optional `total`/`revision`). */
    fun publicCacheJson(
        album: String,
        rows: List<ArchiveRow>,
        total: Long?,
        revision: String?,
        note: String?,
    ): String {
        val photos = JSONArray()
        for (row in rows) photos.put(publicPhotoJson(row))
        val data = JSONObject()
            .put("cat_id", album)
            .put("photos", photos)
            .put("note", note ?: "")
        total?.let { data.put("total", it) }
        revision?.let { data.put("revision", it) }
        return data.toString()
    }

    /** `profile()` photo row: `key`/`photoId`/`browse`/`caption`/`text`/`button` (JSON null if no action). */
    fun profilePhotoJson(
        row: ArchiveRow,
        overlay: ArchiveOverlay?,
        media: String,
        thumbPolicy: CatThumbnailPolicy,
        browsePolicy: CatBrowseUrl,
    ): JSONObject {
        val shown = overlay ?: ArchiveOverlay()
        val item = JSONObject()
            .put("key", MimiArchiveCodec.thumbnailKey(row.thumbnail, media, thumbPolicy))
            .put("photoId", row.id)
            .put("browse", browsePolicy.publicUrl(row.browse).orEmpty())
            .put("caption", row.caption)
            .put("text", shown.tileBadge)
        if (shown.oldViewerAction.isEmpty()) {
            item.put("button", JSONObject.NULL)
        } else {
            item.put("button", JSONObject().put("action", shown.oldViewerAction).put("text", shown.tileLabel))
        }
        return item
    }

    fun profilePhotosJson(
        rows: List<ArchiveRow>,
        media: String,
        thumbPolicy: CatThumbnailPolicy,
        browsePolicy: CatBrowseUrl,
        overlays: Map<String, ArchiveOverlay>,
    ): JSONArray {
        val photos = JSONArray()
        for (row in rows) photos.put(profilePhotoJson(row, overlays[row.id], media, thumbPolicy, browsePolicy))
        return photos
    }
}
