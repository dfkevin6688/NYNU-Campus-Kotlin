package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

/** One parsed gallery wire row, already validated and normalized by [MimiArchiveCodec.parseReply]. */
internal class ArchiveWirePhoto(
    val id: String,
    val thumb: String,
    val browse: String,
    val caption: String,
    val likes: Long,
    /** `null` means the wire did not prove a boolean (`typeof wire.liked !== "boolean"`). */
    val liked: Boolean?,
    val identities: List<ArchiveIdentity>,
    val unknownCats: Boolean,
)

/** One parsed gallery reply (`fetchGallery` completion gate input). */
internal class ArchiveWireReply(
    val append: Boolean,
    val photos: List<ArchiveWirePhoto>,
    val total: Long,
    val next: String?,
    val revision: String?,
    val note: String,
)

/** Validated SQLite public-cache seed (`cat_id` already checked against the active album). */
internal class ArchiveSeed(
    val rows: List<ArchiveRow>,
    val total: Long,
    val revision: String?,
    val note: String?,
)

/** JavaScript-compatible JSON scalar rules shared by the archive owner and codec. */
internal object ArchiveJsonRules {
    const val MAX_SAFE = 9_007_199_254_740_991.0

    /** JavaScript truthiness for `!!x` / `x || ...` (objects and arrays are truthy). */
    fun truthy(value: Any?): Boolean = when (value) {
        null, JSONObject.NULL -> false
        is Boolean -> value
        is String -> value.isNotEmpty()
        is Number -> value.toDouble().let { it != 0.0 && !it.isNaN() }
        else -> true
    }

    /** JavaScript `Number(value)` where representable; `null` for "Not a Number". */
    fun jsNumber(value: Any?): Double? = when (value) {
        is Number -> value.toDouble()
        is String -> value.trim().let { text -> if (text.isEmpty()) 0.0 else text.toDoubleOrNull() }
        is Boolean -> if (value) 1.0 else 0.0
        else -> null
    }

    /** `Number(value) || 0` restricted to finite safe integers (the ledger's `likes`/`total`). */
    fun safeIntegral(value: Any?): Long? {
        val number = jsNumber(value) ?: return null
        if (!number.isFinite() || number % 1.0 != 0.0) return null
        if (number < -MAX_SAFE || number > MAX_SAFE) return null
        return number.toLong()
    }

    /**
     * `Number.isSafeInteger(likes) && likes >= 0 && typeof liked === "boolean"` for the confirmed
     * viewer like: JSON numbers only (a numeric string is not a number), non-negative, integral and
     * exactly representable. `0` and `false` are valid values, never treated as missing.
     */
    fun validLikeCount(value: Any?): Long? {
        if (value !is Number) return null
        val number = value.toDouble()
        if (!number.isFinite() || number % 1.0 != 0.0 || number < 0.0 || number > MAX_SAFE) return null
        return number.toLong()
    }

    /** `NativeCatAlbumCache.publicSnapshot`'s text rule (length bound + no disallowed controls). */
    fun acceptedText(value: String, max: Int): Boolean =
        value.length <= max && value.none { it.code < 32 && it !in "\n\r\t" || it.code == 127 }
}

/** Boundary limits shared by the archive parser, seed reader and merge rules. */
internal object MimiArchiveLimits {
    const val MAX_PHOTOS = 4096
    const val MAX_CAPTION = 160
    const val MAX_IDENTITIES = 32
    const val MAX_IDENTITY_NAME = 200
    const val MAX_MEDIA_LENGTH = 1024
}

/** Pure wire parser: JSONObject -> typed reply/seed. No state, no side effects. */
internal object MimiArchiveCodec {
    private const val MAX_PHOTOS = MimiArchiveLimits.MAX_PHOTOS
    private const val MAX_CAPTION = MimiArchiveLimits.MAX_CAPTION
    private const val MAX_IDENTITIES = MimiArchiveLimits.MAX_IDENTITIES
    private const val MAX_IDENTITY_NAME = MimiArchiveLimits.MAX_IDENTITY_NAME
    private const val MAX_MEDIA_LENGTH = MimiArchiveLimits.MAX_MEDIA_LENGTH

    /**
     * Parses one gallery reply as `fetchGallery` does: `photos` must be an array; rows without a
     * truthy `thumb` are filtered out (`reply.photos.filter(item => item.thumb)`); each remaining row
     * must be usable (`photo_id` valid public id, string `thumb`, string/absent `browse`/`view`/
     * `caption`, array/absent `identities`) or the whole reply is malformed. `liked` is a boolean or
     * unknown, `likes`/`total` follow `Number(x) || 0` with a safe-integer boundary, `next_cursor`
     * follows `x || null` with an opaque string cursor, `photo_revision` is an opaque string, `note`
     * follows `x || ""`, and only the strict boolean `append === true` appends.
     */
    fun parseReply(reply: JSONObject?): ArchiveWireReply? {
        if (reply == null) return null
        val source = reply.optJSONArray("photos") ?: return null
        if (source.length() > MAX_PHOTOS) return null
        val photos = ArrayList<ArchiveWirePhoto>(source.length())
        for (index in 0 until source.length()) {
            val row = source.optJSONObject(index) ?: return null
            val thumb = row.opt("thumb")
            if (!ArchiveJsonRules.truthy(thumb)) continue
            if (thumb !is String) return null
            val id = (row.opt("photo_id") as? String)?.takeIf(::validPublicAlbumId) ?: return null
            val browse = when {
                ArchiveJsonRules.truthy(row.opt("browse")) -> (row.opt("browse") as? String) ?: return null
                ArchiveJsonRules.truthy(row.opt("view")) -> (row.opt("view") as? String) ?: return null
                else -> ""
            }
            val caption = when {
                ArchiveJsonRules.truthy(row.opt("caption")) -> (row.opt("caption") as? String) ?: return null
                else -> ""
            }.take(MAX_CAPTION)
            val identities = when (val raw = row.opt("identities")) {
                null, JSONObject.NULL -> emptyList()
                !is JSONArray -> if (ArchiveJsonRules.truthy(raw)) return null else emptyList()
                else -> parseIdentities(raw)
            }
            val liked = row.opt("liked") as? Boolean
            photos.add(
                ArchiveWirePhoto(
                    id = id, thumb = thumb, browse = browse, caption = caption,
                    likes = ArchiveJsonRules.safeIntegral(row.opt("likes")) ?: 0L,
                    liked = liked, identities = identities,
                    unknownCats = ArchiveJsonRules.truthy(row.opt("unknown_cats")),
                )
            )
        }
        val rawNext = reply.opt("next_cursor")
        val next: String? = when {
            !ArchiveJsonRules.truthy(rawNext) -> null
            rawNext is String -> rawNext
            else -> return null
        }
        return ArchiveWireReply(
            append = reply.opt("append") == true,
            photos = photos,
            total = ArchiveJsonRules.safeIntegral(reply.opt("total"))?.takeIf { it >= 0L } ?: 0L,
            next = next,
            revision = reply.opt("photo_revision") as? String,
            note = (reply.opt("note") as? String).orEmpty(),
        )
    }

    /**
     * Parses the existing SQLite public snapshot (`cat_id`, public photos, `total`, optional
     * `note`/`revision`). Every seeded row is read-only/unknown: `liked = null`,
     * `likeUnconfirmed = true`; a cursor is never seeded; `total` falls back to `photos.size` when
     * missing or non-positive; `note` is only returned when non-empty. `null` for a foreign,
     * missing or malformed snapshot.
     */
    fun parseSeed(snapshot: JSONObject?, album: String): ArchiveSeed? {
        if (snapshot == null || snapshot.opt("cat_id") != album) return null
        val source = snapshot.optJSONArray("photos") ?: return null
        if (source.length() > MAX_PHOTOS) return null
        val rows = ArrayList<ArchiveRow>(source.length())
        val ids = HashSet<String>()
        for (index in 0 until source.length()) {
            val row = source.optJSONObject(index) ?: return null
            val id = (row.opt("id") as? String)?.takeIf(::validPublicAlbumId) ?: return null
            if (!ids.add(id)) return null
            val url = (row.opt("url") as? String)?.takeIf { it.isNotEmpty() } ?: return null
            val browse = row.opt("browse") as? String ?: ""
            val caption = ((row.opt("caption") as? String) ?: "").take(MAX_CAPTION)
            val likes = ArchiveJsonRules.safeIntegral(row.opt("likes")) ?: 0L
            val identities = when (val raw = row.opt("identities")) {
                null, JSONObject.NULL -> emptyList()
                is JSONArray -> parseIdentities(raw)
                else -> emptyList()
            }
            val unknownCats = ArchiveJsonRules.truthy(row.opt("unknownCats"))
            rows.add(ArchiveRow(id, url, browse, caption, likes, null, true, identities, unknownCats))
        }
        val storedTotal = ArchiveJsonRules.safeIntegral(snapshot.opt("total"))
        val total = if (storedTotal != null && storedTotal > 0) storedTotal else rows.size.toLong()
        val revision = snapshot.opt("revision") as? String
        val note = (snapshot.opt("note") as? String)?.takeIf { it.isNotEmpty() }
        return ArchiveSeed(rows, total, revision, note)
    }

    /** Public-safe identity marks: valid `cat_id`, accepted `name`, optional located `0..1` x/y. */
    fun parseIdentities(source: JSONArray): List<ArchiveIdentity> {
        val limit = minOf(source.length(), MAX_IDENTITIES)
        val marks = ArrayList<ArchiveIdentity>(limit)
        for (index in 0 until limit) {
            val mark = source.optJSONObject(index) ?: continue
            val catId = (mark.opt("cat_id") as? String)?.takeIf(::validPublicAlbumId) ?: continue
            val name = mark.opt("name") as? String ?: continue
            if (!ArchiveJsonRules.acceptedText(name, MAX_IDENTITY_NAME)) continue
            val x = (mark.opt("x") as? Number)?.toDouble()
            val y = (mark.opt("y") as? Number)?.toDouble()
            val located = x != null && y != null && x >= 0.0 && x <= 1.0 && y >= 0.0 && y <= 1.0
            marks.add(ArchiveIdentity(catId, name, if (located) x else null, if (located) y else null))
        }
        return marks
    }

    /** Mirrors `MimiOldViewerMerge.thumbnailKey` / the profile's `publicKey(photo.url)`. */
    fun thumbnailKey(value: String, media: String, policy: CatThumbnailPolicy): String {
        if (!media.startsWith("https://") || value.isEmpty() || value.length > MAX_MEDIA_LENGTH) return ""
        if (policy.urls(JSONArray().put(value).toString()).singleOrNull() != value) return ""
        return value + "|"
    }
}

