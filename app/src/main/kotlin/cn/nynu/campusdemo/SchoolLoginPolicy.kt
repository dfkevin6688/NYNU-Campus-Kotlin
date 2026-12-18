package cn.nynu.campusdemo

/** Local routing and error classification only. Neither can authorize a session. */
internal object SchoolLoginPolicy {
    const val WAIT_MS = 1_500L
    private const val POSITIVE_TTL_MS = 60_000L
    private const val NEGATIVE_TTL_MS = 5_000L
    private const val SAME_NETWORK_GRACE_MS = 180_000L

    enum class Placement { CAMPUS, OFF_CAMPUS, UNKNOWN }

    enum class Route { CAMPUS, CAMPUS_UNAVAILABLE, PORTAL, UNKNOWN, WAIT }

    @JvmStatic
    fun physicalPlacement(physical: Boolean, validated: Boolean, campusAddress: Boolean, campusDns: Boolean): Placement {
        if (!physical) return Placement.UNKNOWN
        if (campusAddress || (validated && campusDns)) return Placement.CAMPUS
        return if (validated) Placement.OFF_CAMPUS else Placement.UNKNOWN
    }

    class NetworkHint(
        @JvmField val defaultHandle: Long,
        @JvmField val physicalHandle: Long,
        @JvmField val placement: Placement,
    ) {
        fun overlaps(other: NetworkHint): Boolean =
            defaultHandle != 0L && defaultHandle == other.defaultHandle && physicalHandle != 0L &&
                physicalHandle == other.physicalHandle && placement == other.placement

        fun canProbe(): Boolean = placement == Placement.CAMPUS && defaultHandle != 0L && physicalHandle != 0L
    }

    class Probe(
        private val network: NetworkHint,
        private val capturedAt: Long,
        internal val reachable: Boolean,
    ) {
        fun freshFor(current: NetworkHint, now: Long): Boolean =
            usableFor(current, now, if (reachable) POSITIVE_TTL_MS else NEGATIVE_TTL_MS)

        internal fun usableFor(current: NetworkHint, now: Long, ttl: Long): Boolean =
            network.overlaps(current) && now >= capturedAt && now - capturedAt < ttl
    }

    @JvmStatic
    fun initialRoute(current: NetworkHint, probe: Probe?, now: Long, waitExpired: Boolean): Route {
        if (current.placement == Placement.OFF_CAMPUS) return Route.PORTAL
        if (!current.canProbe()) return Route.UNKNOWN
        if (probe != null && probe.freshFor(current, now)) {
            return if (probe.reachable) Route.CAMPUS else Route.CAMPUS_UNAVAILABLE
        }
        if (!waitExpired) return Route.WAIT
        return if (probe != null && probe.reachable && probe.usableFor(current, now, SAME_NETWORK_GRACE_MS)) {
            Route.CAMPUS
        } else {
            Route.CAMPUS_UNAVAILABLE
        }
    }

    @JvmStatic
    fun probeAccepted(status: Int): Boolean = status in 200..399

    @JvmStatic
    fun mayRetryEntry(method: String?, fixedEntry: Boolean, preAuth: Boolean, notYetTried: Boolean): Boolean =
        method == "GET" && fixedEntry && preAuth && notYetTried

    /** Renew only on a confirmed auth flow, once, before consuming a saved credential. */
    fun mayRenewSavedSession(
        savedAvailable: Boolean, retried: Boolean, loadedSaved: Boolean, submitted: Boolean,
    ): Boolean = savedAvailable && !retried && !loadedSaved && !submitted

    @JvmStatic
    fun mayReadCampusNotice(exactPortal: Boolean, preAuth: Boolean, alreadyChecked: Boolean): Boolean =
        exactPortal && preAuth && !alreadyChecked

    @JvmStatic
    fun sameSubmissionGeneration(submittedFrom: Int, current: Int): Boolean =
        current == submittedFrom || current.toLong() == submittedFrom.toLong() + 1L

    /** Only classify a failure within the captured, same-route main document after triggering submission. */
    @JvmStatic
    fun casSubmissionDenied(
        status: Int,
        mainFrame: Boolean,
        method: String?,
        sameTrustedDocument: Boolean,
        submittedFrom: Int,
        current: Int,
    ): Boolean = status == 401 && mainFrame && method == "POST" && sameTrustedDocument &&
        sameSubmissionGeneration(submittedFrom, current)
}
