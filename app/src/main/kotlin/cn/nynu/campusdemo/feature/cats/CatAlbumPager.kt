package cn.nynu.campusdemo.feature.cats
import cn.nynu.campusdemo.show

/**
 * Single Compose paging entry for grid and viewer. The established authorized reader owns
 * cursors and the only persistent gallery cache. This holds one visible snapshot and one ticket.
 */
internal class CatAlbumPager<Source : Any>(private val publish: (PublicAlbum?) -> Unit) {
    data class Ticket(val album: String, val sequence: Long, val visit: String)

    private var source: Source? = null
    private var revision = 0L
    private var snapshot: PublicAlbum? = null
    private var pending: Ticket? = null
    private var claimed = false
    private var serial = 0L

    @Synchronized fun present(source: Source, revision: Long, album: PublicAlbum?, settled: Long?) {
        val changed = this.source !== source || this.revision != revision ||
            snapshot?.id != album?.id || snapshot?.visit != album?.visit
        if (changed || pending?.sequence == settled) dropTicket()
        this.source = source
        this.revision = revision
        snapshot = album
        show()
    }

    @Synchronized fun request(source: Source, revision: Long, album: String, afterPhoto: String?): Ticket? {
        val live = snapshot ?: return null
        val visit = live.visit ?: return null
        if (this.source !== source || this.revision != revision || album != live.id ||
            pending != null || !live.canRequestPage(afterPhoto)) return null
        return Ticket(live.id, ++serial, visit).also {
            pending = it
            show()
        }
    }

    // Called from the bridge thread, before either the native or existing fallback dispatch.
    @Synchronized fun claim(source: Source, revision: Long, album: String, sequence: Long, visit: String): Boolean {
        val ticket = pending ?: return false
        if (claimed || this.source !== source || this.revision != revision ||
            ticket.album != album || ticket.sequence != sequence || ticket.visit != visit) return false
        claimed = true
        return true
    }

    @Synchronized fun claimedFor(source: Source, revision: Long, album: String, sequence: Long): Ticket? =
        pending?.takeIf {
            claimed && this.source === source && this.revision == revision &&
                it.album == album && it.sequence == sequence
        }

    @Synchronized fun ownsClaim(source: Source, revision: Long, ticket: Ticket): Boolean =
        claimed && this.source === source && this.revision == revision && pending === ticket

    @Synchronized fun finish(ticket: Ticket) {
        if (pending != ticket) return
        dropTicket()
        show()
    }

    @Synchronized fun clear() {
        source = null
        snapshot = null
        dropTicket()
        show()
    }

    private fun dropTicket() {
        pending = null
        claimed = false
    }

    private fun show() {
        val value = snapshot
        publish(if (value != null && pending != null && !value.info.busy)
            value.copy(info = value.info.copy(busy = true)) else value)
    }
}
