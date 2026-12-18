package cn.nynu.campusdemo

import android.content.SharedPreferences
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.feature.laundry.LaundrySliceScreen
import cn.nynu.campusdemo.feature.library.LibraryPersonalPage
import cn.nynu.campusdemo.feature.power.PowerNativePage
import cn.nynu.campusdemo.feature.water.WaterNativePage
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * Compose views that belong to a single service family and only read host state / callbacks.
 * They stay in the same package and keep the original composable tree, keys and texts.
 */
@Composable
internal fun ServiceHeader(
    module: String,
    complete: Boolean,
    powerDetails: Boolean,
    onBack: () -> Unit,
    onDetail: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton({ onBack() }) { Text("返回") }
        Text(serviceNames.getValue(module), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (complete && module == "power" && !powerDetails)
            TextButton({ onDetail() }) { Text("用量详情") }
    }
}

@Composable
internal fun ServiceMimiPanel(
    host: MimiNativeSession?,
    mimi: MimiServiceHost?,
    error: Boolean,
    onBack: () -> Unit,
    onFinish: () -> Unit,
) {
    val revision = NativeExit.gate.revision
    if (host == null) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            CampusServiceBar("南师咪咪", onFinish)
            if (error) Text("咪咪暂时无法打开，请返回重试", Modifier.padding(16.dp))
        }
        return
    }
    val context = LocalContext.current
    val appContext = context.applicationContext
    val viewer = remember(host,host.isAdmin,revision) {
        MimiViewerActions(
            loadOriginal = original@ { selection ->
                val media = host.original(selection) ?: return@original null
                val image = decodeMimiPrivatePhoto(media) { host.ownsPhoto(selection) } ?: return@original null
                MimiViewerOriginal(image,media.bytes,media.mimeType)
            },
            setLiked = host::setLiked,
            openFeature = host::viewerFeature,
            saveOriginal = { selection, original ->
                withContext(Dispatchers.IO) {
                    val running = currentCoroutineContext()
                    val active = { running.isActive && host.ownsPhoto(selection) }
                    saveGalleryPhotoBytes(appContext,MimiNativeReply.Media(original.bytes,original.mimeType),
                        "咪咪-${selection.photoId}.jpg",active) { commit ->
                        NativeExit.gate.use(revision,{ context.identityPrefs().getBoolean("pendingLogout",false) },false) {
                            active() && commit()
                        }
                    }
                }
            },
            isAdmin = host.isAdmin,
        )
    }
    val images = remember(host) { MimiThumbnails() }
    DisposableEffect(images) { onDispose { images.close() } }
    CompositionLocalProvider(LocalMimiImages provides images) {
        Surface(Modifier.fillMaxSize().background(CampusServiceBackground()),
            color = androidx.compose.ui.graphics.Color.Transparent) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    CompositionLocalProvider(LocalMimiThumbnailRequest provides { url ->
                        if (host.isActive()) mimi?.thumbnails?.queue(JSONArray().put(url).toString())
                    }) {
                    NativeCats(host.data,host.album,host::tap,host::openAlbum,host::requestPage,{ false },
                        { selection, raw ->
                            val frame = host.album
                            if (frame?.allowsCurrentDerivative(selection, raw) != true) null
                            else mimi?.browse?.load(raw) {
                                host.ownsPhoto(selection,live = false) &&
                                    host.album?.allowsCurrentDerivative(selection,raw) == true
                            }
                        },
                        host.rows, deferredActions = host.actionsReady(), starting = host.starting,
                        onBack = onBack, onRefreshLocal = host::refresh, viewerActions = viewer,
                        refreshing = host.refreshing)
                    }
                }
                if (host.notice.isNotBlank() && host.album == null) {
                    Text(host.notice, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).navigationBarsPadding(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            host.panel?.let { target ->
                key(target) {
                    MimiNativeFeaturePanel(target,host.panelCats,host.isAdmin,
                        host.panelRequest(target), { deliver -> mimi?.pickPhoto(host,target,deliver) },
                        host::closePanel, onOpen = host::openPanel, onChanged = host::panelReceipt,
                        activity = host.activity, loadPublicPhoto = { raw ->
                            mimi?.panelImage(raw) { host.panelCurrent(target) }
                        }, onClearCache = { images.evictAll(); host.clearCache() }, cache = host.panelCache)
                }
            }
        }
    }
}

/** The native electricity summary; reads the power host's Compose state and cold scoped history only. */
@Composable
internal fun powerOverview(
    power: PowerServiceHost,
    epoch: String,
    serviceOwner: String,
    scopeKey: String,
): NativeDormOverview? {
    val context = LocalContext.current
    val currentScope = serviceValue(scopeKey)
    val page = power.nativePowerPage
    val identity = remember { context.identityPrefs() }
    fun pending() = runCatching { identity.getBoolean("pendingLogout", false) }.getOrDefault(true)
    var leaving by remember(identity) { mutableStateOf(pending()) }
    DisposableEffect(identity) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "pendingLogout") leaving = pending()
        }
        identity.registerOnSharedPreferenceChangeListener(listener)
        leaving = pending()
        onDispose { identity.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val revision = NativeExit.gate.revision
    val ownsPage = !leaving && currentScope == epoch && page != null && power.ownsNativePower(page, revision)
    val preferenceKey = remember(serviceOwner, epoch) { nativeDormScope(serviceOwner, epoch) }
    val persisted = serviceValue(preferenceKey.orEmpty())
    val selected = remember(persisted) { NativeDormBinding.from(persisted)?.raw }
    val ownsBinding = ownsPage && power.displaysCurrentBinding(page, revision) { raw ->
        selected == raw && page.displaysSelection(raw)
    }
    val compatibility = power.currentPowerCompatibility()
    val live = presentNativeDormOverview(ownsPage, ownsBinding, power.powerDisplay, compatibility, power.legacyPowerHint)
    if (live != null && (ownsBinding || compatibility != null)) return live
    val cached = power.coldPowerHistory ?: return live
    val savedLedger = serviceValue(cached.storeKey)
    if (leaving || currentScope != epoch || !cached.matches(serviceOwner,epoch,revision,selected,savedLedger)) return live
    return cached.overview()
}

/** Everything the service panel needs from the Activity; no host state is duplicated here. */
internal interface ServicePanelHost {
    val module: String
    val error: Boolean
    val data: JSONObject?
    val epoch: String
    val scopeKey: String
    val serviceOwner: String
    val mimi: MimiServiceHost?
    val library: LibraryServiceHost?
    val laundry: LaundryServiceHost?
    val utilityPresentation: UtilityPresentation
    val powerHost: PowerServiceHost
    fun goBack()
    fun finishService()
    fun act(action: String)
    fun currentView(): WebView?
    fun openLaundryFavorite(key: FavoriteKey, revision: Int, capturedEpoch: String)
    fun useLaundryNearbyControl(
        action: String, stamp: String, capturedEpoch: String, capturedView: WebView?, capturedRevision: Long,
    )
    fun chooseLaundryNearbyFloor(floor: String, stamp: String, capturedEpoch: String)
    fun openLaundryNearby(key: FavoriteKey, stamp: String, capturedEpoch: String)
}

/**
 * The service panel dispatcher. Ordering is unchanged: native power page, native library, utility
 * readiness, laundry slice, water, then the generic power/ujing/tasks/credentials surface with the
 * dorm picker overlay. Mimi is dispatched by the Activity's Panel before this content.
 */
@Composable
internal fun ServicePanelContent(host: ServicePanelHost) {
    val context = LocalContext.current
    fun finish() = host.finishService()
    val nativePower = host.powerHost.powerNativeFlow
    if (host.module == "power" && nativePower != null) {
        Surface(Modifier.fillMaxSize().background(CampusServiceBackground()),
            color = androidx.compose.ui.graphics.Color.Transparent) {
            PowerNativePage(
                flow = nativePower,
                state = host.powerHost.powerNativeState,
                onOpenOfficialLogin = { host.powerHost.openOfficialSchoolLogin() },
                onBack = { finish() },
            )
        }
        return
    }
    val libraryPage = host.library?.host
    if (host.module == "library" && libraryPage != null) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            LibraryPersonalPage(libraryPage, onBack = { finish() })
        }
        return
    }
    if ((host.module == "water" || host.module == "ujing") && host.utilityPresentation != UtilityPresentation.Ready) {
        Column {
            ServiceHeader(host.module, false, false, { host.goBack() }, {})
            if (host.utilityPresentation == UtilityPresentation.Failed) Glass { Text("服务暂时无法打开，请返回重试。") }
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        return
    }
    if (host.module == "ujing") {
        val slice = host.laundry?.host
        if (slice != null) {
            Surface(
                Modifier.fillMaxSize().background(CampusServiceBackground()),
                color = androidx.compose.ui.graphics.Color.Transparent,
            ) {
                LaundrySliceScreen(slice.state, slice.machine, onBack = { host.goBack() })
            }
            return
        }
    }
    if (host.module == "water") {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            WaterNativePage(onExit = { finish() })
        }
        return
    }
    val snapshot = host.data
    val overview = if (host.module == "power")
        powerOverview(host.powerHost, host.epoch, host.serviceOwner, host.scopeKey) else null
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column {
            ServiceHeader(
                host.module,
                if (host.module == "power") overview?.historyReady == true else snapshot != null,
                host.powerHost.powerDetails,
                { host.goBack() },
                { host.powerHost.onPowerAction("detail") },
            )
            when {
                host.error -> Glass { Text("服务暂时无法打开，请返回重试。") }
                overview != null -> androidx.compose.runtime.key(host.powerHost.powerDetails) {
                    NativePower(
                        display = overview.display,
                        compatibilityBusy = overview.compatibilityBusy,
                        compatibilityIssue = overview.compatibilityIssue,
                        actionsReady = overview.actionsReady,
                        historyReady = overview.historyReady,
                        details = host.powerHost.powerDetails,
                        action = { host.powerHost.onPowerAction(it) },
                    )
                }
                snapshot == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                host.module == "ujing" -> {
                    val originEpoch = host.epoch
                    val originView = host.currentView()
                    val originRevision = NativeExit.gate.revision
                    val latestEpoch = serviceValue(host.scopeKey)
                    if (snapshot.optString("stage") in setOf("favorites", "nearby", "availability") &&
                        !ownsServiceEpoch(originEpoch, latestEpoch, NativeExit.blocked(context))) {
                        Glass { Text("服务会话已变更，请返回重试。") }
                    } else NativeLaundry(snapshot, { host.act(it) },
                        { key, revision -> host.openLaundryFavorite(key, revision, originEpoch) },
                        { floor, stamp -> host.chooseLaundryNearbyFloor(floor, stamp, originEpoch) },
                        { key, stamp -> host.openLaundryNearby(key, stamp, originEpoch) },
                        { action, stamp -> host.useLaundryNearbyControl(
                            action, stamp, originEpoch, originView, originRevision,
                        ) })
                }
                host.module == "tasks" -> LinearProgressIndicator(Modifier.fillMaxWidth())
                host.module == "credentials" -> LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            val directory = host.powerHost.dormDirectory
            val pick = host.powerHost.dormPick
            if (directory != null && pick != null) {
                NativeDormPicker(directory, host.powerHost.dormPickBusy, host.powerHost.dormPickIssue,
                    { host.powerHost.closeDormPick() },
                    fallback = { host.powerHost.fallbackDormPick(pick) },
                    staticLevels = { building -> host.powerHost.staticLevels(building) },
                    loadFloor = { building, floor -> host.powerHost.loadNativeDormFloor(pick, building, floor) },
                    choose = { host.powerHost.onDormChoice(pick, it) })
            }
        }
    }
}
