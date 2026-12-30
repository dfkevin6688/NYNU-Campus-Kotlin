package cn.nynu.campusdemo

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Arrays
import java.util.Locale
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject
import cn.nynu.campusdemo.core.request.CallScope
import cn.nynu.campusdemo.core.network.ClientHeaders
import cn.nynu.campusdemo.core.network.Http
import cn.nynu.campusdemo.feature.cats.MimiNativeHttp
import cn.nynu.campusdemo.feature.cats.MimiNativeOperation
import cn.nynu.campusdemo.feature.cats.MimiNativeProtocol
import cn.nynu.campusdemo.feature.cats.MimiNativeReply
import cn.nynu.campusdemo.core.network.RequestFailures
import androidx.core.net.toUri

/** Existing app-service transport; does not own consent, publication, or Android install policy. */
@Suppress("DEPRECATION")
internal class CampusNetwork(private val host: Activity, private val reply: Reply) {
    fun interface Reply {
        fun deliver(id: String, data: JSONObject?, error: String?)
    }

    private class UpgradeRequired : Exception()

    private val origin = CampusNetworkContract.origin(host.getString(R.string.campus_service_origin))
    private val pool = Executors.newFixedThreadPool(2)
    private val statsLock = Any()
    @Volatile private var statsGeneration = 0
    private var statsConnection: HttpsURLConnection? = null
    @Volatile private var closed = false
    @Volatile private var latest: JSONObject? = null
    @Volatile private var installing = false

    fun configured() = origin != null

    @Throws(PackageManager.NameNotFoundException::class)
    private fun installed(flags: Int): PackageInfo =
        host.packageManager.getPackageInfo(host.packageName, flags)

    fun version(): String? = try { installed(0).versionName }
    catch (_: PackageManager.NameNotFoundException) { "" }

    fun versionCode(info: PackageInfo) = info.versionCode

    fun cancelStats() = synchronized(statsLock) {
        statsGeneration++
        statsConnection?.disconnect()
        statsConnection = null
    }

    fun request(id: String, operation: String, body: String) {
        request(id, operation, body, null)
    }

    /** A passive witness of the existing reply. It neither authorizes nor changes dispatch or delivery. */
    fun request(id: String, operation: String, body: String,
                witness: java.util.function.BiConsumer<JSONObject?, String>?) {
        enqueue(id, operation, body, { true }) { data, error ->
            reply.deliver(id, data, error)
            // The caller decides which already-approved actions are witnessed; this never alters the reply.
            if (witness != null) runCatching { witness.accept(data, error) }
        }
    }

    /** The existing minimum-version check for the electricity directory fallback. */
    fun powerFallbackVersion(id: String, active: () -> Boolean,
                             complete: (JSONObject?, String) -> Unit): Boolean =
        configured() && enqueue(id, "update", "{}", active, complete = complete)

    /** Observe the already requested ordinary registration; never starts an extra registration. */
    fun registrationWithObserver(id: String, body: String, observer: java.util.function.BiConsumer<JSONObject?, String>) {
        enqueue(id, "device", body, { true }) { data, error ->
            runCatching { observer.accept(data, error) }
            reply.deliver(id, data, error)
        }
    }

    fun mimiFullCatalogue(id: String, binding: String, active: () -> Boolean,
                         complete: (JSONObject?, String) -> Unit): Boolean {
        if (binding.isEmpty() || !active()) return false
        val body = JSONObject().put("token", binding).toString()
        val approved = CampusNetworkContract.route("catCatalog", body)
        if (approved.path != CampusNetworkContract.FULL_CAT_CATALOGUE || approved.post == null) return false
        return enqueue(id, "catCatalog", body, active, complete = complete)
    }

    fun mimiExplicitFirstGallery(id: String, album: String, binding: String, active: () -> Boolean,
                                 complete: (JSONObject?, String) -> Unit): Boolean {
        if (binding.isEmpty() || !active()) return false
        val body = JSONObject().put("token", binding).put("cat_id", album).put("limit", 6).toString()
        return mimiFirstGalleryForPage(id, body, active, complete)
    }

    fun mimiExplicitContinuation(id: String, album: String, binding: String, before: String, revision: String,
                                 active: () -> Boolean, complete: (JSONObject?, String) -> Unit): Boolean {
        if (binding.isEmpty() || before.isEmpty() || revision.isEmpty() || !active()) return false
        val body = JSONObject().put("token", binding).put("cat_id", album).put("limit", 12)
            .put("before", before).put("revision", revision).toString()
        return mimiFirstGalleryForPage(id, body, active, complete)
    }

    /** Use the already-approved gallery route and packet, but never publish to a different WebView. */
    fun mimiFirstGalleryForPage(id: String, body: String, active: () -> Boolean,
                                complete: (JSONObject?, String) -> Unit): Boolean {
        if (!active()) return false
        val approved = CampusNetworkContract.route("catGallery", body)
        if (approved.path != CampusNetworkContract.CAT_GALLERY || approved.post == null) return false
        return enqueue(id, "catGallery", body, active, complete = complete)
    }

    fun mimiCatalogueChanges(id: String, binding: String, version: Any, known: JSONObject, active: () -> Boolean,
                             currentBase: () -> Boolean, complete: (JSONObject?, String) -> Unit): Boolean {
        if (binding.isEmpty() || !active() || !currentBase()) return false
        val body = JSONObject().put("token", binding).put("version", version).put("known", known).toString()
        val target = CampusNetworkContract.route("catUpdates", body)
        if (target.path != CampusNetworkContract.CAT_UPDATES || target.post == null) return false
        return enqueue(id, "catUpdates", body, active, currentBase, complete)
    }

    /** Same existing read, posted once; scope-aware observed results only in the native page. */
    fun observedMimiCatalogue(id: String, operation: String, body: String, active: () -> Boolean,
                              complete: (JSONObject?, String) -> Unit): Boolean {
        val path = when(operation) {
            "catCatalog" -> CampusNetworkContract.FULL_CAT_CATALOGUE
            "catUpdates" -> CampusNetworkContract.CAT_UPDATES
            else -> return false
        }
        if (!active()) return false
        val target = CampusNetworkContract.route(operation, body)
        if (target.path != path || target.post == null) return false
        return enqueue(id,operation,body,active,complete = complete)
    }

    /**
     * Direct Kotlin dispatch. Never delivers into the WebView bridge and never inherits WebView
     * cookies; the active closure must describe the currently authorized native page/action.
     */
    fun mimiNative(
        operation: MimiNativeOperation,
        binding: String,
        payload: JSONObject = JSONObject(),
        active: () -> Boolean,
        complete: (MimiNativeReply) -> Unit,
        calls: CallScope? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Boolean {
        val base = origin ?: return false
        fun current() = !closed && active() && calls?.isCancelled() != true
        if (!current()) return false
        val staged = CampusNetworkContract.origin(host.getString(R.string.mimi_staging_origin))
        val protocol = if (staged == base) MimiNativeProtocol.StagedV2 else MimiNativeProtocol.LegacyV1
        return try {
            pool.execute {
                // JSON serialization (including large Base64 images) must never run on the caller/UI thread.
                val request = MimiNativeHttp.prepare(operation, binding, payload, protocol, extraHeaders)
                if (request == null) {
                    if (current()) complete(MimiNativeReply.Failure("invalid_request", "请求参数无效"))
                    return@execute
                }
                val clientPackage = host.packageName
                val result = MimiNativeHttp.exchange(request, ::current, calls) { path, accept ->
                    val target = base.resolve(base.path.removeSuffix("/") + path)
                    Http.openPlain("POST", target.toString(), 8_000, 20_000,
                        ClientHeaders.headers(clientPackage, versionCode(installed(0)), mapOf("Accept" to accept)))
                }
                if (result != null && current()) complete(result)
            }
            true
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            false
        }
    }

    private fun enqueue(id: String, operation: String, body: String, active: () -> Boolean,
                        beforeDispatch: (() -> Boolean)? = null,
                        complete: (JSONObject?, String) -> Unit): Boolean {
        if (closed || !CampusNetworkContract.requestId(id) || body.length > 4 * 1024 * 1024) return false
        val generation = statsGeneration
        try {
            pool.execute {
                if (!active()) return@execute
                try {
                    if (beforeDispatch?.invoke() == false) {
                        if (active()) complete(null, "目录已变化，请重试")
                        return@execute
                    }
                    check(origin != null)
                    val target = CampusNetworkContract.route(operation, body)
                    var data = fetch(target.path, target.post, operation == "stats", generation)
                    if (operation == "update") {
                        val update = if (data.optBoolean("published", true)) CampusNetworkContract.update(data) else null
                        latest = update
                        data = if (update == null) JSONObject().put("published", false)
                            else JSONObject(update.toString()).put("available",
                                update.getInt("versionCode") > versionCode(installed(0)))
                        data.put("currentVersion", version())
                        data.put("required", update != null &&
                            update.getInt("minVersionCode") > versionCode(installed(0)))
                    }
                    if (active()) complete(data, "")
                } catch (_: UpgradeRequired) {
                    if (active()) complete(null, "upgrade_required")
                } catch (e: Exception) {
                    android.util.Log.e("CampusNetwork", "request $operation failed", e)
                    if (active()) complete(null, RequestFailures.message(e))
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            return false
        }
        return true
    }

    private fun open(path: String): HttpsURLConnection {
        val root = checkNotNull(origin)
        val prefix = root.path.removeSuffix("/")
        return Http.open("GET", root.resolve(prefix + path).toString(), 8_000, 20_000,
            ClientHeaders.headers(host.packageName, versionCode(installed(0)))) as HttpsURLConnection
    }

    private fun fetch(path: String, post: String?, stats: Boolean, generation: Int): JSONObject {
        val connection = open(path)
        try {
            if (stats) synchronized(statsLock) {
                check(generation == statsGeneration)
                statsConnection = connection
            }
            if (post != null) {
                val bytes = post.toByteArray(Charsets.UTF_8)
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            if (status == 404 && path == CampusNetworkContract.UPDATE) return JSONObject().put("published", false)
            if (status == 426) throw UpgradeRequired()
            check(status / 100 == 2)
            val body = Http.text(connection)
            check(body.length <= MAX_JSON)
            return JSONObject(body)
        } finally {
            if (stats) synchronized(statsLock) {
                if (connection === statsConnection) statsConnection = null
            }
            connection.disconnect()
        }
    }

    fun install(id: String) {
        if (!CampusNetworkContract.requestId(id) || closed) return
        val update = latest
        if (installing || update == null) {
            reply.deliver(id, null, "请先检查可用更新")
            return
        }
        installing = true
        pool.execute {
            try {
                check(update.getInt("versionCode") > versionCode(installed(0)))
                if (!host.packageManager.canRequestPackageInstalls()) {
                    host.runOnUiThread {
                        try {
                            host.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                ("package:" + host.packageName).toUri()))
                        } catch (_: Exception) { }
                    }
                    reply.deliver(id, null, "请在系统设置允许安装更新，返回后再次点击")
                    return@execute
                }
                downloadAndCheck(update)
                host.runOnUiThread {
                    val content = ("content://" + host.packageName + ".updates/verified-" +
                        update.optInt("versionCode", 0) + ".apk").toUri()
                    try {
                        host.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(content, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        reply.deliver(id, JSONObject(), "")
                    } catch (_: Exception) {
                        reply.deliver(id, null, "暂时无法打开系统安装程序")
                    }
                }
            } catch (_: Exception) {
                reply.deliver(id, null, "下载校验失败，或安装包与当前版本的签名不一致")
            } finally {
                installing = false
            }
        }
    }

    private fun signers(info: PackageInfo): Array<Signature>? =
        if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures

    private fun downloadAndCheck(update: JSONObject) {
        val directory = File(host.cacheDir, "update")
        check(directory.isDirectory || directory.mkdirs())
        val temporary = File.createTempFile("pending-", ".apk", directory)
        val connection = open(update.getString("apk"))
        try {
            check(connection.responseCode == 200 && connection.contentLengthLong <= MAX_APK)
            val digest = MessageDigest.getInstance("SHA-256")
            BufferedInputStream(connection.inputStream).use { input ->
                FileOutputStream(temporary).use { output ->
                    val bytes = ByteArray(32_768)
                    var total = 0
                    while (true) {
                        val read = input.read(bytes)
                        if (read == -1) break
                        total += read
                        check(!closed && total <= MAX_APK)
                        digest.update(bytes, 0, read)
                        output.write(bytes, 0, read)
                    }
                }
            }
            val hash = digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 255) }
            check(hash.equals(update.getString("sha256"), ignoreCase = true))
            val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val archive = host.packageManager.getPackageArchiveInfo(temporary.absolutePath, flags)
            val trusted = signers(installed(flags))
            check(archive != null && host.packageName == archive.packageName &&
                versionCode(archive) == update.getInt("versionCode") && !trusted.isNullOrEmpty() &&
                Arrays.equals(trusted, signers(archive)))
            val verified = File(directory, "verified-" + update.getInt("versionCode") + ".apk")
            for (old in checkNotNull(directory.listFiles { _, name -> name.startsWith("verified") })) {
                if (old != verified) old.delete()
            }
            Files.move(temporary.toPath(), verified.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            connection.disconnect()
            temporary.delete()
        }
    }

    fun close() {
        closed = true
        cancelStats()
        pool.shutdownNow()
    }

    private companion object {
        const val MAX_JSON = 8 * 1024 * 1024
        const val MAX_APK = 64 * 1024 * 1024
    }
}

/** Existing local routing and update-metadata validation, before any network or installer action. */
internal object CampusNetworkContract {
    const val UPDATE = "/v1/kotlin/update"
    private val originPath = Regex("(/[A-Za-z0-9_-]+)?/?")
    private val ids = Regex("[0-9]{1,12}")
    private val term = Regex("20\\d{2}-[12]")
    private val version = Regex("[A-Za-z0-9.\\-]{1,40}")
    private val sha256 = Regex("[a-fA-F0-9]{64}")
    private val apk = Regex("/releases/[A-Za-z0-9._-]{1,100}\\.apk")
    const val FULL_CAT_CATALOGUE = "/v1/cats/catalog"
    const val CAT_UPDATES = "/v1/cats/updates"
    const val CAT_GALLERY = "/v1/cats/gallery"

    private val posts = mapOf(
        "stats" to "/v1/stats",
        "feedback" to "/v1/feedback",
        "suggestion" to "/v1/suggestions",
        "suggestionCancel" to "/v1/suggestions/cancel",
        "device" to "/v1/device",
        "catUpload" to "/v1/cats/photos",
        "catSubmissions" to "/v1/cats/submissions",
        "catCancelSubmission" to "/v1/cats/photo/cancel",
        "catAdmin" to "/v1/admin/cat",
        "reviewReferences" to "/v1/reviews/references",
        "catGallery" to CAT_GALLERY,
        "catCatalog" to FULL_CAT_CATALOGUE,
        "catUpdates" to CAT_UPDATES,
        "catRanking" to "/v1/cats/ranking",
        "catVote" to "/v1/cats/vote",
        "catPhoto" to "/v1/cats/photo",
        "catPreview" to "/v1/cats/preview",
        "catManageIdentities" to "/v1/admin/photo/identities",
        "catTag" to "/v1/cats/photo/tag",
        "catDelete" to "/v1/cats/photo/delete",
        "catLike" to "/v1/cats/like",
        "catCover" to "/v1/admin/cover",
        "catNote" to "/v1/cats/note",
        "catAppeal" to "/v1/appeals",
        "catAppealCancel" to "/v1/appeals/cancel",
        "reviewNext" to "/v1/review/next",
        "reviewVote" to "/v1/review/vote",
    )

    data class Route(val path: String, val post: String?)

    fun origin(raw: String): URI? = try {
        URI.create(raw.trim { it <= ' ' }).takeIf {
            it.scheme == "https" && it.host != null && it.userInfo == null &&
                it.query == null && it.fragment == null && it.path.matches(originPath)
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    fun requestId(id: String) = id.matches(ids)

    fun route(operation: String, body: String): Route = when (operation) {
        "rules" -> { require(body.matches(term)); Route("/v1/rules?term=$body", null) }
        "update" -> Route(UPDATE, null)
        else -> Route(requireNotNull(posts[operation]), body)
    }

    fun update(raw: JSONObject): JSONObject {
        val code = raw.getInt("versionCode")
        val min = raw.optInt("minVersionCode", 0)
        val versionName = raw.getString("versionName")
        val notes = raw.getString("notes")
        val file = raw.getString("apk")
        val sha = raw.getString("sha256")
        require(code >= 1 && min in 0..code && versionName.matches(version) && notes.length <= 4_000 &&
            sha.matches(sha256) && file.matches(apk))
        return JSONObject().put("versionCode", code).put("minVersionCode", min).put("versionName", versionName)
            .put("notes", notes).put("apk", file).put("sha256", sha)
    }
}
