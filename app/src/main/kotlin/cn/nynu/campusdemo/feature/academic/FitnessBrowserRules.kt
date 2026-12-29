package cn.nynu.campusdemo.feature.academic

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

internal object FitnessBrowserRules {
    const val SPORTS = "nysyty.nynu.edu.cn"
    const val SCHOOL = "authserver.nynu.edu.cn"
    private const val ROOT = "/bdlp_h5_fitness_test"
    private const val ENTRY_PATH = "$ROOT/public/index.php/index/login/nynulogin"
    const val ENTRY = "https://$SPORTS$ENTRY_PATH"
    const val SCORE_PATH = "$ROOT/public/index.php/index/Report/getStudentScore"

    private fun https(url: String): URI? {
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return null
        }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val authority = uri.rawAuthority?.lowercase(Locale.ROOT)
        return uri.takeIf {
            it.scheme.equals("https", ignoreCase = true) &&
                (authority == host || authority == "$host:443")
        }
    }

    private fun URI.isHost(host: String) = this.host.equals(host, ignoreCase = true)

    fun allowed(url: String): Boolean {
        val uri = https(url) ?: return false
        return uri.isHost(SCHOOL) || uri.isHost(SPORTS)
    }

    fun login(url: String): Boolean = https(url)?.isHost(SCHOOL) == true

    fun entry(url: String): Boolean {
        val uri = https(url) ?: return false
        return uri.isHost(SPORTS) && uri.rawPath == ENTRY_PATH
    }

    fun ready(url: String): Boolean {
        val uri = https(url) ?: return false
        return uri.isHost(SPORTS) &&
            (uri.rawPath == "$ROOT/view/main/newIndex.html" || uri.rawPath == "$ROOT/public/view/main/newIndex.html")
    }
}
