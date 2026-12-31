package cn.nynu.campusdemo.feature.hot

/** 最新榜单请求（没有 snapshot 参数）：需要绕开代理旧响应重新验证。 */
internal fun isHotLatestPath(path: String): Boolean =
    path.substringBefore('?').trimEnd('/') == "/v1/hot/topics" && !path.contains("snapshot=")

/**
 * 最新榜单请求附加 `Cache-Control: no-cache` / `Pragma: no-cache`，要求共享缓存重新验证；
 * 历史快照（带 snapshot 参数）、历史目录和下架名单保持原有可缓存策略。
 */
internal fun hotRequestHeaders(base: Map<String, String?>, path: String): Map<String, String?> {
    if (!isHotLatestPath(path)) return base
    val headers = LinkedHashMap<String, String?>()
    base.forEach { (key, value) -> headers[key] = value }
    headers["Cache-Control"] = "no-cache"
    headers["Pragma"] = "no-cache"
    return headers
}
