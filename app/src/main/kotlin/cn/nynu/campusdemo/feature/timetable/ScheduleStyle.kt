package cn.nynu.campusdemo.feature.timetable

internal data class ScheduleStyle(
    val percent: Int = DEFAULT_PERCENT,
    val radius: Int = DEFAULT_RADIUS
) {
    fun normalized(): ScheduleStyle = ScheduleStyle(
        percent = percent.coerceIn(MIN_PERCENT, MAX_PERCENT),
        radius = radius.coerceIn(MIN_RADIUS, MAX_RADIUS)
    )

    fun encode(): String {
        val normalized = normalized()
        return "${normalized.percent},${normalized.radius}"
    }

    fun scaled(base: Int): Float {
        return base.toFloat() * percent.coerceIn(MIN_PERCENT, MAX_PERCENT) / 100f
    }

    companion object {
        private const val DEFAULT_PERCENT = 100
        private const val DEFAULT_RADIUS = 14
        private const val MIN_PERCENT = 80
        private const val MAX_PERCENT = 125
        private const val MIN_RADIUS = 0
        const val MAX_RADIUS = 40

        fun decode(raw: String?): ScheduleStyle {
            if (raw.isNullOrBlank()) return ScheduleStyle()

            val parts = raw.split(',')
            if (parts.size != 2) return ScheduleStyle()

            val percent = parts[0].trim().toIntOrNull() ?: return ScheduleStyle()
            val radius = parts[1].trim().toIntOrNull() ?: return ScheduleStyle()

            return ScheduleStyle(percent, radius).normalized()
        }
    }
}
