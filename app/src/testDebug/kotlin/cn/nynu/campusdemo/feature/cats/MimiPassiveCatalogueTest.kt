package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiCatalogueBasis
import cn.nynu.campusdemo.feature.cats.MimiFullCatalogueAdmission
import cn.nynu.campusdemo.feature.cats.MimiPassiveCatalogue
import cn.nynu.campusdemo.feature.cats.NativeCatCatalogCache

class MimiPassiveCatalogueTest {
    private val oldRow = "a".repeat(24)
    private val newRow = "b".repeat(24)
    private fun row(id: String, rev: String = oldRow, count: Int = 1) =
        JSONObject().put("cat_id",id).put("revision",rev).put("photo_count",count)
    private fun reply(v: String, cats: List<JSONObject>, removed: List<String> = emptyList()) =
        JSONObject().put("version",v).put("cats",JSONArray(cats)).put("removed",JSONArray(removed))
    private fun proof() = MimiFullCatalogueAdmission().registration("synthetic",true)!!.accepted(
        JSONObject("""{"status":"active","role":"user","code":"ABC-234"}"""),"")!!
    private fun comparison(basis: MimiCatalogueBasis) =
        JSONObject().put("version",basis.version).put("known",basis.knownJson())
    private fun packet(basis: MimiCatalogueBasis) = comparison(basis).put("token","synthetic")

    @Test fun oneOrdinaryFallbackCanCertifyOnlyThroughExistingSave() {
        var stored: String? = null
        var writes = 0
        val cache = NativeCatCatalogCache({stored},{stored=it;writes++;true},{false})
        val archive = reply("Z",listOf(row("cat-a")))
        val baseline = MimiCatalogueBasis.fromSnapshot(archive)!!
        cache.activate("0",cache.prepare(archive.toString()))
        assertNull(cache.approvedDelta("1",comparison(baseline).toString()))
        val (lease,kind) = cache.observeOrdinary("catUpdates",packet(baseline))!!
        val app = MimiPassiveCatalogue()
        val binding = proof()
        val actual = reply("A",listOf(row("cat-b",newRow,3)),listOf("cat-a"))
        app.finish(app.begin(lease,binding,kind),cache.currentLease()==lease,actual,"")
        assertEquals(1,writes)
        val current = MimiCatalogueBasis.fromSnapshot(actual)!!
        cache.save("1",cache.prepare(actual.toString())!!,app.take("1",binding))
        assertEquals(2,writes)
        assertEquals(current,cache.approvedDelta("2",comparison(current).toString()))
        assertNull(app.take("1",binding))
    }

    @Test fun anUnchangedOrPartialReplyDoesNotProveOldArchiveMembership() {
        val app = MimiPassiveCatalogue()
        val binding = proof()
        val base = MimiCatalogueBasis.fromSnapshot(reply("Z",listOf(row("cat-a"),row("cat-b"))))!!
        val kind = MimiPassiveCatalogue.Kind.Delta(base)
        app.finish(app.begin("1",binding,kind),true,reply("Z",emptyList()),"")
        assertNull(app.take("1",binding))
        app.finish(app.begin("1",binding,kind),true,reply("A",listOf(row("cat-a",newRow))),"")
        assertNull(app.take("1",binding))
        app.finish(app.begin("1",binding,kind),true,reply("A",emptyList(),listOf("cat-a","cat-b")),"")
        assertEquals(MimiCatalogueBasis("A",emptyMap()),app.take("1",binding))
    }

    @Test fun existingFullHasExplicitEmptyButNeverCoverOrMalformedResult() {
        val app = MimiPassiveCatalogue()
        val binding = proof()
        var stored: String? = null
        val cache = NativeCatCatalogCache({stored},{stored=it;true},{false})
        cache.activate("0",null)
        val full = JSONObject().put("token","synthetic")
        assertEquals(MimiPassiveCatalogue.Kind.Full,cache.observeOrdinary("catCatalog",full)?.second)
        assertNull(cache.observeOrdinary("catCatalog",JSONObject(full.toString()).put("cover_ids",JSONArray())))
        val notYet = MimiCatalogueBasis("x",emptyMap())
        assertNull(cache.observeOrdinary("catUpdates",packet(notYet)))
        val kind = MimiPassiveCatalogue.Kind.Full
        val empty = reply("A",emptyList())
        app.finish(app.begin("1",binding,kind),true,JSONObject().put("version","A").put("cats",JSONArray()),"")
        assertNull(app.take("1",binding))
        app.finish(app.begin("1",binding,kind),true,JSONObject(empty.toString()).put("reset",true),"")
        assertNull(app.take("1",binding))
        app.finish(app.begin("1",binding,kind),true,empty,"")
        cache.save("1",cache.prepare(empty.toString())!!,app.take("1",binding))
        val basis = MimiCatalogueBasis("A",emptyMap())
        assertEquals(basis,cache.approvedDelta("2",comparison(basis).toString()))
    }

    @Test fun replacementAndClearCannotInstallLateProofEvenIfLeaseReused() {
        val app = MimiPassiveCatalogue()
        val old = proof()
        val replacement = proof()
        val kind = MimiPassiveCatalogue.Kind.Full
        val valid = reply("A",listOf(row("cat-a")))
        val prior = app.begin("1",old,kind)
        val latest = app.begin("1",replacement,kind)
        app.finish(prior,true,valid,"")
        assertNull(app.take("1",replacement))
        app.finish(latest,true,valid,"")
        assertNull(app.take("1",old))
        val cleared = app.begin("1",old,kind)
        app.retire()
        app.finish(cleared,true,valid,"")
        assertNull(app.take("1",old))
        app.finish(app.begin("1",old,kind),true,valid,"")
        assertNull(app.take("2",old))
        app.finish(app.begin("1",old,kind),false,valid,"")
        assertNull(app.take("1",old))
        app.finish(app.begin("1",old,kind),true,valid,"upgrade_required")
        assertNull(app.take("1",old))
    }

    @Test fun aDifferentProposedSetAndStaleWriterNeverCertify() {
        var stored: String? = null
        val cache = NativeCatCatalogCache({stored},{stored=it;true},{false})
        val source = reply("Z",listOf(row("cat-a")))
        cache.activate("0",cache.prepare(source.toString()))
        val basis = MimiCatalogueBasis.fromSnapshot(source)!!
        assertNull(cache.observeOrdinary("catUpdates",packet(basis.copy(known=emptyMap()))))
        assertNull(cache.observeOrdinary("catUpdates",packet(basis.copy(version="z"))))
        assertNull(cache.observeOrdinary("catUpdates",packet(basis).put("extra",true)))
        val binding = proof()
        val app = MimiPassiveCatalogue()
        app.finish(app.begin("1",binding,MimiPassiveCatalogue.Kind.Full),true,source,"")
        cache.save("1",cache.prepare(source.toString())!!)
        assertEquals("",cache.save("1",cache.prepare(source.toString())!!,app.take("1",binding)))
        assertNull(cache.approvedDelta("2",comparison(basis).toString()))
    }
}
