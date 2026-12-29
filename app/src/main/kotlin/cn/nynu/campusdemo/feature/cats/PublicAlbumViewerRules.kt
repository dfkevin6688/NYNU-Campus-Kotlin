package cn.nynu.campusdemo.feature.cats

/** Outcome of a viewer like gesture before any coroutine is launched. */
internal class ViewerLikeDecision(val animateBurst: Boolean, val startRequest: Boolean)

/**
 * Pure preconditions for a like gesture in [PublicAlbumViewer]:
 *  - no confirmed `before` state, no native action host, a non-current selection or an uncertain
 *    (previously unconfirmed) like is ignored entirely;
 *  - a confirmation burst still plays for a desired like even when the server write is skipped
 *    (already liked or another write is in flight), mirroring the existing animation rule;
 *  - `startRequest` is only true when the desired state differs and no write is busy.
 */
internal fun decideViewerLike(
    before: Boolean?,
    desired: Boolean,
    hasNativeActions: Boolean,
    currentSelection: Boolean,
    uncertain: Boolean,
    busy: Boolean,
): ViewerLikeDecision? {
    if (before == null || !hasNativeActions || !currentSelection || uncertain) return null
    return ViewerLikeDecision(
        animateBurst = desired,
        startRequest = before != desired && !busy,
    )
}

/** User-facing viewer issue strings shared by the original-image and like paths. */
internal object ViewerIssues {
    const val ORIGINAL_UNAVAILABLE = "暂时无法查看原图"
    const val LIKE_UNCONFIRMED = "未能确认点赞结果，请刷新相册后再试"
}
