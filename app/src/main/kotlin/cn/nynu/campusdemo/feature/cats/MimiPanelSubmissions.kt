@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package cn.nynu.campusdemo.feature.cats

import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
internal fun PanelDevice(state: PanelWork, request: MimiPanelRequest) {
    var code by remember { mutableStateOf(state.cache.code) }
    val context = LocalContext.current
    fun read() = state.run { code = request.execute("device", JSONObject()).mimiStr("code").also {
        check(it.isNotBlank()) { "暂时无法读到设备码。" }
    } }
    LaunchedEffect(Unit) { if (code.isBlank()) read() }
    PanelForm {
        PanelHint("投稿、纠错时用于识别这台设备。")
        if (code.isBlank()) PanelButton("重新读取", { read() }, !state.busy, true)
        else {
            PanelHeading(code)
            PanelButton("复制设备码", {
                context.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("设备码", code))
            })
        }
    }
}

private data class PanelCancellation(val id: String, val appeal: Boolean)

@Composable
internal fun PanelConfirm(title: String, description: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(description) },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("保留") } },
        confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp)) { Text(confirm) } })
}

@Composable
internal fun PanelSubmissions(
    state: PanelWork, request: MimiPanelRequest, activity: List<MimiPanelReceipt>,
    changed: (MimiPanelReceipt) -> Unit,
    zoom: (PanelDisplayImage) -> Unit, loadPublicPhoto: suspend (String) -> ImageBitmap?,
    uploadQueue: MimiUploadQueueAccess? = null,
) {
    var deviceOpen by remember { mutableStateOf(false) }
    var photos by remember { mutableStateOf<List<JSONObject>?>(null) }
    var confirm by remember { mutableStateOf<PanelCancellation?>(null) }
    var attempted by remember { mutableStateOf(emptySet<PanelCancellation>()) }
    var queueItems by remember(uploadQueue) { mutableStateOf(uploadQueue?.items.orEmpty()) }
    var seenAccepted by remember(uploadQueue) {
        mutableStateOf(queueItems.filter { it.status == MimiUploadStatus.Accepted }
            .mapNotNull { it.receipt?.photoId }.toSet())
    }
    var acceptedRevision by remember { mutableIntStateOf(0) }
    var refreshRequested by remember { mutableStateOf(false) }
    suspend fun load() { photos = request.execute("catSubmissions", JSONObject()).mimiRequireRows("photos") }
    DisposableEffect(uploadQueue) {
        val activeQueue = uploadQueue
        if (activeQueue == null) {
            queueItems = emptyList()
            onDispose { }
        } else {
            val unobserve = activeQueue.observe { list ->
                queueItems = list
                val accepted = list.filter { it.status == MimiUploadStatus.Accepted }
                    .mapNotNull { it.receipt?.photoId }.toSet()
                val fresh = accepted - seenAccepted
                if (fresh.isNotEmpty()) {
                    seenAccepted = seenAccepted + fresh
                    acceptedRevision += 1
                }
            }
            onDispose { unobserve() }
        }
    }
    LaunchedEffect(Unit) { state.run(quiet = true) { load() } }
    LaunchedEffect(acceptedRevision) { if (acceptedRevision > 0) refreshRequested = true }
    LaunchedEffect(refreshRequested, state.busy) {
        if (refreshRequested && !state.busy) {
            refreshRequested = false
            state.run(quiet = true) { load() }
        }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
        item {
            MimiCard {
                PanelHeading("照片投稿")
                PanelHint("照片通过公审后会出现在公开相册。")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    MimiPill("查看设备码", enabled = !state.busy) { deviceOpen = true }
                    MimiPill("刷新投稿", enabled = !state.busy) {
                        state.run { load(); attempted = attempted.filter { it.appeal }.toSet() }
                    }
                }
            }
        }
        if (queueItems.isNotEmpty()) item {
            val counts = queueItems.groupingBy { it.status }.eachCount()
            MimiCard {
                PanelHeading("上传队列")
                PanelHint("共 ${queueItems.size} 张 · 已受理 ${counts[MimiUploadStatus.Accepted] ?: 0} · " +
                    "上传中 ${counts[MimiUploadStatus.Sending] ?: 0} · 等待 ${counts[MimiUploadStatus.Queued] ?: 0} · " +
                    "失败 ${counts[MimiUploadStatus.Failed] ?: 0} · 待核对 ${counts[MimiUploadStatus.Unconfirmed] ?: 0}")
                if (uploadQueue?.idempotencySupported == false &&
                    queueItems.any { it.status.pending || it.canRetry }) {
                    PanelHint("服务尚未确认幂等能力，待上传内容已暂停，不会自动重发。")
                }
                queueItems.sortedByDescending { it.createdAt }.take(8).forEach { item ->
                    val title = if (item.batchSize > 1) "第 ${item.batchIndex} / ${item.batchSize} 张" else "投稿照片"
                    PanelHeading(title + " · " + item.catName.ifBlank { "照片投稿" })
                    PanelHint(mimiUploadStatusText(item))
                }
            }
        }
        if (photos?.isEmpty() == true) item { PanelEmpty(panelPhotoMark, "还没有提交过照片", "从猫咪档案上传后，可以在这里查看处理状态。") }
        items(photos.orEmpty()) { row ->
            val id = row.mimiStr("photo_id")
            val status = row.mimiStr("status")
            val action = PanelCancellation(id, false)
            val image = PanelDisplayImage(row.mimiStr("thumb"), "投稿照片")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (image.data.isNotEmpty()) PanelPhoto(image, Modifier.size(72.dp).clickable { zoom(image) }, loadPublicPhoto)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PanelHeading(row.mimiStr("cat_name").ifBlank { "照片投稿" })
                    PanelHint(mapOf("pending" to "待公审", "approved" to "已公开", "rejected" to "未通过",
                        "cancelled" to "已撤销")[status] ?: status)
                    PanelHint(row.mimiStr("created_at").replace('T', ' '))
                    if (row.mimiStr("caption").isNotBlank()) Text(row.mimiStr("caption"))
                    if (status == "pending" && panelPhotoId.matches(id)) {
                        PanelButton("撤销投稿", { confirm = action }, !state.busy && action !in attempted, true)
                    }
                }
            }
            HorizontalDivider()
        }
        item { PanelHeading("本机提交记录") }
        if (activity.isEmpty()) item { PanelEmpty(panelInboxMark, "暂无本机提交记录", "这台设备的投稿、投票和纠错回执会出现在这里。") }
        items(activity.take(50)) { receipt ->
            PanelHeading(receipt.catName + " · " + receipt.kind)
            PanelHint(receipt.message)
            val action = PanelCancellation(receipt.ticket, true)
            if (receipt.kind == "信息纠错" && panelTicket.matches(receipt.ticket)) {
                PanelHint("纠错编号：" + receipt.ticket)
                PanelButton("撤销纠错", { confirm = action }, !state.busy && action !in attempted, true)
            }
        }
    }
    if (deviceOpen) {
        val deviceScope = rememberCoroutineScope()
        val deviceState = remember(deviceScope) { PanelWork(deviceScope, state.cache) }
        AlertDialog(
            onDismissRequest = { if (!deviceState.busy) deviceOpen = false },
            title = { Text("设备码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (deviceState.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (deviceState.message.isNotBlank()) PanelHint(deviceState.message)
                    PanelDevice(deviceState, request)
                }
            },
            confirmButton = { TextButton({ deviceOpen = false }, enabled = !deviceState.busy) { Text("关闭") } },
        )
    }
    confirm?.let { action ->
        PanelConfirm(
            if (action.appeal) "撤销纠错？" else "撤销投稿？",
            "撤销后将从公审队列移除，且仅能撤销自己的待审内容。", "确认撤销",
            onDismiss = { confirm = null },
            onConfirm = {
                confirm = null
                state.run {
                    attempted = attempted + action
                    val reply = request.execute(
                        if (action.appeal) "catAppealCancel" else "catCancelSubmission",
                        JSONObject().put(if (action.appeal) "ticket" else "photo_id", action.id),
                    )
                    check(reply.optBoolean("cancelled")) { "撤销未确认，请先核对当前状态。" }
                    val message = if (action.appeal) "已撤销纠错。" else "已撤销投稿。"
                    changed(MimiPanelReceipt("", if (action.appeal) "撤销纠错" else "撤销投稿", message,
                        ticket = action.id.takeIf { action.appeal }.orEmpty(), photoId = action.id.takeUnless { action.appeal }.orEmpty(),
                        effects = if (action.appeal) setOf(MimiReceiptEffect.RevokeTicket) else emptySet()))
                    if (!action.appeal) load()
                    state.message = message
                }
            },
        )
    }
}

/**
 * 面板提交前统一走咪咪投稿压缩策略（与系统选择器入口共用同一实现）：
 * 最长边 1707px、JPEG 1 MiB（Base64 前）、质量 92→55、超限按比例缩小，绝不上传超限图片；
 * 对已符合规则的图片直接复用，避免重复有损压缩。
 */
internal suspend fun panelCompressUpload(data: String): String? = readMimiDataUrlUploadImage(data)

@Composable
internal fun PanelUpload(
    target: MimiNativePanelTarget.Upload, cats: List<MimiPanelCat>, state: PanelWork, request: MimiPanelRequest,
    pickPhoto: ((String?) -> Unit) -> Unit, open: (MimiNativePanelTarget) -> Unit,
    changed: (MimiPanelReceipt) -> Unit, loadPublicPhoto: suspend (String) -> ImageBitmap?,
    pickBatchPhotos: ((List<MimiUploadPhotoDraft>?) -> Unit) -> Unit = {},
    uploadQueue: MimiUploadQueueAccess? = null,
) {
    val known = remember(cats, target.cat) { (cats + target.cat).distinctBy { it.id } }
    if (uploadQueue != null && !target.direct) {
        PanelBatchUpload(target.cat, known, state, pickBatchPhotos, uploadQueue, open)
        return
    }
    val cat = target.cat
    var photo by remember { mutableStateOf("") }
    var multiple by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf(cat.id)) }
    var unknown by remember { mutableStateOf(false) }
    var region by remember { mutableStateOf("东区") }
    var sent by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf(false) }
    val choose = rememberPanelPicker(state, pickPhoto) { photo = it; attempted = false; state.message = "" }
    var choosingCats by remember { mutableStateOf(false) }
    if (choosingCats) {
        MimiCatPicker(known, selected, { choosingCats = false }) {
            selected = it
            choosingCats = false
        }
    }
    val hint = mimiUploadHint(photo.isNotBlank(), multiple, selected.size, unknown)
    PanelForm {
        if (sent) {
            PanelButton("查看我的投稿", { open(MimiNativePanelTarget.Submissions) }, secondary = true)
        } else {
            UploadPhotoTile(photo, choose, !state.busy, loadPublicPhoto)
            MimiCard {
                UploadOptions("照片里的猫咪", listOf("单只", "多只"), if (multiple) "多只" else "单只", !state.busy) {
                    multiple = it == "多只"
                }
                if (multiple) {
                    UploadCatSummary(known, selected, !state.busy) { choosingCats = true }
                    PanelToggle("还有猫咪待确认", unknown, !state.busy) { unknown = it }
                } else {
                    UploadCatLabel(cat)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                UploadOptions("拍摄区域", panelRegions, region, !state.busy) { region = it }
            }
            if (attempted && !state.busy) {
                PanelHint("提交结果未确认，请先核对投稿记录，避免重复提交。")
                PanelButton("查看我的投稿", { open(MimiNativePanelTarget.Submissions) }, secondary = true)
            } else if (hint != null && photo.isNotBlank() && !state.busy) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            PanelButton(if (target.direct) "直接发布" else "提交公审", {
                val selection = selected
                val current = photo
                state.run {
                    val packed = panelCompressUpload(current) ?: error("照片无法读取，请重新选择。")
                    val body = mimiPanelUploadBody(cat, known, selection, multiple, unknown, region, packed, target.direct)
                        ?: error("请选择至少两只猫，或选一只并标记还有猫咪待确认。")
                    attempted = true
                    val reply = request.execute("catUpload", body)
                    val id = reply.mimiStr("photo_id")
                    val status = reply.mimiStr("status")
                    check(panelPhotoId.matches(id) && status in setOf("pending", "approved")) { "服务器没有确认投稿，请先核对投稿列表。" }
                    val message = if (status == "approved") "照片已直接发布。" else "已提交，等待公审。"
                    val primary = known.firstOrNull { it.id == body.mimiStr("cat_id") } ?: cat
                    sent = true
                    photo = ""
                    changed(MimiPanelReceipt(primary.name, "照片投稿", message, catId = primary.id, photoId = id, publicChanged = status == "approved",
                        effects = setOf(MimiReceiptEffect.ArchiveMutation, MimiReceiptEffect.UpsertRecord)))
                    state.message = message
                }
            }, !state.busy && !attempted && hint == null)
        }
    }
}

@Composable
internal fun PanelNote(cat: MimiPanelCat, state: PanelWork, request: MimiPanelRequest, changed: (MimiPanelReceipt) -> Unit) {
    var note by remember { mutableStateOf(cat.description.take(1200)) }
    var attempted by remember { mutableStateOf(false) }
    PanelForm {
        PanelHeading(cat.name)
        PanelHint("修改建议会先进入公审，不会立即覆盖档案。")
        PanelField(note, "建议介绍", 1200, !state.busy && !attempted, true) { note = it }
        PanelButton("提交介绍", {
            state.run {
                attempted = true
                val reply = request.execute("catNote", JSONObject().put("cat_id", cat.id).put("cat_name", cat.name.take(60))
                    .put("text", note.trim()))
                check(reply.mimiStr("status") == "pending" && panelPhotoId.matches(reply.mimiStr("revision_id"))) { "服务器尚未确认，不能重复提交。" }
                state.message = "已提交，等待公审。"
                changed(MimiPanelReceipt(cat.name, "介绍修改", state.message, catId = cat.id,
                    effects = setOf(MimiReceiptEffect.ArchiveMutation, MimiReceiptEffect.UpsertRecord)))
            }
        }, !state.busy && !attempted && panelCatId.matches(cat.id) && note.isNotBlank() && note.trim() != cat.description.trim())
    }
}

@Composable
internal fun PanelAppeal(target: MimiNativePanelTarget.Appeal, state: PanelWork, request: MimiPanelRequest,
    changed: (MimiPanelReceipt) -> Unit) {
    val cat = target.cat
    var reason by remember { mutableStateOf(if (target.photoId == null) "name" else "photo") }
    var name by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf("") }
    var ticket by remember { mutableStateOf("") }
    var attempted by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var cancelSent by remember { mutableStateOf(false) }
    PanelForm {
        if (ticket.isNotBlank()) {
            PanelHeading("纠错编号：$ticket")
            PanelHint("其他审核者确认后才会更新档案。")
            PanelButton("撤销这条纠错", { confirming = true }, !state.busy && !cancelSent, true)
        } else {
            PanelSelect("问题类型", reason, panelReasons, !state.busy && !attempted) { reason = it }
            PanelField(name, "正确名字（可选）", 60, !state.busy && !attempted) { name = it }
            PanelSelect("正确状态（可选）", status, mapOf("" to "保持原状") + panelStatuses, !state.busy && !attempted) { status = it }
            PanelField(detail, "说明", 800, !state.busy && !attempted, true) { detail = it }
            if (target.photoId != null) PanelHint("照片纠错通过后，该照片可从当前档案移除。")
            PanelButton("提交纠错", {
                state.run {
                    attempted = true
                    val reply = request.execute("catAppeal", JSONObject()
                        .put("target_type", if (target.photoId == null) "cat" else "photo")
                        .put("target_id", target.photoId ?: cat.id).put("cat_id", cat.id).put("reason_type", reason)
                        .put("detail", detail.trim()).put("contact", "").put("suggest_name", name.trim()).put("suggest_status", status))
                    ticket = reply.mimiStr("ticket").takeIf(panelTicket::matches) ?: error("没有收到纠错编号，请勿重复提交。")
                    state.message = "纠错已提交公审。"
                    changed(MimiPanelReceipt(cat.name, "信息纠错", state.message, ticket, catId = cat.id, photoId = target.photoId.orEmpty(),
                        effects = setOf(MimiReceiptEffect.UpsertRecord)))
                }
            }, !state.busy && !attempted && panelCatId.matches(cat.id) && (target.photoId == null || panelPhotoId.matches(target.photoId)))
        }
    }
    if (confirming) PanelConfirm("撤销纠错？", "撤销后将从公审队列移除。", "确认撤销",
        onDismiss = { confirming = false }, onConfirm = {
            confirming = false
            state.run {
                cancelSent = true
                val reply = request.execute("catAppealCancel", JSONObject().put("ticket", ticket))
                check(reply.optBoolean("cancelled")) { "未确认撤销，请先核对结果。" }
                state.message = "已撤销纠错。"
                changed(MimiPanelReceipt(cat.name, "撤销纠错", state.message, ticket, catId = cat.id,
                    effects = setOf(MimiReceiptEffect.RevokeTicket)))
                ticket = ""
            }
        })
}
