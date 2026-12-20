package cn.nynu.campusdemo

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
    private val storage: MimiNativeStorage,
    private val media: MimiNativeMedia,
    private val scopeCurrent: () -> Boolean,
    private val communityUploadAllowed: Boolean,
    private val readSeed: suspend () -> String,
    private val send: (MimiNativeOperation, JSONObject, () -> Boolean, (MimiNativeReply) -> Unit) -> Boolean,
) {
    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + job)
    private val owner = Any()
    @Volatile private var closed = false
    @Volatile private var selectedVisit: String? = null
    @Volatile private var currentFrame: MimiDirectAlbum? = null
    @Volatile private var activePanel: MimiNativePanelTarget? = null
    @Volatile private var registered = false

    var data by mutableStateOf<JSONObject?>(null)
        private set
    var album by mutableStateOf<PublicAlbum?>(null)
        private set
    var rows by mutableStateOf<List<CatSummary>>(emptyList())
        private set
    var panel by mutableStateOf<MimiNativePanelTarget?>(null)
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

    val panelCache = MimiPanelCache()
    private val previews = LinkedHashMap<String, MimiDirectAlbum>()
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

    fun isActive(): Boolean = !closed && owners.get() === owner && scopeCurrent()
    fun panelCurrent(target: MimiNativePanelTarget): Boolean = isActive() && activePanel === target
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
                val ready = withContext(Dispatchers.IO) { storage.ensureNativeNotes() }
                if (!isActive()) return@launch
                if (!ready) { notice = "无法打开本机咪咪笔记，请重试"; return@launch }
                val persisted = withContext(Dispatchers.IO) { storage.notes() to storage.activity() }
                if (!isActive()) return@launch
                catNotes = persisted.first
                activity = persisted.second
                isAdmin = device.optString("role") == "admin"
                panelCache.code = device.optString("code")
                registered = true
                project()
                if (selectedCat != null) fetchAlbum(false)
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
        val preview = previews.remove(id)
        if (preview != null) {
            previews[id] = preview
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
            previews[frame.album.id] = frame.asMimiPublicPreview()
            if (previews.size > 12) previews.remove(previews.keys.first())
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

    private fun toPanelCat(row: CatSummary): MimiPanelCat = MimiPanelCat(row.id, row.name, row.status,
        catalogueRow(row.id)?.optString("description").orEmpty(), photoKey = row.photoKey, aliases = row.aliases)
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
            data = if (safe == null) null else JSONObject().put("list", true).put("items", JSONArray().apply {
                catRows.forEach { item -> put(JSONObject().put("id", item.id).put("name", item.name)
                    .put("aliases", item.aliases).put("status", item.status).put("label", item.label)
                    .put("photoKey", item.photoKey).put("followed", item.followed).put("added", item.added)
                    .put("shortAlias", item.nickname).put("count", item.photoCount)) }
            })
            return
        }
        val frame = currentFrame
        val body = frame?.note?.ifBlank { catalogueRow(row.id)?.optString("description").orEmpty() }
            ?: catalogueRow(row.id)?.optString("description").orEmpty()
        val visit = selectedVisit ?: return
        fun detailControl(wire: String, label: String) = control("$wire|$visit",label)
        val controls = JSONArray().apply {
            if (row.status == "campus") put(detailControl("native-vote", "投 票"))
            put(detailControl("native-upload", "上传照片"))
            put(detailControl("native-note", "建议修改"))
            put(detailControl("native-appeal", "信息有误"))
            if (isAdmin) put(detailControl("native-admin", "管理"))
        }
        val status = row.label.ifBlank { when (row.status) {
            "adopted" -> "已领养"; "missing" -> "失踪"; "deceased" -> "已离世"; "pending" -> "待确认"; else -> "在校"
        } }
        data = JSONObject().put("catPage",JSONObject().put("kind","detail").put("title",row.name)
            .put("album",row.id).put("visit",selectedVisit).put("key",row.photoKey).put("body",body)
            .put("text","$status · ${frame?.album?.total ?: row.count} 张照片").put("controls",controls)
            .put("follow",detailControl(if (row.followed) "cat-local-follow-native-true" else "cat-local-follow-native-false",
                if (row.followed) "取消关注" else "关注").put("before",row.followed)
                .put("busy", row.id in followsInFlight)
                .put("enabled", actionsReady() && catNotes != null)
                .put("feedback", followFeedback?.takeIf { it.first == visit }?.second.orEmpty()))
            .put("foot",if (galleryBusy && (galleryLoadingMore || refreshing)) "正在加载照片…" else notice))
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
        val action = if (rendered.startsWith("native-") || rendered.startsWith("cat-local-follow-native-")) {
            val visit = selectedVisit ?: return
            if (!rendered.endsWith("|$visit")) return
            rendered.removeSuffix("|$visit")
        } else rendered
        val cat = toPanelCat(selectedCat)
        if (action.startsWith("cat-local-follow-native-") && cat != null) {
            val visit = selectedVisit ?: return
            val readyNotes = catNotes ?: return
            val before = rows.firstOrNull { it.id == cat.id }?.followed ?: return
            if (action != "cat-local-follow-native-$before" || !followsInFlight.add(cat.id)) return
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
                        followFeedback = visit to when {
                            !saved -> "没能保存关注，请重试"
                            before -> "已取消关注"
                            else -> "已加入我的关注"
                        }
                    }
                } finally {
                    followsInFlight.remove(cat.id)
                    if (isActive()) project()
                }
            }
            return
        }
        when (action) {
            "ranking" -> openPanel(MimiNativePanelTarget.Ranking)
            "review" -> openPanel(MimiNativePanelTarget.Review)
            "mine" -> openPanel(MimiNativePanelTarget.Submissions)
            "more" -> openPanel(MimiNativePanelTarget.More)
            "native-vote" -> cat?.let { openPanel(MimiNativePanelTarget.Vote(it)) }
            "native-upload" -> cat?.let { startUpload(it.id) }
            "native-note" -> cat?.let { openPanel(MimiNativePanelTarget.Note(it)) }
            "native-appeal" -> cat?.let { openPanel(MimiNativePanelTarget.Appeal(it)) }
            "native-admin" -> cat?.let { openPanel(MimiNativePanelTarget.AdminMenu(it)) }
        }
    }

    fun openPanel(target: MimiNativePanelTarget) {
        if (!actionsReady()) return
        if (!isAdmin && target.inAdminTargets()) return
        if (target is MimiNativePanelTarget.Upload && !communityUploadAllowed) return
        activePanel = target
        panel = target
    }

    private fun MimiNativePanelTarget.inAdminTargets(): Boolean =
        this is MimiNativePanelTarget.AdminMenu || this is MimiNativePanelTarget.AdminCat ||
            this is MimiNativePanelTarget.AdminPhoto || this is MimiNativePanelTarget.AdminCover ||
            this is MimiNativePanelTarget.Upload && direct

    fun closePanel() { activePanel = null; panel = null }
    fun panelRequest(target: MimiNativePanelTarget): MimiPanelRequest = MimiPanelRequest { operation, body ->
        val op = panelOperations[operation] ?: error("此操作暂不可用")
        val privateCover = if (op == MimiNativeOperation.Original)
            (target as? MimiNativePanelTarget.AdminCover)?.source?.takeIf { it == body.opt("photo_id") } else null
        if (op == MimiNativeOperation.Original && (privateCover == null ||
            currentFrame?.album?.photos?.none { it.id == privateCover } != false)) error("原图不在当前档案中")
        val reply = request(op, body) { panelCurrent(target) && registered }
        if (!panelCurrent(target)) throw CancellationException("Mimi panel retired")
        when (reply) {
            is MimiNativeReply.Json -> reply.data
            is MimiNativeReply.Media -> if (privateCover != null) {
                val encoded = withContext(Dispatchers.Default) {
                    android.util.Base64.encodeToString(reply.bytes,android.util.Base64.NO_WRAP)
                }
                if (!panelCurrent(target)) throw CancellationException("Mimi panel retired")
                JSONObject().put("image","data:${reply.mimeType};base64,$encoded")
            } else error("图片不属于当前操作")
            is MimiNativeReply.Failure -> error(reply.message)
        }
    }

    fun clearCache() {
        if (!actionsReady() || activePanel !== MimiNativePanelTarget.More) return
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
        val invalidateArchive = receipt.publicChanged && receipt.kind in archiveMutations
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
        val target = when (feature) {
            MimiViewerFeature.Tag -> {
                val ids = currentFrame?.cards?.get(selection.photoId)?.optJSONArray("identities")
                MimiNativePanelTarget.Tag(selection.photoId,(0 until (ids?.length() ?: 0)).mapNotNull {
                    ids?.optJSONObject(it)?.optString("cat_id")
                }.toSet())
            }
            MimiViewerFeature.Appeal -> MimiNativePanelTarget.Appeal(cat,selection.photoId)
            MimiViewerFeature.Admin -> if (isAdmin) MimiNativePanelTarget.AdminPhoto(
                selection.photoId, selection.album, photo.thumbnail.substringBefore('|'),
            )
                else return false
        }
        openPanel(target)
        return activePanel === target
    }

    fun back(): Boolean {
        if (panel != null) { closePanel(); return true }
        if (selectedCat != null) { leaveDetail(); project(); return true }
        return false
    }

    private fun leaveDetail() {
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
        owners.compareAndSet(owner,null)
        job.cancel()
        activePanel = null
        currentFrame = null
        selectedVisit = null
    }

    private companion object {
        data class Directory(val key: List<Any?>, val seed: String, val snapshot: JSONObject, val checked: Long)
        val warm = AtomicReference<Directory?>()
        val owners = AtomicReference<Any?>()
        val archiveMutations = setOf("审核", "关联", "照片删除", "档案编辑", "封面", "补认照片", "照片投稿", "介绍修改")
        fun control(action: String, label: String) = JSONObject().put("action",action).put("text",label)
        fun emptyNotes() = JSONObject().put("follows",JSONArray()).put("seen",JSONObject()).put("revision","1")
        val panelOperations = mapOf(
            "device" to MimiNativeOperation.Device, "catRanking" to MimiNativeOperation.Ranking,
            "catVote" to MimiNativeOperation.Vote, "catSubmissions" to MimiNativeOperation.Submissions,
            "catCancelSubmission" to MimiNativeOperation.CancelSubmission, "catUpload" to MimiNativeOperation.Upload,
            "catAppeal" to MimiNativeOperation.Appeal, "catAppealCancel" to MimiNativeOperation.CancelAppeal,
            "catNote" to MimiNativeOperation.Note, "reviewNext" to MimiNativeOperation.ReviewNext,
            "reviewReferences" to MimiNativeOperation.ReviewReferences, "reviewVote" to MimiNativeOperation.ReviewVote,
            "catAdmin" to MimiNativeOperation.AdminCat, "catManageIdentities" to MimiNativeOperation.AdminIdentities,
            "catDelete" to MimiNativeOperation.AdminDelete, "catCover" to MimiNativeOperation.AdminCover,
            "catTag" to MimiNativeOperation.Tag, "catPhoto" to MimiNativeOperation.Original,
        )
    }
}


// Both inputs are immutable snapshots: storage reads/accepted changes replace them. Album and
// per-photo changes use the same pair and never need to rebuild the public directory.
internal class MimiDirectoryMemo {
    private var source: JSONObject? = null
    private var local: JSONObject? = null
    private var rows: List<CatSummary> = emptyList()
    fun get(snapshot: JSONObject, notes: JSONObject, build: () -> List<CatSummary>): List<CatSummary> {
        if (source !== snapshot || local !== notes) {
            rows = build()
            source = snapshot
            local = notes
        }
        return rows
    }
}
