package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiDirectoryMemo
import cn.nynu.campusdemo.feature.cats.MimiNativeMedia
import cn.nynu.campusdemo.feature.cats.readMimiDirectAlbum
import cn.nynu.campusdemo.feature.cats.asMimiPublicPreview
import cn.nynu.campusdemo.feature.cats.mimiCachedAlbumCanExtend
import cn.nynu.campusdemo.feature.cats.readMimiSavedAlbum
import cn.nynu.campusdemo.feature.cats.mergeMimiDirectDelta

class MimiNativeSessionProjectionTest {
    @Test fun photoOnlyRefreshDoesNotReprojectTheDirectory() {
        val memo = MimiDirectoryMemo()
        val directory = JSONObject()
        val notes = JSONObject()
        var builds = 0
        repeat(20) { memo.get(directory, notes) { builds++; emptyList() } }
        assertEquals(1, builds)
        memo.get(directory, JSONObject()) { builds++; emptyList() }
        memo.get(JSONObject(), notes) { builds++; emptyList() }
        assertEquals(3, builds)
    }

    private val media = MimiNativeMedia("https://example.invalid/nynu")
    private val visit = "27d3ce19fa:1"
    private val a = "a".repeat(32)
    private val b = "b".repeat(32)
    private val hash = "c".repeat(64)

    private fun photo(id: String, picked: Boolean) = JSONObject().put("photo_id", id)
        .put("thumb", "/nynu/media/view/$id.$hash.webp")
        .put("browse", "media/browse/$id.$hash.webp").put("liked",picked).put("likes", 3)
        .put("identities",JSONArray()).put("unknown_cats", false)

    private fun reply(vararg photos: JSONObject, revision: String = "3", append: Boolean = false,
        reset: Boolean? = null, cursor: String? = null, total: Int = 2) =
        JSONObject().put("photo_revision",revision).put("photos",JSONArray(photos.toList()))
            .put("note","猫咪介绍").put("append",append).put("total",total).put("next_cursor",cursor ?: JSONObject.NULL)
            .also { if (reset != null) it.put("reset",reset) }

    @Test fun directAlbumUsesExactContinuationAndRetiresOldCursor() {
        val first = readMimiDirectAlbum("cat-A",visit,reply(photo(a,true),cursor="2026-12-17|$a"),media,null,null,"0:1")!!
        assertEquals(true,first.album.photos.single().liked)
        assertEquals("https://example.invalid/nynu/media/view/$a.$hash.webp|",first.album.photos.single().thumbnail)
        val more = readMimiDirectAlbum("cat-A",visit,reply(photo(b,false),append=true),media,first,first.next,"0:1")!!
        assertEquals(listOf(a,b),more.album.photos.map { it.id })
        assertNull(more.next)
        val refreshed = readMimiDirectAlbum("cat-A", visit,
            reply(photo(a,false),cursor="2026-12-17|$a"), media, more, null, "0:1")!!
        assertEquals(listOf(a,b), refreshed.album.photos.map { it.id })
        assertFalse(refreshed.album.photos.first().liked!!)
        assertNull(refreshed.next)
        val changed = readMimiDirectAlbum("cat-A", visit,
            reply(photo(b,true),revision="4",cursor="2026-12-17|$b"), media, more, null, "0:1")!!
        assertEquals(listOf(b), changed.album.photos.map { it.id })
        assertFalse(more.album.photos[1].liked!!)
        val reset = readMimiDirectAlbum("cat-A",visit,reply(photo(b,false),revision="4",total=1),media,first,first.next,"0:1")!!
        assertEquals(listOf(b),reset.album.photos.map { it.id })
        assertNull(readMimiDirectAlbum("cat-A",visit,reply(photo(b,false),revision="4",append=true),media,first,first.next,"0:1"))
        assertNull(readMimiDirectAlbum("cat-A",visit,reply(photo(a,false),append=true),media,first,first.next,"0:1"))
        assertNull(readMimiDirectAlbum("cat-A",visit,reply(photo(b,false),cursor=first.next),media,first,first.next,"0:1"))
    }

    @Test fun reopeningOnlyExtendsMatchingPublicPrefixWithFreshCursor() {
        val fresh = readMimiDirectAlbum("cat-A", visit, reply(photo(a,true),cursor="2026-12-17|$a"),media,null,null,"0:1")!!
        val two = readMimiDirectAlbum("cat-A",visit,reply(photo(b,false),append=true),media,fresh,fresh.next,"0:1")!!
        val preview = two.asMimiPublicPreview()
        assertEquals(listOf(a,b), preview.album.photos.map { it.id })
        assertTrue(preview.album.photos.all { it.liked == null })
        assertFalse(preview.live)
        assertNull(preview.next)
        assertNull(preview.lease)
        assertTrue(preview.cards.isEmpty())
        assertTrue(mimiCachedAlbumCanExtend(preview, fresh))
        assertFalse(mimiCachedAlbumCanExtend(preview, fresh.copy(album=fresh.album.copy(revision="4"))))
        assertFalse(mimiCachedAlbumCanExtend(preview, fresh.copy(album=fresh.album.copy(visit="different:1"))))
        assertFalse(mimiCachedAlbumCanExtend(preview, fresh.copy(album=fresh.album.copy(total=3L))))
        assertFalse(mimiCachedAlbumCanExtend(preview, fresh.copy(album=fresh.album.copy(photos=two.album.photos.reversed().take(1)))))
        assertFalse(mimiCachedAlbumCanExtend(preview, two))
    }

    @Test fun diskSnapshotNeverPersistsVoteMembershipOrContinuation() {
        val first = readMimiDirectAlbum("cat-A",visit,reply(photo(a,true),cursor="2026-12-17|$a"),media,null,null,"0:2")!!
        val data = first.storageJson()
        assertFalse(data.has("next_cursor"))
        assertFalse(data.getJSONArray("photos").getJSONObject(0).has("liked"))
        val saved = readMimiSavedAlbum("cat-A",visit,JSONObject().put("snapshot",data).put("lease","0:2"),media)!!
        assertNull(saved.album.photos[0].liked)
        assertNull(saved.next)
        assertFalse(saved.live)
        assertEquals(3,saved.album.photos[0].likes)
        assertNull(readMimiSavedAlbum("cat-B",visit,JSONObject().put("snapshot",data),media))
    }

    @Test fun approvedDerivativeUsesOnlyConfiguredOriginAndPrefixes() {
        assertNull(media.thumb("https://else.invalid/nynu/media/view/$a.$hash.webp"))
        assertNull(media.browse("/nynu/media/original/$a.$hash.webp"))
        assertNull(media.browse("/nynu/media/browse/$a.$hash.webp?token=x"))
        assertNull(media.thumb("http://example.invalid/nynu/media/view/$a.$hash.webp"))
        assertNull(media.thumb("//else.invalid/nynu/media/view/$a.$hash.webp"))
        assertEquals("https://example.invalid/nynu/media/view/$a.$hash.webp",
            media.thumb("/nynu/media/view/$a.$hash.webp"))
    }

    @Test fun deltaDoesNotRegressOrDiscardUnchangedCats() {
        fun item(id:String, revision:String) = JSONObject().put("cat_id",id).put("revision",revision)
            .put("photo_count",4).put("name","猫")
        val old = JSONObject().put("version","17").put("cats",JSONArray(listOf(item("cat-A","a".repeat(24)),item("cat-B","b".repeat(24)))))
        val delta = JSONObject().put("version","18").put("cats",JSONArray(listOf(item("cat-A","c".repeat(24)))))
            .put("removed",JSONArray())
        val new = mergeMimiDirectDelta(old,delta) ?: error("Missing merge")
        assertEquals(2,new.getJSONArray("cats").length())
        assertEquals("c".repeat(24),new.getJSONArray("cats").getJSONObject(0).getString("revision"))
        assertNull(mergeMimiDirectDelta(old,delta.put("version","16")))
    }
}
