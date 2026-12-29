package cn.nynu.campusdemo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.NativeCatCatalogCache

class NativeCatCatalogCacheTest {
    private class Disk(var raw: String? = null, var blocked: Boolean = false) {
        var committed = 0
        fun open() = NativeCatCatalogCache({ raw }, { value ->
            if (blocked) false else { raw = value; committed++; true }
        }, { it.startsWith("https://public.invalid/media/covers/") })
    }

    private fun raw(version: String = "unnumbered.next", catId: String = "fake-cat") =
        """{"version":"$version","cats":[{"cat_id":"$catId","name":"样本","photo_count":2}]}"""

    private fun snapshot(body: String) = JSONObject(body).getJSONObject("snapshot")

    @Test fun firstActivationPreservesStrictPublicDataAndUsesOpaqueVersions() {
        val disk = Disk()
        val cache = disk.open()
        val incoming = """{"at":123,"version":"opaque.rev-z","noncatalog":"discard","cats":[
            {"cat_id":"fake-b","name":"乙","cover":"https://public.invalid/media/covers/visible.webp","private":"discard","likes":3},
            {"cat_id":"fake-a","name":"甲","cover":"https://foreign.invalid/image","cachedCoverRevision":"still-current"}]}"""
        assertEquals("0", JSONObject(cache.load()).getString("revision"))
        val activated = snapshot(cache.activate("0", cache.prepare(incoming)))
        assertEquals("opaque.rev-z", activated.getString("version"))
        assertFalse(activated.has("noncatalog"))
        val rows = activated.getJSONArray("cats")
        assertEquals("fake-b", rows.getJSONObject(0).getString("cat_id"))
        assertTrue(rows.getJSONObject(0).has("cover"))
        assertFalse(rows.getJSONObject(0).has("private"))
        assertFalse(rows.getJSONObject(0).has("likes"))
        assertEquals("fake-a", rows.getJSONObject(1).getString("cat_id"))
        assertFalse(rows.getJSONObject(1).has("cover"))
        val saved = cache.save("1", cache.prepare(raw("opaque.rev-a"))!!)
        assertEquals("opaque.rev-a", snapshot(saved).getString("version"))
    }

    @Test fun malformedArchiveSealsAndLegitimateEmptyCatalogueDoesNotReviveOlderRows() {
        val disk = Disk()
        val cache = disk.open()
        assertNull(cache.prepare("""{"version":"v","cats":[{"cat_id":"a"},{"cat_id":"a"}]}"""))
        assertNull(cache.prepare("""{"version":"v","cats":[{"cat_id":"bad/path"}]}"""))
        val sealed = JSONObject(cache.activate("0", cache.prepare("bad archive")))
        assertEquals("1", sealed.getString("revision"))
        assertFalse(sealed.has("snapshot"))
        assertFalse(JSONObject(cache.activate("0", cache.prepare(raw())!!)).has("snapshot"))
        val empty = cache.prepare("""{"version":"complete-empty","cats":[]}""")!!
        assertEquals(0, snapshot(cache.save("1", empty)).getJSONArray("cats").length())
        assertEquals(0, snapshot(disk.open().activate("0", cache.prepare(raw())!!)).getJSONArray("cats").length())
        assertEquals(2, disk.committed)
    }

    @Test fun lateWriterAndFailedWriteDoNotOverwriteOrReopenArchive() {
        val disk = Disk()
        val first = disk.open()
        val second = disk.open()
        first.activate("0", first.prepare(raw("old-archive")))
        val future = first.prepare(raw("server-next"))!!
        assertEquals("2", JSONObject(first.save("1", future)).getString("revision"))
        assertEquals("", second.save("1", second.prepare(raw("late-page"))!!))
        disk.blocked = true
        assertEquals("", first.save("2", first.prepare(raw("write-failed"))!!))
        assertEquals("server-next", snapshot(second.activate("0", second.prepare(raw("archive-again")))).getString("version"))
        assertEquals(2, disk.committed)
    }

    @Test fun unconfirmedStoreAndCorruptRecordFailClosed() {
        val disk = Disk(blocked = true)
        val cache = disk.open()
        val old = cache.prepare(raw())!!
        assertEquals("", cache.activate("0", old))
        assertEquals("", cache.save("0", old))
        assertNull(disk.raw)
        disk.raw = """{"revision":"3","snapshot":false}"""
        disk.blocked = false
        assertEquals("", cache.load())
        assertEquals("", cache.activate("0", old))
        assertEquals("", cache.save("3", old))
        assertEquals(0, disk.committed)
    }
}
