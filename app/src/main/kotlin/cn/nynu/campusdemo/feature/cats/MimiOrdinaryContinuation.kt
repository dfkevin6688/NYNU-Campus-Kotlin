package cn.nynu.campusdemo.feature.cats

/**
 * Correlates one ordinary original dispatch after a real native pager claim declined typed admission.
 * The opaque values are the original packet's observed predecessor, never a native cursor permit.
 */
internal class MimiOrdinaryContinuation {
    data class Wire(val album: String, val before: String, val revision: String)
    data class Observation(
        val ticket: CatAlbumPager.Ticket, val predecessor: Wire, val cacheGeneration: Long,
    )
    private data class Pending(val id: String, val ticket: CatAlbumPager.Ticket, val cache: Long)
    private var latest = 0L
    private var pending: Pending? = null

    @Synchronized fun offer(id: String, ticket: CatAlbumPager.Ticket, observedCache: Long) {
        if (ticket.sequence <= latest) return
        latest = ticket.sequence
        pending = Pending(id,ticket,observedCache)
    }

    @Synchronized fun take(
        id: String, wire: Wire?, observedCache: Long?, stillClaimed: (CatAlbumPager.Ticket) -> Boolean,
    ): Observation? {
        val candidate = pending ?: return null
        if (id != candidate.id) return null
        pending = null
        if (wire == null || wire.album != candidate.ticket.album || observedCache != candidate.cache ||
            !stillClaimed(candidate.ticket)) return null
        return Observation(candidate.ticket,wire,candidate.cache)
    }

    @Synchronized fun retire(sequence: Long? = null) {
        if (sequence == null || pending?.ticket?.sequence == sequence) pending = null
    }
}
