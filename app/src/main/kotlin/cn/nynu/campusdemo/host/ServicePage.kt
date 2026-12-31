package cn.nynu.campusdemo

import androidx.activity.compose.rememberLauncherForActivityResult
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
import cn.nynu.campusdemo.feature.laundry.LaundryServiceHost
import cn.nynu.campusdemo.feature.library.LibraryServiceHost
import cn.nynu.campusdemo.designsystem.LocalMimiImages
import cn.nynu.campusdemo.designsystem.LocalMimiThumbnailRequest
import cn.nynu.campusdemo.feature.cats.MimiNativeFeaturePanel
import cn.nynu.campusdemo.feature.cats.MimiNativeReply
import cn.nynu.campusdemo.feature.cats.MimiNativeSession
import cn.nynu.campusdemo.feature.cats.MimiServiceHost
import cn.nynu.campusdemo.designsystem.MimiThumbnails
import cn.nynu.campusdemo.feature.cats.MimiViewerActions
import cn.nynu.campusdemo.feature.cats.MimiViewerOriginal
import cn.nynu.campusdemo.feature.cats.NativeCats
import cn.nynu.campusdemo.common.NativeExit
import cn.nynu.campusdemo.feature.power.PowerServiceHost
import cn.nynu.campusdemo.feature.quiz.QuizServiceScreen
import cn.nynu.campusdemo.common.identityPrefs
import cn.nynu.campusdemo.common.saveGalleryPhotoBytes
import cn.nynu.campusdemo.feature.cats.decodeMimiPrivatePhoto
import cn.nynu.campusdemo.feature.cats.allowsCurrentDerivative
import cn.nynu.campusdemo.feature.map.openCampusMapRegion
import cn.nynu.campusdemo.feature.cats.mimiPublicAreaRegion

/**
 * Compose views that belong to a single service family and only read host state / callbacks.
 * They stay in the same package and keep the original composable tree, keys and texts.
 */
@Composable
internal fun ServiceHeader(
    module: String,
    onBack: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton({ onBack() }) { Text("返回") }
        Text(ServiceRegistry.displayName(module), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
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
    val uploadQueue = mimi?.uploadQueue
    val ready = host.actionsReady()
    LaunchedEffect(host, uploadQueue, ready) {
        if (ready) uploadQueue?.followReceipts(host::actionsReady, host::panelReceipt)
    }
    val batchPhotoPicker = rememberLauncherForActivityResult(
        PickGalleryImages(9),
    ) { uris -> mimi?.onBatchPhotoResult(uris) }
    DisposableEffect(mimi, host, batchPhotoPicker) {
        mimi?.attachBatchPickerLauncher {
            runCatching { batchPhotoPicker.launch(Unit) }.isSuccess
        }
        onDispose { mimi?.attachBatchPickerLauncher(null) }
    }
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
    CompositionLocalProvider(LocalMimiImages provides images, LocalMimiThumbnailRequest provides { url ->
        if (host.isActive()) mimi?.thumbnails?.queue(JSONArray().put(url).toString())
    }) {
        Surface(Modifier.fillMaxSize().background(CampusServiceBackground()),
            color = androidx.compose.ui.graphics.Color.Transparent) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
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
                        refreshing = host.refreshing, onUpload = host::startUpload,
                        onOpenSightingsMap = { area -> context.openCampusMapRegion(mimiPublicAreaRegion(area)) },
                        onRequestSightingsMore = host::requestSightingsPage)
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
                        }, onClearCache = { images.evictAll(); host.clearCache() }, cache = host.panelCache,
                        uploadQueue = uploadQueue,
                        pickBatchPhotos = { deliver -> mimi?.pickBatchPhotos(host, target, deliver) })
                }
            }
        }
    }
}

/** Everything the service panel needs from the Activity; no host state is duplicated here. */
internal interface ServicePanelHost {
    val module: String
    val error: Boolean
    val mimi: MimiServiceHost?
    val library: LibraryServiceHost?
    val laundry: LaundryServiceHost?
    val utilityPresentation: UtilityPresentation
    val powerHost: PowerServiceHost
    fun goBack()
    fun finishService()
    val canRetryPower: Boolean
    fun retryPower()
    /** 当前账号 owner；epoch 就绪前为 null，quiz 面板等待后再创建会话作用域。 */
    val quizOwner: String? get() = null
    fun quizAllowed(): Boolean = true
}

/**
 * The service panel dispatcher. Ordering is unchanged: native power page, native library, utility
 * readiness, laundry slice, water, then the loading/error surface. Mimi is dispatched by the
 * Activity's Panel before this content.
 */
@Composable
internal fun ServicePanelContent(host: ServicePanelHost) {
    fun finish() = host.finishService()
    val kind = ServiceRegistry.find(host.module)?.kind
    if (kind == ServiceKind.QUIZ) {
        val owner = host.quizOwner
        if (owner == null) {
            Column(Modifier.fillMaxSize().background(CampusServiceBackground())) {
                ServiceHeader(host.module, host::goBack)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        } else {
            Surface(Modifier.fillMaxSize().background(CampusServiceBackground()),
                color = androidx.compose.ui.graphics.Color.Transparent) {
                QuizServiceScreen(owner = owner, allowed = { host.quizAllowed() }, onExit = { finish() })
            }
        }
        return
    }
    val nativePower = host.powerHost.powerNativeFlow
    if (kind == ServiceKind.POWER && nativePower != null) {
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
    if (kind == ServiceKind.POWER) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            CampusServiceBar("宿舍电量", onBack = host::goBack)
            if (host.error) Glass {
                Text("宿舍电量暂时无法打开", color = MaterialTheme.colorScheme.error)
                if (host.canRetryPower) {
                    TextButton(onClick = host::retryPower, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("重试")
                    }
                } else Text("请返回后重新打开")
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        return
    }
    val libraryPage = host.library?.host
    if (kind == ServiceKind.LIBRARY && libraryPage != null) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            LibraryPersonalPage(libraryPage, onBack = { finish() })
        }
        return
    }
    if ((kind == ServiceKind.WATER || kind == ServiceKind.LAUNDRY) && host.utilityPresentation != UtilityPresentation.Ready) {
        Column {
            ServiceHeader(host.module, host::goBack)
            if (host.utilityPresentation == UtilityPresentation.Failed) Glass { Text("服务暂时无法打开，请返回重试。") }
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        return
    }
    if (kind == ServiceKind.LAUNDRY) {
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
    if (kind == ServiceKind.WATER) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            WaterNativePage(onExit = { finish() })
        }
        return
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column {
            ServiceHeader(host.module, host::goBack)
            if (host.error) Glass { Text("服务暂时无法打开，请返回重试。") }
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
