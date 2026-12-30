package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.ArchiveIdentity
import cn.nynu.campusdemo.feature.cats.ArchiveJsonRules
import cn.nynu.campusdemo.feature.cats.ArchiveOverlay
import cn.nynu.campusdemo.feature.cats.ArchiveRow
import cn.nynu.campusdemo.feature.cats.CatBrowseUrl
import cn.nynu.campusdemo.feature.cats.CatThumbnailPolicy
import cn.nynu.campusdemo.feature.cats.MimiArchiveCodec
import cn.nynu.campusdemo.feature.cats.MimiArchiveJson

/** Synthetic JVM tests for the extracted pure archive codec / merge / JSON components. */
class MimiArchiveCodecTest {
    private val base = "https://synthetic.example.invalid/campus"
    private val media = "$base/media/"
    private val album = "fixture-album"
    private val thumbPolicy = CatThumbnailPolicy(base)
    private val browsePolicy = CatBrowseUrl(base)

    private fun thumb(id: String) = "${media}view/$id.webp"
    private fun browse(id: String) = "${media}browse/$id.webp"

    private fun wireRow(id: String, edit: JSONObject.() -> Unit = {}) = JSONObject().apply {
        put("photo_id", id)
        put("thumb", thumb(id))
        put("browse", browse(id))
        put("caption", "caption $id")
        put("likes", 2)
        put("liked", false)
        edit()
    }

    private fun reply(rows: List<Any?>, edit: JSONObject.() -> Unit = {}) = JSONObject().apply {
        put("photos", JSONArray(rows))
        edit()
    }

    private fun row(id: String, url: Any? = thumb(id), edit: JSONObject.() -> Unit = {}) = JSONObject().apply {
        put("id", id)
        if (url != null) put("url", url)
        put("browse", browse(id))
        put("caption", "caption $id")
        put("likes", 3)
        put("identities", JSONArray())
        put("unknownCats", false)
        edit()
    }

    // ---- parseReply -------------------------------------------------------------------------

    @Test fun parseReplyFiltersThumblessRowsAndNormalizesFields() {
        val longCaption = "c".repeat(200)
        val valid = wireRow("photo-1") {
            put("likes", "5")
            put("caption", longCaption)
            remove("browse")
            put("view", browse("photo-1"))
            remove("liked")
            put("identities", JSONArray().put(JSONObject().put("cat_id", "cat-1").put("name", "团子")
                .put("x", 0.5).put("y", 0.25)))
            put("unknown_cats", 1)
        }
        val reply = reply(listOf(JSONObject().put("photo_id", "drop"), valid)) {
            put("append", true)
            put("total", "7")
            put("photo_revision", "rev-2")
            put("note", "hello")
            put("next_cursor", "cur-1")
        }
        val parsed = MimiArchiveCodec.parseReply(reply)
        assertNotNull(parsed)
        assertEquals(true, parsed!!.append)
        assertEquals(1, parsed.photos.size)
        val photo = parsed.photos.single()
        assertEquals("photo-1", photo.id)
        assertEquals(5L, photo.likes)
        assertEquals(160, photo.caption.length)
        assertEquals(browse("photo-1"), photo.browse)
        assertNull(photo.liked)
        assertTrue(photo.unknownCats)
        assertEquals(listOf(ArchiveIdentity("cat-1", "团子", 0.5, 0.25)), photo.identities)
        assertEquals(7L, parsed.total)
        assertEquals("rev-2", parsed.revision)
        assertEquals("cur-1", parsed.next)
        assertEquals("hello", parsed.note)
    }

    @Test fun parseReplyRejectsMalformedShapesAndUsesJsNumberFallbacks() {
        assertNull(MimiArchiveCodec.parseReply(null))
        assertNull(MimiArchiveCodec.parseReply(JSONObject().put("photos", "no")))
        assertNull(MimiArchiveCodec.parseReply(reply(listOf("not-an-object"))))
        assertNull(MimiArchiveCodec.parseReply(reply(listOf(wireRow("photo-1").put("thumb", 3)))))
        assertNull(MimiArchiveCodec.parseReply(reply(listOf(wireRow("../bad")))))
        assertNull(MimiArchiveCodec.parseReply(reply(listOf(wireRow("photo-1").put("browse", 3)))))
        assertNull(MimiArchiveCodec.parseReply(reply(listOf(wireRow("photo-1").put("caption", 3)))))
        assertNull(MimiArchiveCodec.parseReply(reply(listOf(wireRow("photo-1").put("identities", "x")))))
        assertNull(MimiArchiveCodec.parseReply(reply(listOf(wireRow("photo-1"))) { put("next_cursor", 5) }))

        val fallback = MimiArchiveCodec.parseReply(reply(listOf(wireRow("photo-1") {
            put("likes", 1.5)
        })) {
            put("total", -3)
            put("append", "true")
        })
        assertNotNull(fallback)
        assertEquals(0L, fallback!!.photos.single().likes)
        assertEquals(0L, fallback.total)
        assertFalse(fallback.append)
        assertEquals("", fallback.note)
    }

    // ---- parseSeed --------------------------------------------------------------------------

    @Test fun parseSeedMarksEveryRowUnknownAndValidatesSnapshot() {
        val snapshot = JSONObject()
            .put("cat_id", album)
            .put("photos", JSONArray(listOf(row("photo-1").put("liked", true).put("likeUnconfirmed", false))))
            .put("total", 0)
            .put("revision", "rev-seed")
            .put("note", "")
        val seed = MimiArchiveCodec.parseSeed(snapshot, album)
        assertNotNull(seed)
        val seeded = seed!!.rows.single()
        assertNull(seeded.liked)
        assertTrue(seeded.likeUnconfirmed)
        assertEquals(1L, seed.total)
        assertEquals("rev-seed", seed.revision)
        assertNull(seed.note)

        assertEquals(9L, MimiArchiveCodec.parseSeed(snapshot.put("total", 9), album)!!.total)
        assertEquals("hello", MimiArchiveCodec.parseSeed(snapshot.put("note", "hello"), album)!!.note)
        assertNull(MimiArchiveCodec.parseSeed(snapshot, "another-album"))
        assertNull(MimiArchiveCodec.parseSeed(JSONObject().put("cat_id", album), album))
        assertNull(MimiArchiveCodec.parseSeed(snapshot.put("photos",
            JSONArray(listOf(row("photo-1"), row("photo-1")))), album))
        assertNull(MimiArchiveCodec.parseSeed(snapshot.put("photos",
            JSONArray(listOf(row("photo-1", url = null)))), album))
        assertNull(MimiArchiveCodec.parseSeed(snapshot.put("photos",
            JSONArray(listOf(row("photo-1", url = "")))), album))
    }

    @Test fun parseIdentitiesFiltersAndClampsCoordinates() {
        val array = JSONArray()
            .put(JSONObject().put("cat_id", "bad/id").put("name", "drop"))
            .put(JSONObject().put("cat_id", "cat-1").put("name", ""))
            .put(JSONObject().put("cat_id", "cat-2").put("name", "n".repeat(201)))
            .put(JSONObject().put("cat_id", "cat-3").put("name", "ok").put("x", 1.5).put("y", 0.2))
            .put(JSONObject().put("cat_id", "cat-4").put("name", "located").put("x", 1).put("y", 0))
            .put(JSONObject().put("cat_id", "cat-5").put("name", "line\nbreak"))
        val marks = MimiArchiveCodec.parseIdentities(array)
        assertEquals(4, marks.size)
        assertEquals(ArchiveIdentity("cat-1", "", null, null), marks[0])
        assertEquals(ArchiveIdentity("cat-3", "ok", null, null), marks[1])
        assertEquals(ArchiveIdentity("cat-4", "located", 1.0, 0.0), marks[2])
        assertEquals(ArchiveIdentity("cat-5", "line\nbreak", null, null), marks[3])
    }

    @Test fun jsonRulesFollowJavaScriptNumberSemantics() {
        assertEquals(5L, ArchiveJsonRules.safeIntegral(" 5 "))
        assertEquals(0L, ArchiveJsonRules.safeIntegral(" "))
        assertEquals(1L, ArchiveJsonRules.safeIntegral(true))
        assertNull(ArchiveJsonRules.safeIntegral("abc"))
        assertNull(ArchiveJsonRules.safeIntegral(2.5))
        assertNull(ArchiveJsonRules.safeIntegral(9_007_199_254_740_992.0))
        assertNull(ArchiveJsonRules.validLikeCount("3"))
        assertEquals(0L, ArchiveJsonRules.validLikeCount(0))
        assertNull(ArchiveJsonRules.validLikeCount(-1))
        assertNull(ArchiveJsonRules.validLikeCount(1.5))
        assertFalse(ArchiveJsonRules.truthy(0))
        assertFalse(ArchiveJsonRules.truthy(""))
        assertTrue(ArchiveJsonRules.truthy(JSONArray()))
        assertTrue(ArchiveJsonRules.acceptedText("a\nb", 3))
        assertFalse(ArchiveJsonRules.acceptedText("a\u0001b", 3))
    }

    // ---- projections ------------------------------------------------------------------------

    @Test fun serializationSeparatesLivePublicAndProfileShapes() {
        val identities = listOf(
            ArchiveIdentity("cat-1", "团子", 0.5, 0.25),
            ArchiveIdentity("cat-2", "橘座"),
        )
        val unknown = ArchiveRow("photo-1", thumb("photo-1"), browse("photo-1"), "cap", 4, null, true, identities)
        val live = MimiArchiveJson.rowJson(unknown)
        assertFalse(live.has("liked"))
        assertEquals(true, live.getBoolean("likeUnconfirmed"))
        assertEquals(true, live.getJSONArray("identities").getJSONObject(0).has("x"))
        assertFalse(live.getJSONArray("identities").getJSONObject(1).has("x"))

        val confirmed = unknown.copy(liked = true, likeUnconfirmed = false)
        val liveConfirmed = MimiArchiveJson.rowJson(confirmed)
        assertEquals(true, liveConfirmed.getBoolean("liked"))
        assertFalse(liveConfirmed.has("likeUnconfirmed"))

        val publicRow = MimiArchiveJson.publicPhotoJson(confirmed)
        assertFalse(publicRow.has("liked"))
        assertFalse(publicRow.has("likeUnconfirmed"))
        val cache = JSONObject(MimiArchiveJson.publicCacheJson(album, listOf(confirmed), null, null, null))
        assertEquals("", cache.getString("note"))
        assertFalse(cache.has("total"))
        assertFalse(cache.has("revision"))
        val fullCache = JSONObject(MimiArchiveJson.publicCacheJson(album, listOf(confirmed), 12, "rev-9", "note"))
        assertEquals(12L, fullCache.getLong("total"))
        assertEquals("rev-9", fullCache.getString("revision"))
        assertEquals("note", fullCache.getString("note"))

        val profile = MimiArchiveJson.profilePhotoJson(confirmed, null, media, thumbPolicy, browsePolicy)
        assertEquals(thumb("photo-1") + "|", profile.getString("key"))
        assertEquals("photo-1", profile.getString("photoId"))
        assertTrue(profile.isNull("button"))
        assertEquals("", profile.getString("text"))
        val overlay = ArchiveOverlay(oldViewerAction = "cat-ui-3", tileBadge = "新增", tileLabel = "第 2 张")
        val withOverlay = MimiArchiveJson.profilePhotoJson(confirmed, overlay, media, thumbPolicy, browsePolicy)
        assertEquals("新增", withOverlay.getString("text"))
        assertEquals("cat-ui-3", withOverlay.getJSONObject("button").getString("action"))
        assertEquals("第 2 张", withOverlay.getJSONObject("button").getString("text"))
        assertEquals("", MimiArchiveJson.profilePhotoJson(confirmed, null, "http://insecure.example/", thumbPolicy, browsePolicy).getString("key"))
    }
}
