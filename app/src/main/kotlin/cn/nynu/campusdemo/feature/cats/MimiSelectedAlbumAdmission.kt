package cn.nynu.campusdemo.feature.cats

import org.json.JSONObject

/** One explicit Compose opening, one first page; leaves old pagination and rendering alone. */
internal class MimiSelectedAlbumAdmission {
    class Ticket(val id: String, val album: String, val selection: String, val cacheGeneration: Long,
                 internal val proof: MimiFullCatalogueAdmission.Confirmed, val prior: MimiAlbumCursor? = null) {
        internal var canPublishCursor = true
    }
    private data class Choice(val album: String, val selection: String)
    private data class MoreChoice(val album: String, val selection: String, val cursor: MimiAlbumCursor)
    data class Completion(val staleGeneration: Boolean, val invalidReply: Boolean, val next: MimiAlbumCursor.Result?)
    sealed interface Offer {
        data object Unavailable : Offer
        data object Duplicate : Offer
        data object Busy : Offer
        data class Start(val ticket: Ticket) : Offer
    }

    private var serial = 0L
    private var choice: Choice? = null
    private var moreChoice: MoreChoice? = null
    private val cursors = LinkedHashMap<String,MimiAlbumCursor>()
    private var awaiting: MimiFullCatalogueAdmission.Registration? = null
    private var binding: MimiFullCatalogueAdmission.Confirmed? = null
    private val active = HashMap<String, Ticket>()

    @Synchronized fun observeRegistration(marker: MimiFullCatalogueAdmission.Registration?): List<Ticket> {
        awaiting = marker
        binding = null
        cursors.clear()
        moreChoice = null
        return active.values.toList().also { active.clear() }
    }

    @Synchronized fun confirm(marker: MimiFullCatalogueAdmission.Registration, result: JSONObject?, error: String) {
        if (awaiting !== marker) return
        awaiting = null
        binding = marker.accepted(result, error)
    }

    @Synchronized fun choose(album: String): String? {
        if (!validPublicAlbumId(album) || serial >= 9_999_999_999_999_999L) return null
        return (++serial).toString().also { choice = Choice(album,it) }
    }

    @Synchronized fun leaveChoice() { choice = null }

    @Synchronized fun admit(id: String, album: String, selection: String, currentBinding: String,
                            generation: Long = 0L): Offer {
        val previous = active[album]
        if (previous != null && previous.selection == selection)
            return if (previous.id == id) Offer.Duplicate else Offer.Busy
        val announced = choice ?: return Offer.Unavailable
        if (announced.album != album || announced.selection != selection) return Offer.Unavailable
        choice = null
        val proof = binding
        if (proof?.matches(currentBinding) != true) {
            binding = null
            cursors.clear()
            return Offer.Unavailable
        }
        if (previous != null) return Offer.Busy
        invalidateCursor(album)
        return Offer.Start(Ticket(id,album,selection,generation,proof).also { active[album] = it })
    }

    @Synchronized fun offerMore(album: String, ticket: String): Boolean {
        moreChoice = null
        val cursor = cursors[album] ?: return false
        if (!validSelection(ticket) || binding == null || active.containsKey(album)) return false
        moreChoice = MoreChoice(album,ticket,cursor)
        return true
    }

    @Synchronized fun leaveMore(ticket: String? = null) {
        if (ticket == null || moreChoice?.selection == ticket) moreChoice = null
    }

    @Synchronized fun admitMore(id: String, album: String, selection: String, currentBinding: String,
                                generation: Long): Offer {
        val previous = active[album]
        if (previous?.prior != null && previous.selection == selection)
            return if (previous.id == id) Offer.Duplicate else Offer.Busy
        val selected = moreChoice ?: return Offer.Unavailable
        if (selected.album != album || selected.selection != selection) return Offer.Unavailable
        moreChoice = null
        val proof = binding
        if (proof?.matches(currentBinding) != true) {
            binding = null
            cursors.clear()
            return Offer.Unavailable
        }
        if (selected.cursor !== cursors[album] || selected.cursor.cacheGeneration != generation) {
            invalidateCursor(album)
            return Offer.Unavailable
        }
        if (previous != null) return Offer.Busy
        cursors.remove(album)
        return Offer.Start(Ticket(id,album,selection,generation,proof,selected.cursor).also { active[album] = it })
    }

    @Synchronized fun invalidateCursor(album: String) {
        cursors.remove(album)
        if (moreChoice?.album == album) moreChoice = null
        active[album]?.canPublishCursor = false
    }

    @Synchronized fun owns(ticket: Ticket): Boolean = active[ticket.album] === ticket

    @Synchronized fun ownsOnBinding(ticket: Ticket, currentBinding: String): Boolean =
        owns(ticket) && ticket.proof.matches(currentBinding)

    @Synchronized fun finish(ticket: Ticket, data: JSONObject?, error: String, generation: Long?): Completion? {
        if (!owns(ticket)) return null
        active.remove(ticket.album)
        if (generation != null && generation != ticket.cacheGeneration)
            return Completion(staleGeneration = true, invalidReply = false, next = null)
        if (error.isNotEmpty() || data?.optJSONArray("photos") == null) {
            binding = null
            cursors.clear()
            moreChoice = null
            return Completion(staleGeneration = false, invalidReply = false, next = null)
        }
        val parsed = MimiAlbumCursor.fromReply(data, ticket.prior, ticket.cacheGeneration)
        if (parsed is MimiAlbumCursor.Result.ContradictoryPage) {
            invalidateCursor(ticket.album)
            return Completion(staleGeneration = false, invalidReply = true, next = parsed)
        }
        if (ticket.canPublishCursor && generation != null && binding != null && parsed is MimiAlbumCursor.Result.More) {
            cursors[ticket.album] = parsed.cursor
            if (cursors.size > 64) cursors.remove(cursors.keys.first())
        }
        return Completion(staleGeneration = false, invalidReply = false, next = parsed)
    }

    @Synchronized fun discard(ticket: Ticket) {
        if (owns(ticket)) active.remove(ticket.album)
    }

    @Synchronized fun cancel(id: String, album: String) {
        if (active[album]?.id == id) {
            active.remove(album)
            invalidateCursor(album)
        }
    }

    @Synchronized fun clearAlbumCache() {
        choice = null
        moreChoice = null
        cursors.clear()
        active.clear()
    }

    @Synchronized fun retire() {
        clearAlbumCache()
        observeRegistration(null)
    }

    companion object {
        private val selectionFormat = Regex("[1-9][0-9]{0,15}")
        fun validSelection(value: String): Boolean = selectionFormat.matches(value)
    }
}
