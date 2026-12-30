package cn.nynu.campusdemo.common

import java.net.URI

internal fun campusServiceBase(base: String): String? {
    val origin = runCatching { URI(base.trim()) }.getOrNull() ?: return null
    if (origin.scheme != "https" || origin.host == null || origin.userInfo != null ||
        origin.fragment != null || origin.query != null || !Regex("(/[A-Za-z0-9_-]+)?/?").matches(origin.rawPath)) return null
    return origin.toString().trimEnd('/')
}
