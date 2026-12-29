package cn.nynu.campusdemo.feature.cats

/**
 * Completion only for an already dispatched ordinary first-page-shaped read.
 * It introduces no request, page admission, album selection or continuation authority.
 */
internal class MimiOrdinaryGalleryCompletion<Page : Any>(
    private val origin: MimiFirstGalleryReply<Page>,
    private val album: String,
    private val observedAtDispatch: Long?,
) {
    sealed interface Delivery {
        data object Ignore : Delivery
        data object Forward : Delivery
        data object RetiredCache : Delivery
        data class Observed(val album: String, val cacheGeneration: Long) : Delivery
    }

    private var finished = false

    fun owns(current: Page?, exitRevision: Long, allowed: Boolean): Boolean =
        origin.owns(current, exitRevision, allowed)

    @Synchronized fun finish(
        current: Page?, exitRevision: Long, allowed: Boolean, observedNow: Long?, validAlbumReply: Boolean,
        observationStillCurrent: Boolean = true,
    ): Delivery {
        if (finished) return Delivery.Ignore
        finished = true
        if (!owns(current, exitRevision, allowed)) return Delivery.Ignore
        // Don't hide existing transport errors, upgrade signals or malformed responses.
        // An observation learned after dispatch cannot attest this request.
        if (!validAlbumReply || observedAtDispatch == null) return Delivery.Forward
        if (observedAtDispatch != observedNow) return Delivery.RetiredCache
        return if (observationStillCurrent) Delivery.Observed(album, observedAtDispatch) else Delivery.Forward
    }
}
