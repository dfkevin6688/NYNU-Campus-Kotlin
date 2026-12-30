package cn.nynu.campusdemo.feature.cats

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiCatalogueBasis
import cn.nynu.campusdemo.feature.cats.MimiColdDirectory
import cn.nynu.campusdemo.feature.cats.MimiColdRows
import cn.nynu.campusdemo.feature.cats.NativeCatCatalogCache
import cn.nynu.campusdemo.feature.cats.selectCats

class MimiColdDirectoryTest {
    private val rev = "a".repeat(24)
    private val seed = """[
        {"id":"cat-a","name":"Seed A","aliases":"Grey","shortAlias":"Short","status":"adopted","photo":"cats/portraits/a.webp"},
        {"id":"cat-b","name":"Seed B","aliases":"","shortAlias":"","status":"deceased","photo":"cats/portraits/b.webp"}
    ]"""
    private fun notes(revision: String = "1") = JSONObject("""{"revision":"$revision","follows":["cat-a"],"seen":{"cat-a":0}}""")
    private fun public(items: String) = JSONObject("""{"version":"documented-opaque","at":2000,"cats":[$items]}""")
    private fun row(id: String, name: String, cover: String = "", status: String = "pending", count: Int = 3) =
        """{"cat_id":"$id","name":"$name","photo_count":$count,"revision":"$rev","cover":"$cover","status":"$status"}"""

    @Test fun mergesSameSeedOrderPendingLabelsBadgesAndCachedCoverChoice() {
        val remote = "https://public.invalid/media/covers/a.webp"
        val snapshot = public(listOf(row("cat-new","Server new",count=7),
            row("cat-multi-example","Hidden"),row("cat-a","Server A",remote)).joinToString(","))
        val rows = MimiColdDirectory.project(seed,snapshot,notes())!!
        assertEquals(listOf("cat-a","cat-new"),rows.map { it.id })
        val a = rows.first()
        assertEquals("Server A",a.name)
        assertEquals("adopted",a.status)
        assertEquals("Grey Short",a.aliases)
        assertEquals("已领养 · Short",a.label)
        assertEquals("$remote|cats/portraits/a.webp",a.photoKey)
        assertTrue(a.followed)
        assertEquals(3,a.added)
        assertEquals("campus",rows.last().status)
        assertEquals(0,rows.last().added)
        assertEquals(listOf(a),selectCats(rows,"followed","Grey"))
        assertEquals(listOf(rows.last()),selectCats(rows,"campus","server"))
    }

    @Test fun preservesDefaultCoverAndSeedFallbackWhenServerEmpty() {
        val alternate = "https://public.invalid/media/view/b.webp"
        val byFallback = MimiColdDirectory.project(seed,public(row("cat-b","",alternate,"missing")),notes())!!.single()
        assertEquals("cats/portraits/b.webp",byFallback.photoKey)
        assertEquals("Seed B",byFallback.name)
        assertEquals("失踪",byFallback.label)
        val builtIn = MimiColdDirectory.project(seed,public(""),notes())!!
        assertEquals(listOf("cat-a","cat-b"),builtIn.map { it.id })
        assertEquals(0,builtIn.first().added)
        assertNull(MimiColdDirectory.project(seed,public(""),notes("0")))
        assertNull(MimiColdDirectory.project(seed+"doNotEvaluate()",public(""),notes()))
    }

    @Test fun bundledSeedIsSingleDataAssetRatherThanAnEvaluatedScript() {
        val source = listOf(File("src/main/assets/cats-seed.json"),File("app/src/main/assets/cats-seed.json"))
            .first { it.isFile }.readText()
        val rows = MimiColdDirectory.project(source,public(""),notes())!!
        assertTrue(rows.isNotEmpty())
        assertTrue(rows.all { it.name.isNotBlank() })
        assertEquals(rows.size,rows.map { it.id }.toSet().size)
    }

    @Test fun archiveAtCannotReplaceServerReceiptAndFreshnessDoesNotRenewOnLocalCoverWrites() {
        var saved: String? = null
        var now = 2000L
        val cache = NativeCatCatalogCache({saved},{saved=it;true},{true},{now})
        val live = public(row("cat-a","Server"))
        val draft = cache.prepare(live.toString())!!
        cache.activate("0",draft)
        assertNull(cache.coldDisplay(now))
        cache.save("1",draft,MimiCatalogueBasis.fromSnapshot(live))
        assertNotNull(cache.coldDisplay(now))
        assertNull(cache.coldDisplay(now-1))
        now += MimiColdDirectory.FRESH_MS - 1
        cache.save("2",draft,null)
        assertNotNull(cache.coldDisplay(now))
        assertNull(cache.coldDisplay(now+1))
    }

    @Test fun scopedColdPreviewCannotOutliveScopeExitOrFreshDeadline() {
        val shown = MimiColdRows("episode","guest_scope",8,60_000,emptyList())
        assertTrue(shown.visible("episode",8,false,59_999))
        assertFalse(shown.visible("episode",8,false,60_000))
        assertFalse(shown.visible("episode",8,true,59_999))
        assertFalse(shown.visible("other",8,false,59_999))
        assertFalse(shown.visible("episode",9,false,59_999))
    }
}
