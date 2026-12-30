package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.CatBrowseUrl
import cn.nynu.campusdemo.feature.cats.CatThumbnailPolicy
import cn.nynu.campusdemo.feature.cats.NativeCatAlbumCache

class NativeCatAlbumCacheTest {
    private class Memory : NativeCatAlbumCache.AlbumRecords {
        val generation = mutableMapOf<String, Long>()
        val rows = mutableMapOf<Pair<String, String>, Pair<Long, String?>>()
        var writes = 0
        var blocked = false
        override fun get(scope: String, album: String): NativeCatAlbumCache.Slot {
            val row = rows[scope to album]
            return NativeCatAlbumCache.Slot(generation[scope] ?: 0, row?.first ?: 0, row?.second)
        }
        override fun write(scope: String, album: String, current: NativeCatAlbumCache.Slot, snapshot: String?):
            NativeCatAlbumCache.Slot? {
            if (blocked || current.lease != get(scope, album).lease) return null
            rows[scope to album] = current.revision + 1 to snapshot
            writes++
            return get(scope,album)
        }
        override fun clear(scope: String): Boolean {
            if (blocked) return false
            generation[scope] = (generation[scope] ?: 0) + 1
            rows.keys.removeAll { it.first == scope }
            return true
        }
        fun cache(): NativeCatAlbumCache {
            val policy = CatThumbnailPolicy("https://public.invalid")
            val browse = CatBrowseUrl("https://public.invalid")
            return NativeCatAlbumCache(this, { policy.urls(org.json.JSONArray().put(it).toString()).size == 1 },
                { browse.publicUrl(it) != null })
        }
    }

    private fun sample() = """{"cat_id":"album-a","total":2,"revision":"old.opaque","next":"old-cursor","photos":[
      {"id":"photo-a","url":"https://public.invalid/media/view/a.b.webp","browse":"https://public.invalid/media/browse/a.b.webp",
       "liked":true,"likes":3,"caption":"本地样本","identities":[{"cat_id":"cat-a","name":"样本","x":0.5,"y":0.2,"extra":true}]},
      {"id":"photo-b","url":"https://public.invalid/media/view/b.webp","browse":"https://foreign.invalid/media/browse/b.webp",
       "liked":false,"likes":0,"note":"not an album field"}]}"""

    @Test fun onlyPublicImagesAndMetadataCrossArchiveBoundary() {
        val cache = Memory().cache()
        val output = JSONObject(cache.publicSnapshot("album-a", sample())!!)
        val photos = output.getJSONArray("photos")
        assertEquals(2, photos.length())
        assertEquals("old.opaque", output.getString("revision"))
        assertFalse(output.has("next"))
        assertFalse(photos.getJSONObject(0).has("liked"))
        assertFalse(photos.getJSONObject(1).has("liked"))
        assertEquals("https://public.invalid/media/browse/a.b.webp", photos.getJSONObject(0).getString("browse"))
        assertEquals("", photos.getJSONObject(1).getString("browse"))
        assertEquals(0.5, photos.getJSONObject(0).getJSONArray("identities").getJSONObject(0).getDouble("x"), 0.0)
        assertFalse(photos.getJSONObject(0).getJSONArray("identities").getJSONObject(0).has("extra"))
        assertNull(cache.publicSnapshot("another-album", sample()))
        assertNull(cache.publicSnapshot("album-a", sample().replace("photo-b","photo-a")))
        assertNull(cache.publicSnapshot("album-a", sample().replace("/media/view/","/media/private/")))
        assertEquals(0, JSONObject(cache.publicSnapshot("album-a", """{"cat_id":"album-a","photos":[]}""")!!)
            .getJSONArray("photos").length())
    }

    @Test fun originalArchiveCannotResurrectAfterClearAndLateRepliesCannotWrite() {
        val memory = Memory()
        val cache = memory.cache()
        val archived = cache.publicSnapshot("album-a",sample())
        assertTrue(JSONObject(cache.load("scope-a","album-a")).getBoolean("importArchive"))
        assertEquals("0:1",JSONObject(cache.activate("scope-a","album-a","0:0",archived)).getString("lease"))
        assertTrue(cache.clear("scope-a"))
        assertEquals("",cache.activate("scope-a","album-a","0:0",archived))
        assertEquals("",cache.save("scope-a","album-a","0:1",archived!!))
        val newHead = JSONObject(cache.load("scope-a","album-a"))
        assertEquals("1:0",newHead.getString("lease"))
        assertFalse(newHead.getBoolean("importArchive"))
        val activation = JSONObject(cache.activate("scope-a","album-a","1:0",archived))
        assertFalse(activation.has("snapshot"))
        assertTrue(JSONObject(cache.load("different-scope","album-a")).getBoolean("importArchive"))
    }

    @Test fun competingWritersAndEvictedBodiesDoNotReseedOrReplaceCurrentSlot() {
        val memory = Memory()
        val first = memory.cache()
        val second = memory.cache()
        val old = first.publicSnapshot("album-a",sample())!!
        first.activate("test","album-a","0:0",old)
        val live = first.publicSnapshot("album-a",sample().replace("old.opaque","new.opaque"))!!
        assertEquals("0:2",JSONObject(first.save("test","album-a","0:1",live)).getString("lease"))
        assertEquals("",second.save("test","album-a","0:1",old))
        memory.blocked = true
        assertEquals("",first.save("test","album-a","0:2",old))
        assertEquals("new.opaque", JSONObject(second.load("test","album-a")).getJSONObject("snapshot").getString("revision"))
        assertEquals(2,memory.writes)
        memory.rows["test" to "album-a"] = 2L to null
        val held = JSONObject(second.activate("test","album-a","0:0",old))
        assertFalse(held.has("snapshot"))
        assertFalse(held.getBoolean("importArchive"))
    }
}
