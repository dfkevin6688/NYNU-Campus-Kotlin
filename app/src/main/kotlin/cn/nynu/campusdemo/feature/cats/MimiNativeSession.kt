package cn.nynu.campusdemo.feature.cats

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** One active native screen owner; prevents concurrent Web/Android or duplicate activity writes. */
internal class MimiNativeSession(
    parentScope: CoroutineScope,
    private val binding: String,
    private val storage: MimiNativeSessionStore,
    private val media: MimiNativeMedia,
    private val scopeCurrent: () -> Boolean,
    private val communityUploadAllowed: Boolean,
    private val readSeed: suspend () -> String,
    // Keep `send` last so existing trailing-lambda callers (including AndroidTest proofs)
    // still bind to it; the new optional callbacks sit before it.
    private val sightingsEnabled: Boolean = false,
    private val onPhotoUploadIdempotencyChanged: (Boolean) -> Unit = {},
    private val send: (MimiNativeOperation, JSONObject, () -> Boolean, (MimiNativeReply) -> Unit) -> Boolean,
) {
    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + job)
    private val owner = Any()
    @Volatile private var closed = false
    @Volatile private var selectedVisit: String? = null
    @Volatile private var currentFrame: MimiDirectAlbum? = null
    @Volatile private var registered = false

    var data by mutableStateOf<JSONObject?>(null)
        private set
    var album by mutableStateOf<PublicAlbum?>(null)
        private set
    var rows by mutableStateOf<List<CatSummary>>(emptyList())
        private set
    var panelCats by mutableStateOf<List<MimiPanelCat>>(emptyList())
        private set
    var isAdmin by mutableStateOf(false)
        private set
    var notice by mutableStateOf("")
        private set
    var starting by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var activity by mutableStateOf<List<MimiPanelReceipt>>(emptyList())
        private set
    var photoUploadIdempotencyEnabled by mutableStateOf(false)
        private set

    val panelCache = MimiPanelCache()
    private val previews = MimiPreviewCache()
    private var directoryKey: List<Any?>? = null
    private var seed = ""
    private var catalogue: JSONObject? = null
    private var catNotes: JSONObject? = null
    private val followsInFlight = mutableSetOf<String>()
    private var followFeedback: Pair<String, String>? = null

    private fun adoptNotes(next: JSONObject) {
        val revision = next.optString("revision").toLongOrNull() ?: return
        val current = catNotes?.optString("revision")?.toLongOrNull() ?: -1
        if (revision >= current) catNotes = next
    }
    private val directoryMemo = MimiDirectoryMemo()
    private val initialNotes = emptyNotes()
    private var lastPanelCatalogue: JSONObject? = null
    private var lastPanelNotes: JSONObject? = null
    private var catIndexSource: JSONObject? = null
    private var catIndex: Map<String, JSONObject> = emptyMap()
    private var selectedCat: String? = null
    private var galleryBusy = false
    private var galleryLoadingMore = false
    @Volatile private var archiveGeneration = 0L
    private var archiveClearing = false
    private val archiveDisk = Mutex()
    private var showDiskPreview = true
    private var catalogueBusy = false
    private var catalogueRefreshQueued = false
    private var albumRefreshVisit: String? = null
    private var pageJob: Job? = null
    private var catalogJob: Job? = null
    private val likesBusy = HashSet<String>()
    private var entryJob: Job? = null
    private val sightingsModel = MimiNativeSightings(
        scope = scope,
        enabled = sightingsEnabled,
        request = { op, payload, current -> request(op, payload, current) },
        currentSelection = {
            val id = selectedCat
            val visit = selectedVisit
            if (id != null && visit != null) id to visit else null
        },
        active = ::isActive,
        registered = { registered },
        changed = ::project,
    )
    private val panelActions = MimiNativePanelActions(
        actionsReady = ::actionsReady,
        active = ::isActive,
        isAdmin = { isAdmin },
        communityUploadAllowed = communityUploadAllowed,
        registered = { registered },
        currentPhotoIds = { currentFrame?.album?.photos?.map { it.id } },
        request = { op, body, current -> request(op, body, current) },
    )

    val panel: MimiNativePanelTarget? get() = panelActions.panel

    val latestPhotoArea: MimiSightingsArea? get() = sightingsModel.latestPhotoArea
    val latestSighting: MimiPublicSighting? get() = sightingsModel.latestSighting
    val sightings: List<MimiPublicSighting> get() = sightingsModel.sightings
    val sightingsAvailable: Boolean get() = sightingsModel.sightingsAvailable
    val sightingsDetailLoading: Boolean get() = sightingsModel.sightingsDetailLoading
    val sightingsDetailFailed: Boolean get() = sightingsModel.sightingsDetailFailed
    val sightingsLoading: Boolean get() = sightingsModel.sightingsLoading
    val sightingsPageFailed: Boolean get() = sightingsModel.sightingsPageFailed
    val sightingsNextCursor: String? get() = sightingsModel.sightingsNextCursor

    fun isActive(): Boolean = !closed && owners.get() === owner && scopeCurrent()
    fun panelCurrent(target: MimiNativePanelTarget): Boolean = panelActions.current(target)
    fun actionsReady(): Boolean = registered && isActive()

    private suspend fun request(
        op: MimiNativeOperation, payload: JSONObject = JSONObject(), current: () -> Boolean = ::isActive,
    ): MimiNativeReply {
        if (!current()) return MimiNativeReply.Failure("retired", "页面已切换")
        return withTimeoutOrNull(45_000) {
            suspendCancellableCoroutine { reply ->
                val accepted = send(op, payload, { reply.isActive && current() }) { response ->
                    if (reply.isActive) reply.resume(response)
                }
                if (!accepted && reply.isActive) reply.resume(MimiNativeReply.Failure("offline", "咪咪服务暂不可用"))
            }
        } ?: MimiNativeReply.Failure("timeout", "请求未确认，请刷新后重试")
    }

    fun start(key: List<Any?>? = null) {
        owners.set(owner)
        directoryKey = key
        warm.get()?.takeIf { key != null && key == it.key && isActive() &&
            System.nanoTime() - it.checked in 0 until MimiColdDirectory.FRESH_MS * 1_000_000L }?.let {
            seed = it.seed
            catalogue = it.snapshot
            project()
        }
        initialize()
    }

    private fun initialize() {
        if (!isActive() || entryJob?.isActive == true || registered) return
        entryJob = scope.launch {
            starting = true
            notice = ""
            try {
                if (seed.isEmpty()) seed = readSeed()
                val (cachedNotes, slot) = withContext(Dispatchers.IO) { storage.notes() to storage.catalogueSlot() }
                if (!isActive()) return@launch
                catNotes = cachedNotes
                slot?.optJSONObject("snapshot")?.takeIf { slot.optBoolean("confirmedBasis") }?.let { catalogue = it }
                project()
                if (binding.isBlank()) { notice = "无法读取设备身份，请返回后重试"; return@launch }
                // The transport owns this Kotlin installation binding. Do not look up or offer a Java-era identity.
                val reply=request(MimiNativeOperation.Device)
                if (!isActive()) return@launch
                val device=(reply as? MimiNativeReply.Json)?.data
                if (device == null || device.opt("status") != "active" ||
                    device.optString("role") !in setOf("user", "reviewer", "admin") || device.optString("code").isBlank()) {
                    notice = (reply as? MimiNativeReply.Failure)?.message ?: "当前设备不能访问咪咪服务"
                    return@launch
                }
                val uploadIdempotencyAvailable = device.opt("photo_upload_idempotency") == true
                val ready = withContext(Dispatchers.IO) { storage.ensureNativeNotes() }
                if (!isActive()) return@launch
                if (!ready) { notice = "无法打开本机咪咪笔记，请重试"; return@launch }
                val persisted = withContext(Dispatchers.IO) { storage.notes() to storage.activity() }
                if (!isActive()) return@launch
                catNotes = persisted.first
                activity = persisted.second
                isAdmin = device.optString("role") == "admin"
                photoUploadIdempotencyEnabled = uploadIdempotencyAvailable
                onPhotoUploadIdempotencyChanged(uploadIdempotencyAvailable)
                panelCache.code = device.optString("code")
                registered = true
                project()
                if (selectedCat != null) {
                    fetchAlbum(false)
                    if (sightingsEnabled) selectedVisit?.let { visit ->
                        sightingsModel.loadDetail(selectedCat!!, visit)
                    }
                }
                refreshCatalogue()
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { if (isActive()) notice = "咪咪准备失败，请刷新重试" }
            finally {
                if (isActive()) {
                    starting = false
                    if (!registered && selectedCat != null) {
                        val failure = notice
                        leaveDetail()
                        notice = failure
                        project()
                    }
                    finishManualRefresh()
                }
            }
        }
    }

    fun refresh() {
        if (!isActive() || refreshing) return
        refreshing = true
        notice = ""
        if (!registered) { initialize(); return }
        refreshCatalogue()
        if (selectedCat != null && !galleryBusy) {
            if (archiveClearing || likesBusy.isNotEmpty()) albumRefreshVisit = selectedVisit
            else fetchAlbum(false)
        }
        if (registered && sightingsEnabled) {
            val id = selectedCat
            val visit = selectedVisit
            if (id != null && visit != null) sightingsModel.loadDetail(id, visit)
        }
        finishManualRefresh()
    }

    private fun finishManualRefresh() {
        if (refreshing && !starting && !catalogueBusy && !galleryBusy &&
            !archiveClearing && albumRefreshVisit == null) refreshing = false
    }

    private fun refreshCatalogue(afterWrite: Boolean = false) {
        if (!isActive() || !registered) return
        if (catalogueBusy) {
            if (afterWrite) catalogueRefreshQueued = true
            return
        }
        catalogueBusy = true
        val generation = archiveGeneration
        fun current() = isActive() && generation == archiveGeneration
        catalogJob = scope.launch {
            try {
                val slot = withContext(Dispatchers.IO) { storage.catalogueSlot() }
                val base = slot?.optJSONObject("snapshot")?.takeIf { slot.optBoolean("confirmedBasis") }
                val basis = base?.let(MimiCatalogueBasis::fromSnapshot)
                val delta = basis?.let {
                    JSONObject().put("version", it.version).put("known", it.knownJson())
                        .apply { if (sightingsEnabled) selectedCat?.let { id -> put("sightings_cat_id", id) } }
                        .takeIf { body -> MimiNativeHttp.fitsOrdinaryRequest(binding, body) }
                }
                val response = if (delta == null) request(MimiNativeOperation.Catalogue, current = ::current)
                    else request(MimiNativeOperation.Updates, delta, ::current)
                if (!current()) return@launch
                val result = (response as? MimiNativeReply.Json)?.data ?: run {
                    if (refreshing || catalogue == null)
                        notice = (response as? MimiNativeReply.Failure)?.message ?: "目录同步失败"
                    return@launch
                }
                val safe = mimiCatalogueWithSafeMedia(result, media)
                var next = if (base == null || delta == null) safe else mergeMimiDirectDelta(base, safe)
                if (next == null && current()) {
                    val full = request(MimiNativeOperation.Catalogue, current = ::current)
                    next = (full as? MimiNativeReply.Json)?.data?.let { mimiCatalogueWithSafeMedia(it, media) }
                }
                if (!current()) return@launch
                val accepted = next ?: run {
                    if (refreshing || catalogue == null) notice = "目录版本不一致，请刷新重试"
                    return@launch
                }
                val receipt = MimiCatalogueBasis.fromSnapshot(accepted) ?: run {
                    if (refreshing || catalogue == null) notice = "目录响应格式有误，已保留本地目录"
                    return@launch
                }
                val persisted = withContext(Dispatchers.IO) { current() && storage.saveCatalogue(slot?.optString("revision") ?: "0", accepted, receipt) }
                if (!current()) return@launch
                catalogue = accepted
                if (sightingsEnabled && selectedCat != null) {
                    (result.opt("sightings_version") as? String)?.let(sightingsModel::adoptVersion)
                }
                if (persisted) directoryKey?.let { warm.set(Directory(it, seed, accepted, System.nanoTime())) }
                if (!persisted) notice = "目录已更新，离线副本未保存，可稍后刷新"
                if (selectedCat != null && catalogueRow(selectedCat) == null) leaveDetail()
                project()
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { if (current() && (refreshing || catalogue == null)) notice = "目录暂未同步，请重试" }
            finally {
                catalogueBusy = false
                if (catalogueRefreshQueued && isActive()) {
                    catalogueRefreshQueued = false
                    refreshCatalogue()
                }
                if (isActive()) finishManualRefresh()
            }
        }
    }

    fun openAlbum(id: String) {
        if (!isActive() || (!registered && !starting) || rows.none { it.id == id } || !validPublicAlbumId(id)) return
        leaveDetail()
        notice = ""
        selectedCat = id
        selectedVisit = UUID.randomUUID().toString().replace("-", "") + ":1"
        sightingsModel.clear()
        if (registered && sightingsEnabled) sightingsModel.loadDetail(id, selectedVisit!!)
        val preview = previews.take(id)
        if (preview != null) {
            currentFrame = preview.copy(album = preview.album.copy(visit = selectedVisit!!))
        }
        if (!registered || archiveClearing || likesBusy.isNotEmpty()) {
            projectAlbum(currentFrame, false)
            if (registered) albumRefreshVisit = selectedVisit
        } else fetchAlbum(false)
    }

    fun requestPage(id: String, visit: String?, after: String?) {
        val frame = currentFrame
        if (!actionsReady() || id != selectedCat || visit != selectedVisit || galleryBusy ||
            (after != null && frame?.album?.photos?.lastOrNull()?.id != after)) return
        fetchAlbum(frame?.live == true && frame.next != null)
    }

    fun requestSightingsPage() {
        sightingsModel.requestPage()
    }

    private fun fetchAlbum(more: Boolean) {
        val id = selectedCat ?: return
        val visit = selectedVisit ?: return
        val base = currentFrame
        val before = base?.next.takeIf { more }
        if (more && before == null || galleryBusy || archiveClearing || likesBusy.isNotEmpty()) return
        val generation = archiveGeneration
        fun current() = actionsReady() && selectedVisit == visit && generation == archiveGeneration
        galleryBusy = true
        galleryLoadingMore = more
        projectAlbum(base, false)
        pageJob = scope.launch {
            try {
                val slot = if (base?.lease == null) withContext(Dispatchers.IO) { storage.albumSlot(id) } else null
                if (!current()) return@launch
                if (base == null && slot != null && showDiskPreview)
                    projectAlbum(readMimiSavedAlbum(id,visit,slot,media)?.asMimiPublicPreview(), false)
                val payload = JSONObject().put("cat_id", id).put("limit", if (more) 12 else (currentFrame?.album?.photos?.size ?: 6).coerceIn(6, 12))
                if (before != null) payload.put("before", before).put("revision", base?.album?.revision)
                val response = request(MimiNativeOperation.Gallery, payload, ::current)
                if (!current()) return@launch
                val incoming = (response as? MimiNativeReply.Json)?.data
                val previous = currentFrame
                var patched = incoming?.let { readMimiDirectAlbum(
                    id, visit, it, media, previous, before, base?.lease ?: slot?.optString("lease"),
                ) }
                if (patched == null) {
                    if (refreshing || more || previous?.album?.photos.isNullOrEmpty())
                        notice = (response as? MimiNativeReply.Failure)?.message ?: "相册响应有误，请重新加载"
                    galleryBusy = false
                    projectAlbum(previous, true)
                    return@launch
                }
                if (!more && previous != null && !previous.live) {
                    // The preview never lends cursor/like/original authority. Extend with this visit's own
                    // live cursor, keeping the old public preview on screen until the same tail is revalidated.
                    var confirmed: MimiDirectAlbum = patched
                    var pages = 0
                    while (pages++ < 6 && current() && mimiCachedAlbumCanExtend(previous, confirmed)) {
                        val cursor = confirmed.next ?: break
                        val nextReply = request(MimiNativeOperation.Gallery, JSONObject().put("cat_id", id)
                            .put("limit", 12).put("before", cursor).put("revision", confirmed.album.revision), ::current)
                        if (!current()) return@launch
                        val page = (nextReply as? MimiNativeReply.Json)?.data?.let {
                            readMimiDirectAlbum(id, visit, it, media, confirmed, cursor, confirmed.lease)
                        }
                        if (page == null) {
                            if (refreshing) notice = "已保留相册预览，后续照片暂未同步"
                            galleryBusy = false
                            projectAlbum(previous, true)
                            return@launch
                        }
                        val advanced = page.album.photos.size > confirmed.album.photos.size
                        confirmed = page
                        if (!advanced) break
                    }
                    patched = confirmed
                }
                val accepted = patched ?: return@launch
                val saved = withContext(Dispatchers.IO) {
                    if (!current()) return@withContext null
                    val lease = storage.saveAlbum(accepted)
                    val nextNotes = accepted.album.total?.let { storage.seen(id,it) }
                    lease to nextNotes
                }
                if (!current()) return@launch
                galleryBusy = false
                saved?.second?.let(::adoptNotes)
                projectAlbum(accepted.copy(lease = saved?.first), false)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                if (current()) {
                    galleryBusy = false
                    if (refreshing || more || currentFrame?.album?.photos.isNullOrEmpty()) notice = "相册暂未同步，请重试"
                    projectAlbum(currentFrame, true)
                }
            } finally {
                if (current()) {
                    galleryLoadingMore = false
                    flushAlbumRefresh()
                    finishManualRefresh()
                }
            }
        }
    }

    private fun flushAlbumRefresh() {
        if (albumRefreshVisit == null || albumRefreshVisit != selectedVisit || galleryBusy || archiveClearing || likesBusy.isNotEmpty()) return
        albumRefreshVisit = null
        fetchAlbum(false)
    }

    private fun projectAlbum(frame: MimiDirectAlbum?, retry: Boolean) {
        if (frame != null && frame.live && frame.album !== currentFrame?.album) {
            // Only public derivatives can cross visits. The next visit must obtain its own cursor and lease.
            previews.put(frame.album.id, frame.asMimiPublicPreview())
        }
        currentFrame = frame
        val id = selectedCat
        val visit = selectedVisit
        album = frame?.album?.copy(info = AlbumPageInfo(frame.next != null,
            galleryBusy && (galleryLoadingMore || refreshing || frame.album.photos.isEmpty()), retry))
            ?: if (id != null && visit != null) PublicAlbum(id, emptyList(), AlbumPageInfo(false,galleryBusy,retry),
                visit, true) else null
        project()
    }

    private fun catalogueRow(id: String?): JSONObject? {
        val safe = catalogue
        if (catIndexSource !== safe) {
            val source = safe?.optJSONArray("cats")
            catIndex = buildMap {
                for (i in 0 until (source?.length() ?: 0)) {
                    val cat = source?.optJSONObject(i) ?: continue
                    put(cat.optString("cat_id"), cat)
                }
            }
            catIndexSource = safe
        }
        return catIndex[id]
    }

    private fun toPanelCat(row: CatSummary): MimiPanelCat =
        mimiPanelCat(row, catalogueRow(row.id)?.optString("description").orEmpty())
    private fun toPanelCat(id: String?): MimiPanelCat? = rows.firstOrNull { it.id == id }?.let(::toPanelCat)

    private fun project() {
        val safe = catalogue
        val notes = catNotes ?: initialNotes
        val catRows = if (safe != null) directoryMemo.get(safe, notes) {
            MimiColdDirectory.project(seed, safe, if (notes.optString("revision") == "0") initialNotes else notes).orEmpty()
        } else emptyList()
        val changed = safe !== lastPanelCatalogue || notes !== lastPanelNotes
        if (changed) {
            rows = catRows
            panelCats = catRows.map(::toPanelCat)
            lastPanelCatalogue = safe
            lastPanelNotes = notes
        }
        val row = catRows.firstOrNull { it.id == selectedCat }
        if (row == null) {
            data = if (safe == null) null else mimiSessionListData(catRows)
            return
        }
        val frame = currentFrame
        val body = frame?.note?.ifBlank { catalogueRow(row.id)?.optString("description").orEmpty() }
            ?: catalogueRow(row.id)?.optString("description").orEmpty()
        val visit = selectedVisit ?: return
        val page = mimiSessionDetailPage(
            row = row,
            visit = visit,
            body = body,
            photoTotal = frame?.album?.total ?: row.count.toLong(),
            isAdmin = isAdmin,
            followsBusy = row.id in followsInFlight,
            actionsEnabled = actionsReady() && catNotes != null,
            followFeedback = followFeedback?.takeIf { it.first == visit }?.second.orEmpty(),
            foot = if (galleryBusy && (galleryLoadingMore || refreshing)) "正在加载照片…" else notice,
        )
        if (sightingsEnabled) mimiSessionWithSightings(page, sightingsModel.projection())
        data = JSONObject().put("catPage", page)
    }

    fun startUpload(id: String) {
        if (!actionsReady()) return
        if (!communityUploadAllowed) {
            notice = "上传照片需先登录校园账号"
            project()
            return
        }
        val cat = toPanelCat(id)
        if (cat == null) {
            notice = "档案已更新，请重新选择猫咪"
            return
        }
        openPanel(MimiNativePanelTarget.Upload(cat))
    }

    fun tap(rendered: String) {
        if (!actionsReady()) return
        when (val action = mimiTapAction(rendered, selectedVisit) { toPanelCat(selectedCat) }) {
            null -> return
            is MimiTapAction.Follow -> {
                val cat = action.cat
                val visit = selectedVisit ?: return
                val readyNotes = catNotes ?: return
                val before = rows.firstOrNull { it.id == cat.id }?.followed ?: return
                if (!MimiFollowRules.accepts(action.action, before) || !followsInFlight.add(cat.id)) return
                val revision = readyNotes.optString("revision")
                followFeedback = null
                project()
                scope.launch {
                    try {
                        val (next, saved) = withContext(Dispatchers.IO) {
                            if (!isActive() || selectedVisit != visit) return@withContext null to false
                            storage.toggleFollowWithFreshNotes(cat.id, revision, before)
                        }
                        if (!isActive()) return@launch
                        next?.let(::adoptNotes)
                        if (selectedVisit == visit) {
                            followFeedback = visit to MimiFollowRules.feedback(before, saved)
                        }
                    } finally {
                        followsInFlight.remove(cat.id)
                        if (isActive()) project()
                    }
                }
            }
            is MimiTapAction.Open -> openPanel(action.target)
            is MimiTapAction.Upload -> startUpload(action.cat.id)
        }
    }

    fun openPanel(target: MimiNativePanelTarget) { panelActions.open(target) }

    fun closePanel() { panelActions.close() }
    fun panelRequest(target: MimiNativePanelTarget): MimiPanelRequest = MimiPanelRequest { operation, body ->
        panelActions.request(target, operation, body)
    }

    fun clearCache() {
        if (!actionsReady() || !panelActions.isActiveTarget(MimiNativePanelTarget.More)) return
        previews.clear()
        panelCache.invalidate()
        val generation = ++archiveGeneration
        storage.markAlbumPreviewsStale()
        archiveClearing = true
        showDiskPreview = false
        if (catalogueBusy) catalogueRefreshQueued = true
        closePanel()
        leaveDetail()
        project()
        scope.launch {
            val cleared = withContext(Dispatchers.IO) {
                archiveDisk.withLock { generation == archiveGeneration && isActive() && storage.clearAlbums() }
            }
            if (isActive() && generation == archiveGeneration) {
                archiveClearing = false
                showDiskPreview = cleared
                notice = if (cleared) "本机相册缓存已清除，关注和投稿记录保留" else "相册缓存未清除，请稍后再试"
                project()
                flushAlbumRefresh()
                finishManualRefresh()
            }
        }
    }

    fun panelReceipt(receipt: MimiPanelReceipt) {
        if (!actionsReady()) return
        panelCache.invalidate()
        // A confirmed public change retires pre-write read results immediately. The SQLite clear
        // also advances its lease, so an old read cannot resurrect a removed photo on the next visit.
        val invalidateArchive = receipt.publicChanged && MimiReceiptEffect.ArchiveMutation in receipt.effects
        val generation = if (invalidateArchive) ++archiveGeneration else archiveGeneration
        if (invalidateArchive) {
            storage.markAlbumPreviewsStale()
            previews.clear()
            val key = directoryKey
            warm.get()?.takeIf { key != null && key == it.key }?.let { warm.compareAndSet(it, null) }
            archiveClearing = true
            showDiskPreview = false
            pageJob?.cancel()
            galleryBusy = false
            galleryLoadingMore = false
            albumRefreshVisit = selectedVisit
            projectAlbum(null, false)
            refreshCatalogue(afterWrite = true)
        }
        scope.launch {
            if (invalidateArchive) {
                val cleared = withContext(Dispatchers.IO) {
                    archiveDisk.withLock { generation == archiveGeneration && isActive() && storage.clearAlbums() }
                }
                if (isActive() && generation == archiveGeneration) {
                    archiveClearing = false
                    showDiskPreview = cleared
                    flushAlbumRefresh()
                    finishManualRefresh()
                }
            }
            val next = withContext(Dispatchers.IO) { storage.record(receipt) }
            if (isActive()) activity = next
        }
    }

    private fun capture(selection: PublicAlbumSelection, live: Boolean = true): PublicAlbumPhoto? {
        if (!actionsReady() || archiveClearing || selectedVisit != selection.visit) return null
        val frame = currentFrame?.takeIf { (!live || it.live) && it.album.matchesPage(selection.album,selection.visit) }
            ?: return null
        return frame.album.photos.firstOrNull { it.id == selection.photoId }
    }

    fun ownsPhoto(selection: PublicAlbumSelection, live: Boolean = true): Boolean = capture(selection,live) != null
    suspend fun original(selection: PublicAlbumSelection): MimiNativeReply.Media? {
        if (!ownsPhoto(selection)) return null
        val result = request(MimiNativeOperation.Original, JSONObject().put("photo_id",selection.photoId)) { ownsPhoto(selection) }
        return (result as? MimiNativeReply.Media)?.takeIf { ownsPhoto(selection) }
    }

    suspend fun setLiked(selection: PublicAlbumSelection, before: Boolean, desired: Boolean): MimiViewerLike? {
        if (before == desired || capture(selection)?.liked != before || galleryBusy || !likesBusy.add(selection.photoId)) return null
        try {
            val response = request(MimiNativeOperation.Like, JSONObject().put("photo_id",selection.photoId)
                .put("liked", desired).put("previous_liked",before)) { ownsPhoto(selection) }
            val frame = currentFrame?.takeIf { ownsPhoto(selection) } ?: return null
            val body = (response as? MimiNativeReply.Json)?.data
            val count = mimiCount(body?.opt("likes"))?.toInt()
            val confirmed = body?.opt("liked") as? Boolean
            if (body?.opt("photo_id") != selection.photoId || confirmed == null || count == null) {
                projectAlbum(frame.updateLike(selection.photoId, null, null), false)
                return null
            }
            val next = frame.updateLike(selection.photoId, confirmed, count)
            projectAlbum(next, false)
            val lease = withContext(Dispatchers.IO) {
                if (ownsPhoto(selection) && currentFrame === next) storage.saveAlbum(next) else null
            }
            if (!ownsPhoto(selection)) return null
            if (lease != null && currentFrame === next) projectAlbum(next.copy(lease = lease), false)
            return MimiViewerLike(confirmed,count)
        } finally { likesBusy.remove(selection.photoId); flushAlbumRefresh(); finishManualRefresh() }
    }

    fun viewerFeature(selection: PublicAlbumSelection, feature: MimiViewerFeature): Boolean {
        val photo = capture(selection) ?: return false
        val cat = toPanelCat(selection.album) ?: return false
        val identities = currentFrame?.cards?.get(selection.photoId)?.optJSONArray("identities")
        val target = mimiViewerFeatureTarget(feature, selection, cat, photo, isAdmin, identities) ?: return false
        openPanel(target)
        return panelActions.current(target)
    }

    fun back(): Boolean {
        if (panel != null) { closePanel(); return true }
        if (selectedCat != null) { leaveDetail(); project(); return true }
        return false
    }

    private fun leaveDetail() {
        sightingsModel.clear()
        if (selectedVisit != null) closePanel()
        pageJob?.cancel()
        pageJob = null
        selectedVisit = null
        albumRefreshVisit = null
        selectedCat = null
        galleryBusy = false
        galleryLoadingMore = false
        currentFrame = null
        album = null
        notice = ""
        finishManualRefresh()
    }

    fun close() {
        closed = true
        photoUploadIdempotencyEnabled = false
        onPhotoUploadIdempotencyChanged(false)
        owners.compareAndSet(owner,null)
        job.cancel()
        panelActions.retireActive()
        currentFrame = null
        selectedVisit = null
    }

    private companion object {
        data class Directory(val key: List<Any?>, val seed: String, val snapshot: JSONObject, val checked: Long)
        val warm = AtomicReference<Directory?>()
        val owners = AtomicReference<Any?>()
        fun emptyNotes() = JSONObject().put("follows",JSONArray()).put("seen",JSONObject()).put("revision","1")
    }
}
