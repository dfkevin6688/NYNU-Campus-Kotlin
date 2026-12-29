package cn.nynu.campusdemo.common

import java.net.URI

internal data class AnonymousReadPlan(val method: String, val url: String, val headers: Map<String, String>)

internal fun planAnonymousRead(
    origin: String, path: String, jsonBody: Boolean,
    group: String, readRoutes: Map<String, String>, userAgent: String
): AnonymousReadPlan {
    require(!containsCrLf(origin) && !containsCrLf(path) && !containsCrLf(group) && !containsCrLf(userAgent))
    require(group.length <= 256)

    val originUri = runCatching { URI(origin) }.getOrNull() ?: throw IllegalArgumentException("catalogue origin")
    require(originUri.scheme.equals("https", ignoreCase = true) && originUri.host != null)
    require(originUri.rawUserInfo == null && originUri.rawQuery == null && originUri.rawFragment == null)
    require(originUri.rawPath.isNullOrEmpty() || originUri.rawPath == "/")
    val authority = requireNotNull(originUri.rawAuthority)
    val normalizedOrigin = "https://$authority"

    val method = readRoutes[path] ?: throw IllegalArgumentException("catalogue route not configured")
    require(path.matches(Regex("/[A-Za-z0-9_/]+")) && !path.startsWith("//"))
    require((method == "GET" && !jsonBody) || (method == "POST" && jsonBody))
    val headers = linkedMapOf(
        "Accept" to "application/json, text/plain, */*",
        "User-Agent" to userAgent,
        "Origin" to normalizedOrigin,
        "Referer" to "$normalizedOrigin/"
    )
    if (group.isNotEmpty()) headers["groupcode"] = group
    return AnonymousReadPlan(method, normalizedOrigin + path, headers)
}

private fun containsCrLf(value: String) = value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0
