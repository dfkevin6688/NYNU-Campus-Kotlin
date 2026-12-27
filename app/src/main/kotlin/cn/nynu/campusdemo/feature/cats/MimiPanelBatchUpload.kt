package cn.nynu.campusdemo

import android.Manifest
import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.nynu.campusdemo.feature.map.CampusMapActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 地图手选点视为约 10 米的点位精度，仅用于客户端分区建议。 */
private const val MAP_PICK_ACCURACY_METERS = 10.0

private val uploadPhotoAreaLabels = linkedMapOf(
    "inherit" to "沿用批次区域",
    "none" to "不填写区域",
    "east" to "东区",
    "central" to "中区",
    "west" to "西区",
)

internal fun mimiUploadStatusText(item: MimiQueuedUpload): String = when (item.status) {
    MimiUploadStatus.Queued -> if (item.attempts == 0) "等待网络上传" else "等待按原提交核对"
    MimiUploadStatus.Sending -> "正在上传"
    MimiUploadStatus.Backoff -> if (item.mayHaveCommitted) "正在核对原提交，稍后按原键重试" else "稍后自动重试"
    MimiUploadStatus.Failed -> when (item.issue) {
        MimiUploadIssue.Forbidden -> "没有上传权限"
        MimiUploadIssue.InvalidPhoto -> "照片无效，需要重新选择"
        MimiUploadIssue.Conflict -> "提交内容冲突，需要重新选择"
        MimiUploadIssue.SourceChanged -> "服务源已变化，已停止自动重发"
        MimiUploadIssue.RateLimited, MimiUploadIssue.TemporarilyUnavailable -> "暂时失败，可按原提交重试"
        MimiUploadIssue.Network -> "网络未确认，可按原提交核对"
        MimiUploadIssue.Unconfirmed -> "结果待核对，请查看我的投稿"
        else -> "提交被拒绝"
    }
    MimiUploadStatus.Unconfirmed -> "结果待核对，请查看我的投稿"
    MimiUploadStatus.Accepted -> if (item.receipt?.status == "approved") "已直接公开" else "已受理，等待公审"
    MimiUploadStatus.Cancelled -> "已取消"
    MimiUploadStatus.Expired -> "恢复时间已过"
}

@Composable
internal fun PanelBatchUpload(
    cat: MimiPanelCat,
    known: List<MimiPanelCat>,
    state: PanelWork,
    pickPhotos: ((List<MimiUploadPhotoDraft>?) -> Unit) -> Unit,
    queue: MimiUploadQueueAccess,
    open: (MimiNativePanelTarget) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val locationReader = remember(context) { MimiBatchLocationReader(context) }
    var photos by remember(queue) { mutableStateOf(emptyList<MimiUploadPhotoDraft>()) }
    var selected by remember(queue, cat.id) { mutableStateOf(setOf(cat.id)) }
    var unknown by remember(queue) { mutableStateOf(false) }
    var areaMode by remember(queue) { mutableStateOf("auto") }
    var manualAreaChoice by remember(queue) { mutableStateOf("none") }
    var batchCapturedAt by remember(queue) { mutableStateOf<String?>(null) }
    var batchLocation by remember(queue) { mutableStateOf<MimiUploadGps?>(null) }
    var choosingCats by remember(queue) { mutableStateOf(false) }
    var editingPhoto by remember(queue) { mutableIntStateOf(-1) }
    var editingArea by remember(queue) { mutableIntStateOf(-1) }
    var queueItems by remember(queue) { mutableStateOf(queue.items) }
    var positionConsent by remember(queue) { mutableStateOf<Boolean?>(null) }
    var locationLoading by remember(queue) { mutableStateOf(false) }
    var locationMessage by remember(queue) { mutableStateOf("") }
    var pickedOnMap by remember(queue) { mutableStateOf(false) }
    var submitting by remember(queue) { mutableStateOf(false) }
    val submitScope = rememberCoroutineScope()
    val supported = queue.idempotencySupported
    val photosHaveExifLocation = remember(photos) { photos.any { it.capture.gps != null } }
    // 带 EXIF 位置的照片只允许用照片位置或地图选点；切走/清除设备当前位置，避免覆盖照片 EXIF。
    LaunchedEffect(photosHaveExifLocation) {
        if (photosHaveExifLocation && !pickedOnMap) {
            batchLocation = null
            positionConsent = null
            locationMessage = ""
        }
    }
    val areaSuggestion = remember(photos, batchLocation) {
        if (batchLocation != null) {
            mimiUploadSuggestArea(batchLocation)
        } else {
            mimiUploadBatchAdvice(photos.map { photo ->
                MimiUploadAreaEvidence(photo.capture.gps, mimiUploadSuggestArea(photo.capture.gps))
            }).suggested
        }
    }
    val manualAreaLabels = MimiUploadArea.entries.map { it.label } + "不填写"
    fun manualAreaCode(label: String) = MimiUploadArea.entries.firstOrNull { it.label == label }?.code ?: "none"
    fun manualAreaLabel(code: String) = MimiUploadArea.fromCode(code)?.label ?: "不填写"
    val effectiveBatchArea = if (areaMode == "manual") MimiUploadArea.fromCode(manualAreaChoice) else areaSuggestion
    // 自动模式无法判断区域时退化到手动选区；未手动选区前不允许提交。
    val requiresManualArea = areaMode == "auto" && areaSuggestion == null

    DisposableEffect(queue) {
        val unobserve = queue.observe { queueItems = it }
        onDispose { unobserve() }
    }
    DisposableEffect(locationReader, lifecycleOwner, queue) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                locationReader.cancel()
                locationLoading = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            locationReader.cancel()
        }
    }
    if (choosingCats) {
        MimiCatPicker(known, selected, { choosingCats = false }) {
            selected = it
            choosingCats = false
        }
    }
    if (editingPhoto in photos.indices) {
        val photoIndex = editingPhoto
        val initial = photos[photoIndex].cats ?: selected
        MimiCatPicker(known, initial, { editingPhoto = -1 }) { ids ->
            photos = photos.toMutableList().also { it[photoIndex] = it[photoIndex].copy(cats = ids) }
            editingPhoto = -1
        }
    }

    fun configuredPhotos(): List<MimiUploadPhotoDraft> = photos.map { photo ->
        photo.copy(capture = mimiUploadCaptureWithBatchSettings(photo.capture, batchCapturedAt, batchLocation))
    }

    fun submit(includeLocation: Boolean) {
        if (submitting) return
        val drafts = configuredPhotos()
        val selectedNow = selected
        val names = known.associate { it.id to it.name }
        val unknownNow = unknown
        val areaNow = effectiveBatchArea
        submitting = true
        submitScope.launch {
            val result = withContext(Dispatchers.IO) {
                val deferred = CompletableDeferred<MimiUploadEnqueueResult>()
                try {
                    queue.enqueue(drafts, selectedNow, names, unknownNow, areaNow, includeLocation) {
                        deferred.complete(it)
                    }
                } catch (failure: Exception) {
                    deferred.complete(
                        MimiUploadEnqueueResult.Rejected(
                            failure.message?.take(120)?.takeIf(String::isNotBlank) ?: "无法读取照片队列。",
                        ),
                    )
                }
                deferred.await()
            }
            submitting = false
            state.message = result.message
            if (result is MimiUploadEnqueueResult.Enqueued) {
                photos = emptyList()
                batchCapturedAt = null
                batchLocation = null
                areaMode = "auto"
                manualAreaChoice = "none"
                positionConsent = null
                locationMessage = ""
                pickedOnMap = false
            }
        }
    }

    fun acquireCurrentLocation() {
        locationLoading = true
        locationReader.request { location ->
            locationLoading = false
            val gps = location?.let {
                val accuracyMeters = if (it.hasAccuracy()) it.accuracy.toDouble() else null
                MimiUploadGps.read(
                    it.latitude,
                    it.longitude,
                    accuracyMeters,
                )
            }
            if (gps == null) {
                batchLocation = null
                positionConsent = null
                locationMessage = if (!locationReader.isLocationEnabled()) {
                    "系统定位服务未开启。请开启定位后重试，或手动选择区域并不带坐标投稿。"
                } else {
                    "未取得当前位置。仍可按各张 EXIF 投稿，或手动选择区域并不带坐标投稿。"
                }
            } else {
                batchLocation = gps
                pickedOnMap = false
                locationMessage = ""
            }
        }
    }

    val locationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissions ->
        when {
            permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true -> acquireCurrentLocation()
            permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true -> {
                locationMessage = "系统仅授权大致位置。为避免误判分区，本批未应用坐标，仍可不带坐标投稿。"
            }
            else -> locationMessage = "定位权限未授予。本批可继续不带坐标投稿。"
        }
    }

    fun requestCurrentLocation() {
        val fineGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (fineGranted) acquireCurrentLocation() else locationPermission.launch(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        )
    }

    val mapPickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val lat = data?.getDoubleExtra(CampusMapActivity.RESULT_LAT, Double.NaN)
            val lon = data?.getDoubleExtra(CampusMapActivity.RESULT_LON, Double.NaN)
            if (lat != null && lon != null && lat.isFinite() && lon.isFinite()) {
                var gps = MimiUploadGps.read(lat, lon, MAP_PICK_ACCURACY_METERS)
                if (gps != null) {
                    batchLocation = gps
                    pickedOnMap = true
                        locationMessage = ""
                }
            }
        }
    }

    fun openMapPicker() {
        val initial = batchLocation ?: photos.firstNotNullOfOrNull { it.capture.gps }
        val intent = Intent(context, CampusMapActivity::class.java)
            .putExtra(CampusMapActivity.EXTRA_PICK_LOCATION, true)
        if (initial != null) {
            intent.putExtra(CampusMapActivity.EXTRA_PICK_LAT, initial.latitude)
            intent.putExtra(CampusMapActivity.EXTRA_PICK_LON, initial.longitude)
        }
        runCatching { mapPickLauncher.launch(intent) }
    }

    fun chooseBatchCaptureTime() {
        val initial = batchCapturedAt?.let { value ->
            runCatching { OffsetDateTime.parse(value).toLocalDateTime() }.getOrNull()
        } ?: LocalDateTime.now()
        DatePickerDialog(context, { _, year, month, day ->
            TimePickerDialog(context, { _, hour, minute ->
                batchCapturedAt = mimiUploadManualCapturedAt(
                    LocalDateTime.of(year, month + 1, day, hour, minute), ZoneId.systemDefault(),
                )
            }, initial.hour, initial.minute, true).show()
        }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }

    val submittedPhotos = configuredPhotos()
    val hasCoordinates = submittedPhotos.any { it.capture.gps != null }
    val visibleBatches = mimiUploadBatchesForDisplay(queueItems)
    val latestQueueRows = visibleBatches.flatten()

    PanelForm {
        PanelHeading("照片投稿")
        PanelHint("一次选 1–9 张；猫咪、拍摄时间与区域按批设置。")
        PanelButton(
            if (photos.isEmpty()) "选择照片（1–9 张）" else "继续添加照片（还可选 ${MIMI_BATCH_MAX_PHOTOS - photos.size} 张）",
            {
                pickPhotos { result ->
                    if (result != null && result.isNotEmpty()) {
                        val room = MIMI_BATCH_MAX_PHOTOS - photos.size
                        if (result.size > room) {
                            state.warn("一次最多选择 9 张照片，已保留前 $room 张。")
                            if (room > 0) photos = photos + result.take(room)
                        } else {
                            photos = photos + result
                            state.message = ""
                        }
                        positionConsent = null
                    }
                }
            },
            !state.busy && photos.size < MIMI_BATCH_MAX_PHOTOS,
        )
        if (!supported) {
            PanelHint("当前会话尚未确认逐张幂等能力，队列已暂停，不会自动重发。")
        }
        if (photos.isNotEmpty()) {
            MimiCard(spacing = 8.dp, padding = 12.dp) {
                PanelHeading("本批设置")
                UploadCatSummary(known, selected, !state.busy) { choosingCats = true }
                PanelToggle("还有猫咪待确认", unknown, !state.busy) { unknown = it }
                UploadOptions("图片定位", listOf("自动", "手动"), if (areaMode == "auto") "自动" else "手动", !state.busy) { mode ->
                    if (mode == "自动") {
                        areaMode = "auto"
                    } else {
                        areaMode = "manual"
                        batchLocation = null
                        pickedOnMap = false
                        positionConsent = null
                        locationMessage = ""
                    }
                }
                if (areaMode == "auto") {
                    // 带 EXIF 位置的照片：关闭“使用当前位置”，只允许照片 EXIF 或地图选点；
                    // 没有 EXIF 位置时才提供“获取当前位置”。
                    val hasPositionEvidence = batchLocation != null || photosHaveExifLocation
                    if (!photosHaveExifLocation) {
                        // 获取定位期间不增删任何行或控件（不闪烁），仅改固定高度按钮的文案。
                        PanelButton(
                            when {
                                locationLoading -> "正在获取当前位置…"
                                batchLocation == null -> "获取当前位置"
                                else -> "重新获取当前位置"
                            },
                            { requestCurrentLocation() },
                            enabled = !state.busy && !locationLoading,
                            secondary = true,
                        )
                    }
                    if (hasPositionEvidence) {
                        PanelButton(
                            if (pickedOnMap) "在地图上重新选点" else "在地图上选点（可微调）",
                            { openMapPicker() },
                            enabled = !state.busy && !locationLoading,
                            secondary = true,
                        )
                    }
                    batchLocation?.let { gps ->
                        if (pickedOnMap) {
                            PanelHint("已在地图上选点 · 应用于本批 ${photos.size} 张（可重新选点微调）")
                        } else {
                            val accuracy = gps.accuracyMeters?.let { "精度约 ±${String.format(Locale.ROOT, "%.1f", it)} 米" }
                                ?: "设备未提供精度"
                            PanelHint("已获取当前位置 · $accuracy · 应用于本批 ${photos.size} 张")
                        }
                    }
                    if (locationMessage.isNotBlank()) PanelHint(locationMessage)
                    val suggestion = areaSuggestion
                    if (suggestion != null && hasPositionEvidence) {
                        val basis = when {
                            pickedOnMap -> "地图选点"
                            batchLocation != null -> "当前定位"
                            else -> "照片 EXIF"
                        }
                        PanelHint("自动判断区域：${suggestion.label}（依据$basis）")
                    } else if (hasPositionEvidence) {
                        PanelHint("定位或照片 EXIF 位置靠近分区边界，可点「在地图上选点」微调，或直接选择区位：")
                    }
                    if (suggestion == null) {
                        UploadOptions("选择区位", manualAreaLabels, manualAreaLabel(manualAreaChoice), !state.busy) { label ->
                            manualAreaChoice = manualAreaCode(label)
                            areaMode = "manual"
                        }
                    }
                } else {
                    UploadOptions("选择区位", manualAreaLabels, manualAreaLabel(manualAreaChoice), !state.busy) { label ->
                        manualAreaChoice = manualAreaCode(label)
                    }
                    PanelHint("手动：所选区位精确到区，应用于本批全部照片。")
                }
                UploadOptions("拍摄时间", listOf("自动获取图片", "手动写"),
                    if (batchCapturedAt == null) "自动获取图片" else "手动写", !state.busy) { mode ->
                    if (mode == "手动写") chooseBatchCaptureTime() else batchCapturedAt = null
                }
                val selectedBatchTime = batchCapturedAt
                if (selectedBatchTime == null) {
                    PanelHint("自动获取图片：逐张读取照片自带时间，没有则留空。")
                } else {
                    val shownTime = runCatching {
                        OffsetDateTime.parse(selectedBatchTime)
                            .format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm XXX", Locale.ROOT))
                    }.getOrDefault(selectedBatchTime)
                    PanelHint("手动写：本批统一使用 $shownTime")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MimiPill("重新填写时间", enabled = !state.busy) { chooseBatchCaptureTime() }
                        MimiPill("恢复自动获取", enabled = !state.busy) { batchCapturedAt = null }
                    }
                }
            }
            photos.forEachIndexed { index, photo ->
                val catHint = if (photo.cats == null) "沿用本批猫咪" else "猫咪已单独调整"
                val areaHint = when {
                    photo.area.overridesBatch && photo.area.area == null -> "区域不填写"
                    photo.area.overridesBatch -> "区域${photo.area.area?.label ?: "手动选择"}"
                    effectiveBatchArea != null -> "区域本批${effectiveBatchArea.label}"
                    else -> "区域本批不填写"
                }
                MimiCard(spacing = 8.dp, padding = 10.dp) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        PanelPhoto(
                            PanelDisplayImage(photo.imageData, "投稿照片 ${index + 1}"),
                            Modifier.size(52.dp),
                            { null },
                            fit = true,
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("照片 ${index + 1} / ${photos.size}", style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold)
                            Text("$catHint · $areaHint", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val exifParts = buildList {
                                if (photo.capture.capturedAt != null) add("拍摄时间")
                                if (photo.capture.gps != null) add("位置")
                            }
                            if (exifParts.isNotEmpty()) {
                                Text("已读取照片 EXIF：${exifParts.joinToString("、")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        CampusAnchoredOverflow("照片 ${index + 1} 操作") { close ->
                            DropdownMenuItem(
                                text = { Text("调整关联猫咪") },
                                onClick = { close(); editingPhoto = index },
                                enabled = !state.busy,
                            )
                            DropdownMenuItem(
                                text = { Text("调整区域") },
                                onClick = { close(); editingArea = if (editingArea == index) -1 else index },
                                enabled = !state.busy,
                            )
                            DropdownMenuItem(
                                text = { Text("移除照片") },
                                onClick = {
                                    close()
                                    photos = photos.filterIndexed { photoIndex, _ -> photoIndex != index }
                                    editingArea = -1
                                    positionConsent = null
                                },
                                enabled = !state.busy,
                            )
                        }
                    }
                    if (editingArea == index) {
                        val currentArea = when {
                            !photo.area.overridesBatch -> "inherit"
                            photo.area.area == null -> "none"
                            else -> photo.area.area.code
                        }
                        PanelSelect("单张区域覆盖", currentArea, uploadPhotoAreaLabels, !state.busy) { choice ->
                            val next = when (choice) {
                                "inherit" -> MimiUploadAreaChoice()
                                "none" -> MimiUploadAreaChoice(overridesBatch = true)
                                else -> MimiUploadAreaChoice(true, MimiUploadArea.fromCode(choice))
                            }
                            photos = photos.toMutableList().also { it[index] = photo.copy(area = next) }
                        }
                    }
                }
            }
            val canSubmit = !state.busy && !submitting && supported && selected.isNotEmpty() && !requiresManualArea
            if (!canSubmit) {
                val blockedReason = when {
                    !supported -> "服务端尚未确认逐张幂等能力，暂不能批量上传。"
                    submitting -> "正在加入上传队列，请稍候。"
                    state.busy -> "正在处理上一项操作，完成后即可提交。"
                    selected.isEmpty() -> "请先选择本批照片对应的猫咪。"
                    requiresManualArea -> "无法自动判断区域，请先在「图片定位」里选择区位（东区 / 中区 / 西区 / 不填写）。"
                    else -> null
                }
                if (blockedReason != null) PanelHint("暂不能提交：$blockedReason")
            }
            PanelButton("一次提交 ${photos.size} 张", {
                when {
                    !supported -> state.warn("服务尚未确认逐张幂等能力，暂不能批量上传。")
                    requiresManualArea -> state.warn("无法自动判断区域，请手动选择东区、中区或西区（或不填写区域）。")
                    // 保留原有发图流程；手动选区 / 不填写区域时不附带精确坐标。
                    else -> submit(mimiUploadIncludeExactLocation(areaMode, hasCoordinates))
                }
            }, enabled = canSubmit)
            PanelButton("查看我的投稿", { open(MimiNativePanelTarget.Submissions) }, secondary = true)
        }

        if (queueItems.isNotEmpty()) {
            PanelHeading("上传队列")
            if (!supported && queueItems.any { it.status.pending || it.canRetry }) {
                PanelHint("服务幂等能力未确认或已失效，待上传内容已暂停。")
            }
            visibleBatches.forEach { batch ->
                MimiCard(spacing = 8.dp, padding = 12.dp) {
                    val total = batch.maxOfOrNull { it.batchSize } ?: batch.size
                    PanelHeading(if (total > 1) "本批 $total 张" else "单张投稿")
                    PanelHint(mimiUploadBatchProgressText(batch, total))
                    batch.sortedBy { it.batchIndex }.forEach { item ->
                        val photoCats = (listOf(item.catId) + item.marks).mapNotNull { id ->
                            known.firstOrNull { it.id == id }?.name
                                ?: if (id == item.catId) item.catName.ifBlank { cat.name } else null
                        }
                        val attempts = if (item.attempts > 0 &&
                            item.status in setOf(MimiUploadStatus.Backoff, MimiUploadStatus.Failed)) {
                            " · 已尝试 ${item.attempts} 次"
                        } else ""
                        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("照片 ${item.batchIndex} / ${item.batchSize}", style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold)
                                if (photoCats.isNotEmpty()) PanelHint(photoCats.joinToString("、"))
                                MimiUploadQueueStatus(item, attempts)
                                if (item.unknownCats) PanelHint("还有猫咪待确认")
                            }
                            when {
                                item.receipt != null -> TextButton(onClick = { queue.acknowledge(item.id) }) { Text("收起") }
                                item.canRetry -> TextButton(
                                    onClick = { queue.retry(item.id) }, enabled = supported && !state.busy,
                                ) { Text("原提交重试") }
                                item.status == MimiUploadStatus.Unconfirmed -> TextButton(
                                    onClick = { open(MimiNativePanelTarget.Submissions) },
                                ) { Text("查看投稿") }
                                item.status.pending -> TextButton(onClick = { queue.cancel(item.id) }) { Text("取消") }
                                !item.retainsPhoto -> TextButton(onClick = { queue.acknowledge(item.id) }) { Text("收起") }
                            }
                        }
                    }
                }
            }
            if (queueItems.size > latestQueueRows.size) PanelHint("显示最近 ${latestQueueRows.size} 张，较早记录仍保存在本机队列中。")
        }
    }
}

private fun mimiUploadBatchProgressText(items: List<MimiQueuedUpload>, total: Int): String {
    val accepted = items.count { it.status == MimiUploadStatus.Accepted }
    val sending = items.count { it.status == MimiUploadStatus.Sending }
    val waiting = items.count { it.status == MimiUploadStatus.Queued || it.status == MimiUploadStatus.Backoff }
    val failed = items.count { it.status == MimiUploadStatus.Failed }
    val unconfirmed = items.count { it.status == MimiUploadStatus.Unconfirmed }
    val cancelled = items.count { it.status == MimiUploadStatus.Cancelled }
    val expired = items.count { it.status == MimiUploadStatus.Expired }
    return buildList {
        add("当前记录 ${items.size} / $total 张")
        if (accepted > 0) add("已受理 $accepted")
        if (sending > 0) add("上传中 $sending")
        if (waiting > 0) add("等待 $waiting")
        if (failed > 0) add("失败 $failed")
        if (unconfirmed > 0) add("待核对 $unconfirmed")
        if (cancelled > 0) add("已取消 $cancelled")
        if (expired > 0) add("恢复过期 $expired")
    }.joinToString(" · ")
}

@Composable
private fun MimiUploadQueueStatus(item: MimiQueuedUpload, attempts: String) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = when (item.status) {
        MimiUploadStatus.Accepted -> colors.primaryContainer to colors.onPrimaryContainer
        MimiUploadStatus.Queued, MimiUploadStatus.Sending, MimiUploadStatus.Backoff ->
            colors.secondaryContainer to colors.onSecondaryContainer
        MimiUploadStatus.Unconfirmed -> colors.tertiaryContainer to colors.onTertiaryContainer
        MimiUploadStatus.Failed -> colors.errorContainer to colors.onErrorContainer
        MimiUploadStatus.Cancelled, MimiUploadStatus.Expired -> colors.surfaceContainerHigh to colors.onSurfaceVariant
    }
    Surface(color = container, contentColor = content, shape = RoundedCornerShape(50)) {
        Text(
            mimiUploadStatusText(item) + attempts,
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}
