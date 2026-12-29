package cn.nynu.campusdemo

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cn.nynu.campusdemo.feature.cats.MimiCatalogueBasis
import cn.nynu.campusdemo.feature.cats.MimiCatalogueUpdates
import cn.nynu.campusdemo.feature.cats.MimiFullCatalogueAdmission
import cn.nynu.campusdemo.feature.cats.NativeCatCatalogCache

class MimiCatalogueUpdatesTest {
    private val alpha = "a".repeat(24)
    private val beta = "b".repeat(24)
    private val binding = "synthetic-installation"
    private val confirmed = JSONObject("""{"status":"active","role":"user","code":"ABC-234"}""")
    private fun row(id: String, revision: String = alpha, count: Int = 1) =
        JSONObject().put("cat_id",id).put("revision",revision).put("photo_count",count)

    private fun server(version: String, cats: List<JSONObject>, removed: List<String> = emptyList()) =
        JSONObject().put("version",version).put("cats",JSONArray(cats)).put("removed",JSONArray(removed))

    private fun ready(): MimiCatalogueUpdates = MimiCatalogueUpdates().apply {
        val attempt = MimiFullCatalogueAdmission().registration(binding,true)!!
        observe(attempt)
        confirm(attempt,confirmed,"")
    }

    private fun compare(basis: MimiCatalogueBasis) =
        JSONObject().put("version",basis.version).put("known",basis.knownJson()).toString()

    @Test fun authoritativeKnownEqualityDoesNotUseOrderingAndRequiresEveryPublicEntry() {
        val base = MimiCatalogueBasis.fromSnapshot(server("Opaque/Z",listOf(row("cat-a"),row("cat-b",beta,3))))!!
        val grouped = JSONObject().put("cat-b", JSONArray().put(beta).put(3)).put("cat-a", JSONArray().put(alpha).put(1))
        assertEquals(base,MimiCatalogueBasis.fromJavascript(JSONObject().put("version","Opaque/Z").put("known",grouped)))
        assertNotEquals(base,MimiCatalogueBasis.fromJavascript(JSONObject().put("version","opaque/z").put("known",grouped)))
        assertNotEquals(base,MimiCatalogueBasis.fromJavascript(JSONObject().put("version","Opaque/Z")
            .put("known",JSONObject().put("cat-b",JSONArray().put(beta).put(3)))))
        assertNull(MimiCatalogueBasis.fromJavascript(JSONObject().put("version","Opaque/Z").put("known",grouped).put("extra",true)))
    }

    @Test fun unchangedDeleteResetAndMalformedDeltaAreNotInterchangeable() {
        val start = MimiCatalogueBasis.fromSnapshot(server("order-Z",listOf(row("cat-a"),row("cat-b"))))!!
        assertEquals(start,start.reconcileOrdinaryDelta(server("order-Z",emptyList())))
        val patched = start.reconcileOrdinaryDelta(server("order-A",listOf(row("cat-b",beta,2)),listOf("cat-a")))!!
        assertEquals("order-A",patched.version)
        assertEquals(setOf("cat-b"),patched.known.keys)
        assertEquals(2L,patched.known.getValue("cat-b").photoCount)
        assertEquals(emptySet<String>(),patched.reconcileOrdinaryDelta(server("reset",emptyList(),listOf("cat-b")))!!.known.keys)
        assertNull(start.reconcileOrdinaryDelta(server("order-Z",emptyList(),listOf("cat-a"))))
        assertNull(start.reconcileOrdinaryDelta(server("new",emptyList(),listOf("unknown"))))
        assertNull(start.reconcileOrdinaryDelta(server("new",listOf(row("cat-b")),listOf("cat-b"))))
        assertNull(start.reconcileOrdinaryDelta(server("new",emptyList()).put("reset",true)))
    }

    @Test fun genuineReceiptAndCacheLeaseAreRequiredAndOldWritersCannotWin() {
        var stored: String? = null
        val cache = NativeCatCatalogCache({stored},{stored=it;true},{false})
        val full = server("order-Z",listOf(row("cat-a")))
        val base = MimiCatalogueBasis.fromSnapshot(full)!!
        cache.activate("0",cache.prepare(full.toString()))
        assertNull(cache.approvedDelta("1",compare(base)))
        val receiptOwner = ready().apply { witnessFull(full,"") }
        val first = cache.save("1",cache.prepare(full.toString())!!,receiptOwner.takeReceipt())
        assertEquals("2",JSONObject(first).getString("revision"))
        assertEquals(base,cache.approvedDelta("2",compare(base)))
        assertNull(cache.approvedDelta("1",compare(base)))
        val offer = receiptOwner.admit("1",binding,base) as MimiCatalogueUpdates.Offer.Start
        val replacement = server("order-A",listOf(row("cat-b",beta)),listOf("cat-a"))
        assertTrue(receiptOwner.finish(offer.read,replacement,"")!!.confirmed)
        val now = server("order-A",listOf(row("cat-b",beta)))
        cache.save("2",cache.prepare(now.toString())!!,receiptOwner.takeReceipt())
        assertEquals("",cache.save("2",cache.prepare(full.toString())!!,base))
        assertEquals(MimiCatalogueBasis.fromSnapshot(now),cache.approvedDelta("3",compare(MimiCatalogueBasis.fromSnapshot(now)!!)))
    }

    @Test fun alreadyAcceptedTransportCannotBeDuplicatedAndFailureDestroysProof() {
        val owner = ready()
        val base = MimiCatalogueBasis.fromSnapshot(server("same",listOf(row("cat-a"))))!!
        val pending = owner.admit("8",binding,base) as MimiCatalogueUpdates.Offer.Start
        assertEquals(MimiCatalogueUpdates.Offer.Duplicate,owner.admit("8",binding,base))
        assertEquals(MimiCatalogueUpdates.Offer.Busy,owner.admit("9",binding,base))
        assertFalse(owner.finish(pending.read,null,"upgrade_required")!!.confirmed)
        assertNull(owner.finish(pending.read,server("same",emptyList()),""))
        assertEquals(MimiCatalogueUpdates.Offer.Unavailable,owner.admit("10",binding,base))
        val next = ready().admit("10","different-install",base) as MimiCatalogueUpdates.Offer.Revoked
        assertNull(next.predecessor)
    }
}
