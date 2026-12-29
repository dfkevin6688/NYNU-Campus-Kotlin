package cn.nynu.campusdemo.feature.cats

import org.json.JSONArray
import org.json.JSONObject

/** No credentials or response body: only the documented ordinary catalogue version and known set. */
internal data class MimiCatalogueBasis(val version: Any, val known: Map<String, KnownCat>) {
    data class KnownCat(val revision: String, val photoCount: Long)

    fun knownJson() = JSONObject().apply {
        known.forEach { (id, value) -> put(id, JSONArray().put(value.revision).put(value.photoCount)) }
    }

    fun reconcileOrdinaryDelta(reply: JSONObject): MimiCatalogueBasis? {
        if (reply.opt("reset") == true) return null // not a mode of the documented patch operation
        val next = readVersion(reply.opt("version")) ?: return null
        val changed = readRows(reply.optJSONArray("cats")) ?: return null
        val removed = reply.optJSONArray("removed") ?: return null
        if (removed.length() > MAX) return null
        val deletions = HashSet<String>()
        for (i in 0 until removed.length()) {
            val id = removed.opt(i) as? String ?: return null
            if (!deletions.add(id) || id !in known || id in changed) return null
        }
        if (next == version && (changed.isNotEmpty() || deletions.isNotEmpty())) return null
        val after = LinkedHashMap(known)
        changed.forEach { (id, cat) -> after[id] = cat }
        deletions.forEach(after::remove)
        return MimiCatalogueBasis(next,after)
    }

    companion object {
        private const val MAX = 1000
        private val idPattern = Regex("[A-Za-z0-9_-]{1,64}")
        private val revisionPattern = Regex("(?:[a-f0-9]{24})?")

        private fun readVersion(value: Any?): Any? = when (value) {
            is String -> value.takeIf { it.isNotBlank() && it.length <= 256 && it.none { c -> c.code < 32 || c.code == 127 } }
            is Int, is Long -> (value as Number).toLong().takeIf { it >= 0 }
            else -> null
        }

        private fun readCount(value: Any?): Long? =
            if (value is Int || value is Long) (value as Number).toLong().takeIf { it in 0L..Int.MAX_VALUE.toLong() }
            else null

        private fun readRows(rows: JSONArray?): Map<String,KnownCat>? {
            if (rows == null || rows.length() > MAX) return null
            val known = LinkedHashMap<String,KnownCat>()
            for (i in 0 until rows.length()) {
                val item = rows.optJSONObject(i) ?: return null
                val id = item.opt("cat_id") as? String ?: return null
                if (!idPattern.matches(id) || id in known) return null
                val revision = (item.opt("revision") as? String)?.takeIf(revisionPattern::matches) ?: return null
                val count = readCount(item.opt("photo_count")) ?: return null
                known[id] = KnownCat(revision,count)
            }
            return known
        }

        fun fromSnapshot(data: JSONObject): MimiCatalogueBasis? {
            val version = readVersion(data.opt("version")) ?: return null
            val rows = readRows(data.optJSONArray("cats")) ?: return null
            return MimiCatalogueBasis(version,rows)
        }

        fun fromJavascript(data: JSONObject): MimiCatalogueBasis? {
            if (data.length() != 2) return null
            val version = readVersion(data.opt("version")) ?: return null
            val supplied = data.optJSONObject("known") ?: return null
            if (supplied.length() > MAX) return null
            val known = LinkedHashMap<String,KnownCat>()
            for (id in supplied.keys()) {
                if (!idPattern.matches(id)) return null
                val pair = supplied.optJSONArray(id) ?: return null
                if (pair.length() != 2) return null
                val revision = (pair.opt(0) as? String)?.takeIf(revisionPattern::matches) ?: return null
                val count = readCount(pair.opt(1)) ?: return null
                known[id] = KnownCat(revision,count)
            }
            return MimiCatalogueBasis(version,known)
        }
    }
}

/** Page-scoped proof from the one already-established registration, not an additional login. */
internal class MimiCatalogueUpdates {
    class Read(val id: String, val base: MimiCatalogueBasis, val proof: MimiFullCatalogueAdmission.Confirmed)
    sealed interface Offer {
        data object Unavailable : Offer
        data object Duplicate : Offer
        data object Busy : Offer
        data class Revoked(val predecessor: Read?) : Offer
        data class Start(val read: Read) : Offer
    }
    private var awaiting: MimiFullCatalogueAdmission.Registration? = null
    private var binding: MimiFullCatalogueAdmission.Confirmed? = null
    private var pending: Read? = null
    private var receipt: MimiCatalogueBasis? = null

    @Synchronized fun observe(marker: MimiFullCatalogueAdmission.Registration?): Read? {
        awaiting = marker
        binding = null
        receipt = null
        return pending.also { pending = null }
    }

    @Synchronized fun confirm(marker: MimiFullCatalogueAdmission.Registration, result: JSONObject?, error: String) {
        if (awaiting !== marker) return
        awaiting = null
        binding = marker.accepted(result,error)
    }

    @Synchronized fun currentProof(currentBinding: String): MimiFullCatalogueAdmission.Confirmed? =
        binding?.takeIf { it.matches(currentBinding) }

    @Synchronized fun witnessFull(data: JSONObject?, error: String) {
        receipt = if (binding != null && error.isEmpty()) data?.let(MimiCatalogueBasis::fromSnapshot) else null
    }

    @Synchronized fun admit(id: String, currentBinding: String, base: MimiCatalogueBasis): Offer {
        val proof = binding ?: return Offer.Unavailable
        if (!proof.matches(currentBinding)) return Offer.Revoked(observe(null))
        val active = pending
        if (active != null) return if (active.id == id) Offer.Duplicate else Offer.Busy
        receipt = null
        return Offer.Start(Read(id,base,proof).also { pending = it })
    }

    @Synchronized fun owns(read: Read, currentBinding: String): Boolean =
        pending === read && read.proof.matches(currentBinding)

    data class Completion(val confirmed: Boolean)

    @Synchronized fun finish(read: Read, data: JSONObject?, error: String): Completion? {
        if (pending !== read) return null
        pending = null
        receipt = if (error.isEmpty()) data?.let(read.base::reconcileOrdinaryDelta) else null
        if (receipt == null) binding = null
        return Completion(receipt != null)
    }

    @Synchronized fun discard(read: Read) { if (pending === read) pending = null }

    @Synchronized fun takeReceipt(): MimiCatalogueBasis? = receipt.also { receipt = null }
}
