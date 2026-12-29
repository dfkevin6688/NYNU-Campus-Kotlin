package cn.nynu.campusdemo.feature.home

internal const val campusQuickServicesKey = "campusQuickServices.v1"
internal const val campusQuickServiceCount = 4

/** Keep only current route ids, in the user's order, with missing slots filled deterministically. */
internal fun campusQuickIds(raw: String?, available: Set<String>, defaults: List<String>): List<String> {
    val saved = raw?.takeIf { it.length <= 256 }?.split(',')?.map(String::trim).orEmpty()
    return (saved + defaults + available.sorted()).asSequence()
        .filter { it in available }
        .distinct()
        .take(campusQuickServiceCount)
        .toList()
}
