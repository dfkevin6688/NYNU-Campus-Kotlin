package cn.nynu.campusdemo.feature.cats

/** Public district identifiers used by the temporary client-side GPS suggestion. */
internal enum class MimiSightingsArea(val wire: String, val label: String) {
    East("east", "东区"),
    Central("central", "中区"),
    West("west", "西区");

    companion object {
        fun parse(value: Any?): MimiSightingsArea? = entries.firstOrNull { it.wire == value }
    }
}

private data class MimiWgsPoint(val longitude: Double, val latitude: Double)
private data class MimiDistrictPolygon(val area: MimiSightingsArea, val vertices: List<MimiWgsPoint>)

/**
 * Temporary WGS84 thirds of the public GIS campus polygon. The project data generator labels
 * districts using these two manually selected longitude cuts, not surveyed district boundaries.
 */
private object MimiTemporaryDistricts {
    const val MAX_ACCURACY_METERS = 50.0
    const val EXTRA_CLEARANCE_METERS = 30.0

    private val polygons = listOf(
        MimiDistrictPolygon(MimiSightingsArea.West, listOf(
            MimiWgsPoint(112.4698016, 32.9796655),
            MimiWgsPoint(112.4790000, 32.9821551),
            MimiWgsPoint(112.4790000, 32.9631589),
            MimiWgsPoint(112.4750187, 32.9618631),
        )),
        MimiDistrictPolygon(MimiSightingsArea.Central, listOf(
            MimiWgsPoint(112.4790000, 32.9821551),
            MimiWgsPoint(112.4867500, 32.9842527),
            MimiWgsPoint(112.4867500, 32.9656814),
            MimiWgsPoint(112.4790000, 32.9631589),
        )),
        MimiDistrictPolygon(MimiSightingsArea.East, listOf(
            MimiWgsPoint(112.4867500, 32.9842527),
            MimiWgsPoint(112.4936007, 32.9861069),
            MimiWgsPoint(112.4954179, 32.9685026),
            MimiWgsPoint(112.4867500, 32.9656814),
        )),
    )

    fun classify(latitude: Double?, longitude: Double?, accuracyM: Double?): MimiSightingsArea? {
        if (latitude == null || longitude == null || accuracyM == null ||
            !latitude.isFinite() || latitude !in -90.0..90.0 ||
            !longitude.isFinite() || longitude !in -180.0..180.0 ||
            !accuracyM.isFinite() || accuracyM !in 1.0..MAX_ACCURACY_METERS
        ) return null

        val point = MimiWgsPoint(longitude, latitude)
        val district = polygons.firstOrNull { pointInPolygon(point, it.vertices) } ?: return null
        val boundaryDistance = nearestBoundaryMeters(point, district.vertices)
        val requiredClearance = accuracyM + EXTRA_CLEARANCE_METERS
        return district.area.takeIf { boundaryDistance > requiredClearance }
    }

    private fun pointInPolygon(point: MimiWgsPoint, polygon: List<MimiWgsPoint>): Boolean {
        var inside = false
        var previous = polygon.last()
        for (current in polygon) {
            if ((current.latitude > point.latitude) != (previous.latitude > point.latitude)) {
                val crossingLongitude = (previous.longitude - current.longitude) *
                    (point.latitude - current.latitude) / (previous.latitude - current.latitude) + current.longitude
                if (point.longitude < crossingLongitude) inside = !inside
            }
            previous = current
        }
        return inside
    }

    private fun nearestBoundaryMeters(point: MimiWgsPoint, polygon: List<MimiWgsPoint>): Double {
        val latitudeScale = 110_540.0
        val longitudeScale = 111_320.0 * kotlin.math.cos(Math.toRadians(point.latitude))
        var minimum = Double.POSITIVE_INFINITY
        var previous = polygon.last()
        for (current in polygon) {
            val ax = (previous.longitude - point.longitude) * longitudeScale
            val ay = (previous.latitude - point.latitude) * latitudeScale
            val bx = (current.longitude - point.longitude) * longitudeScale
            val by = (current.latitude - point.latitude) * latitudeScale
            val dx = bx - ax
            val dy = by - ay
            val lengthSquared = dx * dx + dy * dy
            val t = if (lengthSquared == 0.0) 0.0 else
                ((-ax * dx - ay * dy) / lengthSquared).coerceIn(0.0, 1.0)
            minimum = minOf(minimum, kotlin.math.hypot(ax + t * dx, ay + t * dy))
            previous = current
        }
        return minimum
    }
}

/** Null means the user needs to choose an area manually. GPS remains on-device. */
internal fun mimiSuggestedArea(latitude: Double?, longitude: Double?, accuracyM: Double?): MimiSightingsArea? =
    MimiTemporaryDistricts.classify(latitude, longitude, accuracyM)
