package cn.nynu.campusdemo.feature.cats

/** Bounded most-recently-opened preview cache (max 12 albums) owned by [MimiNativeSession]. */
internal class MimiPreviewCache(private val capacity: Int = 12) {
    private val entries = LinkedHashMap<String, MimiDirectAlbum>()

    /** Moves the album preview to the most-recent position and returns it, or `null` if absent. */
    fun take(id: String): MimiDirectAlbum? {
        val preview = entries.remove(id) ?: return null
        entries[id] = preview
        return preview
    }

    /** Stores a preview; the oldest insertion is evicted when the capacity is exceeded. */
    fun put(id: String, preview: MimiDirectAlbum) {
        entries[id] = preview
        if (entries.size > capacity) entries.remove(entries.keys.first())
    }

    fun clear() = entries.clear()
    val size: Int get() = entries.size
}

/** Pure token rules for native rendered controls (visit-scoped suffix). */
internal object MimiActionTokens {
    const val FOLLOW_PREFIX = "cat-local-follow-native-"

    /**
     * Strips the `|<visit>` suffix from a native/follow action. Non-native actions pass through
     * unchanged (they are page-level entries such as ranking/review/mine/more and do not belong
     * to a detail visit); a scoped action without a current visit or with a mismatched visit
     * returns `null` (stale click).
     */
    fun resolve(rendered: String, visit: String?): String? {
        if (!rendered.startsWith("native-") && !rendered.startsWith(FOLLOW_PREFIX)) return rendered
        val current = visit ?: return null
        if (!rendered.endsWith("|$current")) return null
        return rendered.removeSuffix("|$current")
    }

    fun followAction(followed: Boolean): String = "$FOLLOW_PREFIX$followed"
}

/** Follow toggle rules shared by the native session projection and click handler. */
internal object MimiFollowRules {
    /** Only the action generated for the currently visible follow state is accepted. */
    fun accepts(action: String, before: Boolean): Boolean = action == MimiActionTokens.followAction(before)

    fun feedback(before: Boolean, saved: Boolean): String = when {
        !saved -> "没能保存关注，请重试"
        before -> "已取消关注"
        else -> "已加入我的关注"
    }
}
