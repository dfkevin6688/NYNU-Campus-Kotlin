package cn.nynu.campusdemo

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

/**
 * Owns the 咪咪 native session, photo-picker state, cat browse/thumbnail caches and the
 * catalogue/notes stores. The Activity keeps only the ActivityResult launcher (registration
 * must happen during create) and forwards its result to [onPhotoResult].
 */
internal class MimiServiceHost(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val bridge: Bridge,
) {
    internal interface Bridge {
        fun currentEpoch(): String
        fun scopeKey(): String
        fun serviceOwner(): String
        fun currentRevision(): Long
        fun allowsCallback(): Boolean
        fun isAlive(): Boolean
        fun pendingLogout(): Boolean
        fun hostedNetwork(): CampusNetwork?
        fun postMain(block: () -> Unit)
        fun finishIfAlive()
        fun launchPicker(): Boolean
        fun toast(text: String)
        fun readSeed(): String
        fun origin(): String
        fun filesDir(): File
        fun servicePrefs(): SharedPreferences
    }

    private data class PhotoPick(
        val host: MimiNativeSession,
        val target: MimiNativePanelTarget,
        val deliver: (String?) -> Unit,
    )

    var nativeMimi by mutableStateOf<MimiNativeSession?>(null)
        private set
    private var photoPick: PhotoPick? = null
    private var started = false
    @Volatile private var calls: CallScope? = null

    val browsePolicy by lazy { CatBrowseUrl(bridge.origin()) }
    val browse by lazy { CatPublicBrowseImages(browsePolicy) }
    val thumbnails by lazy { NativeCatThumbnails(scope, bridge.origin(), File(bridge.filesDir(), "cat-cache")) }

    private val exitListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "pendingLogout" || key == bridge.scopeKey()) {
            bridge.postMain {
                val host = nativeMimi
                if (host != null && !host.isActive()) {
                    calls?.cancel()
                    host.close()
                    nativeMimi = null
                    bridge.finishIfAlive()
                }
            }
        }
    }

    fun start(revision: Long) {
        if (started) return
        started = true
        val scopeValue = bridge.currentEpoch()
        val key = bridge.scopeKey()
        val owner = bridge.serviceOwner()
        val binding = CatInstallationBinding.from(appContext)
        val media = MimiNativeMedia(bridge.origin())
        fun current() = bridge.isAlive() && revision == bridge.currentRevision() &&
            scopeValue == bridge.currentEpoch() && key == bridge.scopeKey() && bridge.allowsCallback()
        val callScope = CallScope()
        calls = callScope
        val storage = MimiNativeStorage(
            appContext, scopeValue, revision,
            pendingLogout = { bridge.pendingLogout() },
            scopeCurrent = ::current,
            catalogue = mimiCatalogue(scopeValue),
            notes = mimiNotes(scopeValue),
            media = media,
        )
        val host = MimiNativeSession(
            scope, binding, storage, media, ::current, validOwner(owner),
            readSeed = { withContext(Dispatchers.IO) { bridge.readSeed() } },
            send = { op, body, isCurrent, reply ->
                bridge.hostedNetwork()?.mimiNative(op, binding, body, isCurrent, reply, callScope) == true
            },
        )
        nativeMimi = host
        appContext.identityPrefs().registerOnSharedPreferenceChangeListener(exitListener)
        appContext.services().registerOnSharedPreferenceChangeListener(exitListener)
        host.start(listOf(scopeValue, key, owner, revision, binding))
    }

    fun pickPhoto(host: MimiNativeSession, target: MimiNativePanelTarget, deliver: (String?) -> Unit) {
        if (!host.panelCurrent(target) || photoPick != null) return
        photoPick = PhotoPick(host, target, deliver)
        if (!bridge.launchPicker()) {
            photoPick = null
            deliver(null)
        }
    }

    fun onPhotoResult(uri: Uri?) {
        val pending = photoPick ?: return
        photoPick = null
        fun ownsPick() = nativeMimi === pending.host && pending.host.panelCurrent(pending.target)
        if (!ownsPick()) return
        if (uri == null) {
            pending.deliver(null)
            return
        }
        scope.launch {
            val image = readMimiUploadImage(appContext, uri, ::ownsPick)
            if (!ownsPick()) return@launch
            if (image == null) bridge.toast("无法读取这张照片，请选择其他照片")
            pending.deliver(image)
        }
    }

    private val imageFlights by lazy { SingleFlight<String, ImageBitmap?>(scope) }

    suspend fun panelImage(raw: String, active: () -> Boolean): ImageBitmap? {
        val media = MimiNativeMedia(bridge.origin())
        media.browse(raw)?.let { return browse.load(it, active) }
        val thumb = media.thumb(raw) ?: return null
        if (!active()) return null
        // The same public thumbnail can be requested by the grid, the prefetch queue and the
        // viewer at once; share one disk/network read and one decode, then filter per caller.
        val result = imageFlights.run("mimi-thumb|$thumb") { loadPublicThumbnail(thumb) }
        return result.getOrNull()?.takeIf { active() }
    }

    private suspend fun loadPublicThumbnail(thumb: String): ImageBitmap? = withContext(Dispatchers.IO) {
        val local = File(File(bridge.filesDir(), "cat-cache"), catThumbnailDigest(thumb) + ".webp")
        if (local.isFile && local.length() in 1..4_000_000L) {
            return@withContext decodeCat { local.inputStream() }
        }
        if (calls?.isCancelled() == true) return@withContext null
        val callScope = calls
        val connection = Http.openPlain("GET", thumb, 8000, 15000, mapOf("Accept" to "image/webp"))
        val unregister = callScope?.register { runCatching { connection.disconnect() } }
        try {
            if (connection.responseCode != 200) return@withContext null
            val body = connection.inputStream.use { readBoundedBrowse(it, 4_000_000) } ?: return@withContext null
            if (callScope?.isCancelled() == true || !isCompletePublicWebp(body)) return@withContext null
            decodeCat { body.inputStream() }
        } finally {
            unregister?.invoke()
            connection.disconnect()
        }
    }

    fun back(): Boolean = nativeMimi?.back() == true

    fun onDestroy() {
        runCatching {
            appContext.identityPrefs().unregisterOnSharedPreferenceChangeListener(exitListener)
            appContext.services().unregisterOnSharedPreferenceChangeListener(exitListener)
        }
        photoPick = null
        // Creates the lightweight cache object if it was never used, then evicts and unregisters it.
        calls?.cancel()
        calls = null
        runCatching { browse.close() }
        nativeMimi?.close()
        nativeMimi = null
        started = false
    }

    private fun mimiCatalogue(storeEpoch: String): NativeCatCatalogCache {
        val key = "mimi.catalog.v1.$storeEpoch"
        val policy = CatThumbnailPolicy(bridge.origin())
        val prefs = bridge.servicePrefs()
        return NativeCatCatalogCache(
            read = { prefs.getString(key, null) },
            commit = { prefs.edit().putString(key, it).apply(); true },
            publicCover = { url -> policy.urls(JSONArray().put(url).toString()).singleOrNull() == url },
        )
    }

    private fun mimiNotes(storeEpoch: String): NativeCatNotes? =
        NativeCatNotes.storageKey(storeEpoch)?.let { key ->
            val prefs = bridge.servicePrefs()
            NativeCatNotes(
                read = { prefs.getString(key, null) },
                commit = { prefs.edit().putString(key, it).apply(); true },
            )
        }
}
