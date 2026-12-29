package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

/** Proof taken from an existing first-party call. No request or persistent write lives here. */
internal class MimiPassiveCatalogue {
    sealed interface Kind {
        data object Full : Kind
        data class Delta(val base: MimiCatalogueBasis) : Kind
    }

    class Ticket(val lease: String, val proof: MimiFullCatalogueAdmission.Confirmed, val kind: Kind)
    private var pending: Ticket? = null
    private var ready: Pair<Ticket,MimiCatalogueBasis>? = null

    @Synchronized fun begin(lease: String, proof: MimiFullCatalogueAdmission.Confirmed, kind: Kind): Ticket {
        ready = null
        return Ticket(lease,proof,kind).also { pending = it }
    }

    @Synchronized fun retire() { pending = null; ready = null }

    @Synchronized fun finish(ticket: Ticket, current: Boolean, reply: JSONObject?, error: String) {
        if (pending !== ticket) return
        pending = null
        if (!current || error.isNotEmpty() || reply == null) return
        val confirmed = when (val kind = ticket.kind) {
            Kind.Full -> if (reply.opt("reset") != true && reply.optJSONArray("removed")?.length() == 0)
                MimiCatalogueBasis.fromSnapshot(reply) else null
            is Kind.Delta -> kind.base.reconcileOrdinaryDelta(reply)?.takeIf { resulting ->
                // A server equal-version response skips checking 'known' entirely. Even on a
                // newer version, unreturned surviving rows must not attest an imported baseline.
                resulting.version != kind.base.version &&
                    reply.optJSONArray("cats")?.length() == resulting.known.size
            }
        }
        // Published rows always contain the server-computed revision, never archive placeholders.
        if (confirmed != null && confirmed.known.values.none { it.revision.isEmpty() })
            ready = ticket to confirmed
    }

    @Synchronized fun take(lease: String, proof: MimiFullCatalogueAdmission.Confirmed?): MimiCatalogueBasis? {
        val (ticket, basis) = ready ?: return null
        ready = null
        return basis.takeIf { ticket.lease == lease && ticket.proof === proof }
    }
}
