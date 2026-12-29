package cn.nynu.campusdemo.feature.cats

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Owns the live detail/page sightings state and its two cancellable request slots. The session
 * supplies the parent scope, request guard, current selection and commit callback.
 */
internal class MimiNativeSightings(
    private val scope: CoroutineScope,
    private val enabled: Boolean,
    private val request: suspend (MimiNativeOperation, JSONObject, () -> Boolean) -> MimiNativeReply,
    private val currentSelection: () -> Pair<String, String>?,
    private val active: () -> Boolean,
    private val registered: () -> Boolean,
    private val changed: () -> Unit,
) {
    var latestPhotoArea by mutableStateOf<MimiSightingsArea?>(null)
        private set
    var latestSighting by mutableStateOf<MimiPublicSighting?>(null)
        private set
    var sightings by mutableStateOf<List<MimiPublicSighting>>(emptyList())
        private set
    var sightingsAvailable by mutableStateOf(false)
        private set
    var sightingsDetailLoading by mutableStateOf(false)
        private set
    var sightingsDetailFailed by mutableStateOf(false)
        private set
    var sightingsLoading by mutableStateOf(false)
        private set
    var sightingsPageFailed by mutableStateOf(false)
        private set
    var sightingsNextCursor by mutableStateOf<String?>(null)
        private set

    private var sightingsVersion: String? = null
    private var sightingsGeneration = 0L
    private var sightingsPageGeneration = 0L
    private var detailSightingsJob: Job? = null
    private var sightingsPageJob: Job? = null

    fun projection(): MimiSightingsProjection = MimiSightingsProjection(
        available = sightingsAvailable,
        detailLoading = sightingsDetailLoading,
        detailFailed = sightingsDetailFailed,
        latestPhotoArea = latestPhotoArea,
        latestSighting = latestSighting,
        sightings = sightings,
        loading = sightingsLoading,
        pageFailed = sightingsPageFailed,
        hasMore = sightingsNextCursor != null,
    )

    fun requestPage() {
        val cursor = sightingsNextCursor ?: return
        loadPage(cursor)
    }

    fun loadDetail(id: String, visit: String) {
        val generation = sightingsGeneration
        detailSightingsJob?.cancel()
        cancelPage()
        sightingsAvailable = false
        sightingsDetailLoading = true
        sightingsDetailFailed = false
        latestPhotoArea = null
        latestSighting = null
        sightings = emptyList()
        sightingsNextCursor = null
        sightingsPageFailed = false
        changed()
        detailSightingsJob = scope.launch {
            val reply = request(MimiNativeOperation.Detail, JSONObject().put("cat_id", id)) {
                ownsDetail(id, visit, generation)
            }
            if (!ownsDetail(id, visit, generation)) return@launch
            sightingsDetailLoading = false
            when (reply) {
                is MimiNativeReply.Json -> {
                    val cat = reply.data.optJSONObject("cat")
                    if (cat == null) {
                        sightingsDetailFailed = true
                        changed()
                        return@launch
                    }
                    val summary = mimiDetailSightings(cat)
                    latestPhotoArea = summary.latestPhotoArea
                    latestSighting = summary.latestSighting
                    val version = cat.opt("sightings_version") as? String
                    if (version.isNullOrBlank()) {
                        sightingsAvailable = false
                        changed()
                        return@launch
                    }
                    sightingsAvailable = true
                    val versionChanged = version != sightingsVersion
                    sightingsVersion = version
                    if (versionChanged) {
                        sightings = emptyList()
                        sightingsNextCursor = null
                    }
                    changed()
                    if (versionChanged || sightings.isEmpty()) loadPage(null)
                }
                else -> {
                    sightingsDetailFailed = true
                    changed()
                }
            }
        }
    }

    fun adoptVersion(version: String) {
        if (version.isBlank() || version == sightingsVersion) return
        val selection = currentSelection() ?: return
        loadDetail(selection.first, selection.second)
    }

    private fun loadPage(cursor: String?) {
        val selection = currentSelection() ?: return
        val id = selection.first
        val visit = selection.second
        val generation = sightingsGeneration
        val version = sightingsVersion
        if (!enabled || !registered() || !sightingsAvailable || sightingsLoading ||
            version.isNullOrBlank() || cursor != null && cursor != sightingsNextCursor) return
        val body = mimiSightingsRequest(id, 20, cursor, version) ?: return
        val pageGeneration = ++sightingsPageGeneration
        sightingsLoading = true
        sightingsPageFailed = false
        changed()
        sightingsPageJob = scope.launch {
            fun ownsPage() = ownsDetail(id, visit, generation) &&
                sightingsPageGeneration == pageGeneration
            try {
                val response = request(MimiNativeOperation.Sightings, body) { ownsPage() }
                if (!ownsPage()) return@launch
                val page = (response as? MimiNativeReply.Json)?.data?.let { mimiSightingsPage(it, id) }
                if (page == null) {
                    sightingsPageFailed = true
                    return@launch
                }
                // 合并规则由 mimiSightingsMerge 统一持有，分页回归测试直接覆盖同一实现。
                sightings = mimiSightingsMerge(sightings, sightingsVersion, page)
                sightingsVersion = page.version
                sightingsNextCursor = page.nextCursor
                sightingsPageFailed = false
            } finally {
                if (ownsPage()) {
                    sightingsLoading = false
                    changed()
                }
            }
        }
    }

    private fun cancelPage() {
        sightingsPageGeneration++
        sightingsPageJob?.cancel()
        sightingsPageJob = null
        sightingsLoading = false
    }

    private fun ownsDetail(id: String, visit: String, generation: Long): Boolean =
        active() && enabled && currentSelection()?.let { it.first == id && it.second == visit } == true &&
            sightingsGeneration == generation

    fun clear() {
        sightingsGeneration++
        detailSightingsJob?.cancel()
        detailSightingsJob = null
        cancelPage()
        latestPhotoArea = null
        latestSighting = null
        sightings = emptyList()
        sightingsAvailable = false
        sightingsDetailLoading = false
        sightingsDetailFailed = false
        sightingsPageFailed = false
        sightingsNextCursor = null
        sightingsVersion = null
    }
}
