package cn.nynu.campusdemo.feature.cats

import java.net.URI
import org.json.JSONArray

/** Only the configured unauthenticated public media origin and the existing thumbnail layout. */
class CatThumbnailPolicy(base: String) {
    private val origin = runCatching { URI(base.trimEnd('/') + "/media/") }.getOrNull()?.takeIf {
        it.scheme == "https" && it.host != null && it.rawUserInfo == null &&
            it.rawQuery == null && it.rawFragment == null
    }
    private val allowed = Regex("""(?:view|covers)/[\w.-]+\.webp""")

    fun urls(json: String): List<String> {
        if (json.length > 512_000 || origin == null) return emptyList()
        val rows = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val keys = LinkedHashSet<String>()
        for (i in 0 until minOf(rows.length(), 400)) {
            val value = rows.opt(i) as? String ?: continue
            if (value.length > 1024) continue
            val uri = runCatching { URI(value) }.getOrNull() ?: continue
            val path = uri.rawPath.orEmpty()
            if (uri.scheme != origin.scheme || uri.rawAuthority != origin.rawAuthority ||
                uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
                !path.startsWith(origin.rawPath) || !allowed.matches(path.removePrefix(origin.rawPath))) continue
            keys.add(value)
        }
        return keys.toList()
    }
}
