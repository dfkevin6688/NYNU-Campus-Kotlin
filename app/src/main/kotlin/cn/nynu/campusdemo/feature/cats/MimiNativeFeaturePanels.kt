package cn.nynu.campusdemo.feature.cats

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.nynu.campusdemo.Mark

@Composable
internal fun MimiNativeFeaturePanel(
    target: MimiNativePanelTarget,
    cats: List<MimiPanelCat>,
    isAdmin: Boolean,
    request: MimiPanelRequest,
    pickPhoto: ((String?) -> Unit) -> Unit,
    close: () -> Unit,
    onOpen: ((MimiNativePanelTarget) -> Unit)? = null,
    onChanged: (MimiPanelReceipt) -> Unit = {},
    activity: List<MimiPanelReceipt> = emptyList(),
    loadPublicPhoto: suspend (String) -> ImageBitmap? = { null },
    onClearCache: (() -> Unit)? = null,
    cache: MimiPanelCache? = null,
    uploadQueue: MimiUploadQueueAccess? = null,
    pickBatchPhotos: ((List<MimiUploadPhotoDraft>?) -> Unit) -> Unit = {},
) = key(target) {
    val scope = rememberCoroutineScope()
    val state = remember(scope, cache) { PanelWork(scope, cache ?: MimiPanelCache()) }
    var localTarget by remember { mutableStateOf(target) }
    var zoom by remember { mutableStateOf<PanelDisplayImage?>(null) }
    val current = localTarget
    val open = onOpen ?: { next: MimiNativePanelTarget -> localTarget = next; state.message = "" }
    val leave: () -> Unit = {
        if (!state.busy || state.silent) {
            if (current == target) close()
            else { localTarget = target; state.message = "" }
        }
    }
    val workspace = mimiUsesWorkspace(current)
    val panelContent: @Composable ColumnScope.() -> Unit = {
        if (state.busy && !state.silent) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 5.dp))
        if (state.message.isNotBlank()) {
            val palette = MaterialTheme.colorScheme
            Surface(shape = RoundedCornerShape(14.dp), color = if (state.failed) palette.errorContainer else palette.primaryContainer) {
                Text(state.message, Modifier.fillMaxWidth().padding(10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (state.failed) palette.onErrorContainer else palette.onPrimaryContainer,
                    style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(8.dp))
        }
        key(current) {
            if (!isAdmin && current.requiresAdmin()) PanelHint("此操作需要有效的管理员权限。")
            else when (current) {
                MimiNativePanelTarget.Ranking -> PanelRanking(null, cats, state, request, onChanged)
                MimiNativePanelTarget.Submissions -> PanelSubmissions(state, request, activity, onChanged, { zoom = it }, loadPublicPhoto, uploadQueue)
                MimiNativePanelTarget.Review -> Unit // Review uses its own two-level header below.
                MimiNativePanelTarget.Device -> PanelDevice(state, request)
                MimiNativePanelTarget.More -> PanelMore(isAdmin, open, onClearCache)
                MimiNativePanelTarget.About -> PanelAbout()
                is MimiNativePanelTarget.Vote -> PanelRanking(current.cat, cats, state, request, onChanged)
                is MimiNativePanelTarget.Upload -> PanelUpload(current, cats, state, request, pickPhoto, open, onChanged, loadPublicPhoto,
                    pickBatchPhotos = pickBatchPhotos, uploadQueue = uploadQueue)
                is MimiNativePanelTarget.Note -> PanelNote(current.cat, state, request, onChanged)
                is MimiNativePanelTarget.Appeal -> PanelAppeal(current, state, request, onChanged)
                is MimiNativePanelTarget.Tag -> PanelTag(current, cats, state, request, onChanged)
                is MimiNativePanelTarget.AdminMenu -> PanelAdminMenu(current.cat, open)
                is MimiNativePanelTarget.AdminCat -> PanelAdminCat(current.cat, state, request, onChanged)
                is MimiNativePanelTarget.AdminPhoto -> PanelAdminPhoto(current, cats, state, request, open, onChanged, loadPublicPhoto)
                is MimiNativePanelTarget.AdminCover -> PanelAdminCover(current, state, request, pickPhoto, onChanged, loadPublicPhoto)
            }
        }
    }
    if (current == MimiNativePanelTarget.Review) {
        PanelReview(state, request, onChanged, { zoom = it }, loadPublicPhoto, close = leave)
    } else if (workspace) {
        BackHandler { leave() }
        Column(Modifier.fillMaxSize().background(MimiBackground()).safeDrawingPadding().imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(onClick = leave, enabled = !state.busy || state.silent,
                    modifier = Modifier.size(48.dp).semantics { contentDescription = "返回" }) {
                    Mark(mimiBackIcon, 21.dp, MaterialTheme.colorScheme.primary)
                }
                Text(current.label(), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold)
            }
            Column(Modifier.widthIn(max = 580.dp).fillMaxWidth().weight(1f).padding(horizontal = 16.dp),
                content = panelContent)
        }
    } else Dialog(onDismissRequest = leave, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
            val dialogHeight = maxHeight * .82f
            Surface(Modifier.widthIn(max = 500.dp).fillMaxWidth().heightIn(max = dialogHeight).imePadding(),
                shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(current.label(), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold)
                        TextButton(onClick = leave, enabled = !state.busy || state.silent, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(if (current == target) "关闭" else "返回")
                        }
                    }
                    panelContent()
                }
            }
        }
    }
    zoom?.let { item ->
        Dialog(onDismissRequest = { zoom = null }) {
            Surface(shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PanelPhoto(item, Modifier.fillMaxWidth().aspectRatio(1f), loadPublicPhoto, fit = true)
                    PanelButton("返回", { zoom = null }, secondary = true)
                }
            }
        }
    }
}
