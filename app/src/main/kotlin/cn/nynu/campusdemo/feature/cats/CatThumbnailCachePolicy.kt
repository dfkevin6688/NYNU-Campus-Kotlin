package cn.nynu.campusdemo.feature.cats

/**
 * Capacity policy for the public 咪咪 thumbnail disk cache (`filesDir/cat-cache`).
 * All bounds live here so a future release can tune them without touching download logic.
 */
internal data class CatCacheLimits(
    val maxBytes: Long = 100L * 1024 * 1024,
    val targetBytes: Long = 80L * 1024 * 1024,
    val maxFiles: Int = 4000,
    val targetFiles: Int = 3200,
) {
    init {
        require(maxBytes > 0 && targetBytes in 1..maxBytes) { "invalid byte limits" }
        require(maxFiles > 0 && targetFiles in 1..maxFiles) { "invalid file limits" }
    }

    /** 80% of the count limit, mirroring the 100 MB -> 80 MB byte policy. */
    val evictTargetFiles: Int get() = minOf(targetFiles, maxFiles * 4 / 5)
}

internal object CatCachePruner {
    /** One cache entry as observed during a background scan. `name` is a bare file name. */
    data class Entry(
        val name: String,
        val size: Long,
        val lastModified: Long,
        val valid: Boolean,
        val inUse: Boolean = false,
    )

    /**
     * Pure eviction plan. Corrupt/zero-byte entries go first, then least-recently-used entries
     * until both the byte target and the file-count target are satisfied. In-use entries are
     * never selected but still occupy disk, so they are counted towards both limits; none of
     * the caller's unknown files are ever part of the plan.
     */
    fun plan(entries: List<Entry>, limits: CatCacheLimits): List<String> {
        val live = entries.filter { it.valid && it.size > 0 }
        val candidates = live.filter { !it.inUse }
        var totalBytes = live.sumOf { it.size }
        var totalFiles = live.size
        val delete = ArrayList<String>()
        for (entry in entries) {
            if (entry.inUse || (entry.valid && entry.size > 0)) continue
            delete.add(entry.name)
        }
        if (totalBytes <= limits.maxBytes && totalFiles <= limits.maxFiles) return delete
        // Oldest access first; name breaks ties so plans are deterministic in tests.
        val ordered = candidates.sortedWith(compareBy<Entry> { it.lastModified }.thenBy { it.name })
        for (entry in ordered) {
            if (totalBytes <= limits.targetBytes && totalFiles <= limits.evictTargetFiles) break
            delete.add(entry.name)
            totalBytes -= entry.size
            totalFiles -= 1
        }
        return delete
    }
}
