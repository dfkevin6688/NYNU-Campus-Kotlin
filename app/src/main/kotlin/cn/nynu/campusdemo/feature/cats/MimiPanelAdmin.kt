package cn.nynu.campusdemo.feature.cats

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.Mark

@Composable
internal fun PanelTag(target: MimiNativePanelTarget.Tag, cats: List<MimiPanelCat>, state: PanelWork,
    request: MimiPanelRequest, changed: (MimiPanelReceipt) -> Unit) {
    val available = remember(cats, target) { cats.filter { it.id !in target.existingCats && panelCatId.matches(it.id) &&
        !it.id.startsWith("cat-multi") }.distinctBy { it.id }.associateBy { it.id } }
    var selected by remember { mutableStateOf("") }
    var attempted by remember { mutableStateOf(false) }
    PanelForm {
        PanelHint("补认会进入公审；通过后照片才会加入对应猫咪的相册。")
        PanelSelect("照片里还有", selected, available.mapValues { it.value.name }, !state.busy && !attempted) { selected = it }
        PanelButton("提交补认", {
            val cat = available[selected] ?: return@PanelButton
            state.run {
                attempted = true
                val response = request.execute("catTag", JSONObject().put("photo_id", target.photoId).put("cat_id", cat.id))
                check(panelPhotoId.matches(response.mimiStr("task_id"))) { "未收到公审编号，请勿重复提交。" }
                state.message = "已提交补认，等待公审。"
                changed(MimiPanelReceipt(cat.name, "补认照片", state.message, catId = cat.id, photoId = target.photoId,
                    effects = setOf(MimiReceiptEffect.ArchiveMutation)))
            }
        }, !state.busy && !attempted && selected in available && panelPhotoId.matches(target.photoId))
    }
}

@Composable internal fun PanelAdminMenu(cat: MimiPanelCat, open: (MimiNativePanelTarget) -> Unit) {
    PanelForm {
        PanelButton("编辑名字、状态和介绍", { open(MimiNativePanelTarget.AdminCat(cat)) })
        PanelButton("直接发布照片", { open(MimiNativePanelTarget.Upload(cat, direct = true)) }, secondary = true)
        PanelButton("设置封面", { open(MimiNativePanelTarget.AdminCover(cat)) }, secondary = true)
    }
}

@Composable
internal fun PanelAdminCat(cat: MimiPanelCat?, state: PanelWork, request: MimiPanelRequest, changed: (MimiPanelReceipt) -> Unit) {
    val creation = cat == null
    var name by remember { mutableStateOf(cat?.name.orEmpty().take(60)) }
    var status by remember { mutableStateOf(cat?.status?.let { source ->
        panelStatuses.entries.firstOrNull { it.key == source || it.value == source }?.key
    } ?: if (creation) "campus" else "") }
    var note by remember { mutableStateOf(cat?.description.orEmpty().take(1200)) }
    var touchedNote by remember { mutableStateOf(false) }
    var touchedName by remember { mutableStateOf(false) }
    var touchedStatus by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    PanelForm {
        PanelField(name, "名字", 60, !state.busy && !submitted) { name = it; touchedName = true }
        PanelSelect("档案状态", status, panelStatuses, !state.busy && !submitted) { status = it; touchedStatus = true }
        PanelField(note, "档案介绍（可选）", 1200, !state.busy && !submitted, true) { note = it; touchedNote = true }
        PanelButton(if (creation) "创建档案" else "保存档案", {
            state.run {
                submitted = true
                val body = JSONObject().put("action", if (creation) "create" else "update").apply {
                    if (cat != null) put("cat_id", cat.id)
                    if (creation || touchedName) put("name", name.trim())
                    if (creation || touchedStatus) put("status", status)
                    if (creation || touchedNote) put("note", note.trim())
                }
                val response = request.execute("catAdmin", body)
                val returnedId = response.mimiStr("cat_id")
                check(panelCatId.matches(returnedId) && (cat == null || returnedId == cat.id)) { "未确认档案更新，请先核对目录。" }
                state.message = if (creation) "已创建档案。" else "已保存档案。"
                changed(MimiPanelReceipt(response.mimiStr("name").ifBlank { name }, "档案编辑", state.message, catId = returnedId,
                    effects = setOf(MimiReceiptEffect.ArchiveMutation)))
            }
        }, !state.busy && !submitted && (creation || touchedName || touchedStatus || touchedNote) &&
            (creation || panelCatId.matches(cat?.id.orEmpty())) && (!creation && !touchedName || name.isNotBlank()) &&
            (!creation && !touchedStatus || status in panelStatuses))
    }
}

private data class PanelPhotoIdentity(val cats: Set<String>, val unknown: Boolean, val version: String)

@Composable
internal fun PanelAdminPhoto(target: MimiNativePanelTarget.AdminPhoto, cats: List<MimiPanelCat>, state: PanelWork,
    request: MimiPanelRequest, open: (MimiNativePanelTarget) -> Unit, changed: (MimiPanelReceipt) -> Unit,
    loadPublicPhoto: suspend (String) -> ImageBitmap?,
) {
    val id = target.photoId
    val albumCat = cats.firstOrNull { it.id == target.album }
    val albumLabel = albumCat?.name.orEmpty()
    var baseline by remember { mutableStateOf<PanelPhotoIdentity?>(null) }
    var snapshot by remember { mutableStateOf<PanelPhotoIdentity?>(null) }
    var destructiveExpanded by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf(false) }
    var confirmedDelete by remember { mutableStateOf(false) }
    var deletion by remember { mutableStateOf<Boolean?>(null) } // true means only this album
    fun read() = state.run {
        check(panelPhotoId.matches(id)) { "照片编号不可用。" }
        val result = request.execute("catManageIdentities", JSONObject().put("photo_id", id))
        val ids = result.mimiStrings("cat_ids")
        val version = result.mimiStr("version")
        check(panelVersion.matches(version) && ids.size in 1..8 && ids.all(panelCatId::matches)) { "照片关联读取不完整。" }
        val fresh = PanelPhotoIdentity(ids.toSet(), result.optBoolean("unknown_cats"), version)
        baseline = fresh
        snapshot = fresh
        attempted = false
    }
    LaunchedEffect(Unit) { read() }
    PanelForm {
        if (!confirmedDelete) {
            MimiCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (target.thumbnail.isNotBlank()) {
                        PanelPhoto(PanelDisplayImage(target.thumbnail, "当前照片"),
                            Modifier.size(72.dp), loadPublicPhoto, fit = true)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        PanelHeading("当前照片")
                        if (albumLabel.isNotBlank()) PanelHint("来自 $albumLabel 的相册")
                        else PanelHint("查看这张照片的猫咪关联及管理操作")
                    }
                }
            }

            val current = snapshot
            MimiCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.weight(1f)) { PanelHeading("猫咪关联") }
                    TextButton(onClick = { read() }, enabled = !state.busy,
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("重新读取") }
                }
                if (current == null) {
                    PanelHint(if (state.busy) "正在读取关联…" else "暂未读取到关联，可重新读取。")
                } else {
                    val known = remember(cats, current.cats) {
                        (cats + current.cats.filter { id -> cats.none { it.id == id } }
                            .map { MimiPanelCat(it, it) }).distinctBy { it.id }
                    }
                    AdminPhotoCatChoices(known, baseline?.cats.orEmpty(), current.cats, !state.busy && !attempted) {
                        snapshot = current.copy(cats = it)
                    }
                    HorizontalDivider()
                    PanelToggle("还有猫咪待确认", current.unknown, !state.busy && !attempted) {
                        snapshot = current.copy(unknown = it)
                    }
                    PanelButton("保存关联", {
                        state.run {
                            attempted = true
                            val result = request.execute("catManageIdentities", JSONObject().put("photo_id", id)
                                .put("cat_ids", JSONArray(current.cats.toList())).put("unknown_cats", current.unknown)
                                .put("version", current.version))
                            check(!result.optBoolean("conflict") && result.mimiStrings("cat_ids").toSet() == current.cats) {
                                "关联已变更或未确认。重新读取后再确认修改。"
                            }
                            state.message = "照片关联已更新。"
                            changed(MimiPanelReceipt("", "关联", state.message, catId = target.album.orEmpty(), photoId = id,
                        effects = setOf(MimiReceiptEffect.ArchiveMutation)))
                        }
                    }, !state.busy && !attempted && current.cats.isNotEmpty() && current != baseline)
                }
            }
            val usable = !state.busy && !attempted && panelPhotoId.matches(id)
            if (albumCat != null || panelCatId.matches(target.album.orEmpty())) MimiCard {
                PanelHeading("当前相册")
                if (albumCat != null && panelPhotoId.matches(id)) {
                    AdminPhotoAction("设为档案封面", "只更新当前猫咪的头像", usable) {
                        open(MimiNativePanelTarget.AdminCover(albumCat, source = id))
                    }
                }
                if (panelCatId.matches(target.album.orEmpty())) {
                    HorizontalDivider()
                    AdminPhotoAction("从当前相册移除", "保留照片及其他相册的关联", usable) { deletion = true }
                }
            }
            MimiCard {
                AdminPhotoAction(
                    if (destructiveExpanded) "收起危险操作" else "危险操作",
                    "整张删除会影响所有相册", !state.busy, danger = true,
                ) { destructiveExpanded = !destructiveExpanded }
                if (destructiveExpanded) {
                    HorizontalDivider()
                    AdminPhotoAction("删除整张照片", "同时删除原图，无法通过本页恢复", usable, danger = true) {
                        deletion = false
                    }
                }
            }
        }
    }
    deletion?.let { scoped ->
        PanelConfirm(if (scoped) "从当前相册移除？" else "删除整张照片？",
            if (scoped) "仅移除当前关联，其他猫咪相册的这张照片保留。"
            else "这也会从其他相册移除照片，并删除原图和派生尺寸，无法通过本页恢复。", if (scoped) "确认移除" else "确认删除",
            onDismiss = { deletion = null }, onConfirm = {
                deletion = null
                state.run {
                    attempted = true
                    val body = JSONObject().put("photo_id", id).apply { if (scoped) put("cat_id", target.album) }
                    val reply = request.execute("catDelete", body)
                    check(reply.optBoolean(if (scoped) "removed" else "deleted") && reply.mimiStr("photo_id") == id) {
                        "未确认删除，请先核对相册。"
                    }
                    confirmedDelete = true
                    state.message = if (scoped) "已从当前相册移除。" else "照片已删除。"
                    changed(MimiPanelReceipt("", "照片删除", state.message, catId = target.album.orEmpty(), photoId = id,
                        effects = setOf(MimiReceiptEffect.ArchiveMutation)))
                }
            })
    }
}

@Composable
private fun AdminPhotoCatChoices(
    cats: List<MimiPanelCat>, initial: Set<String>, selected: Set<String>, enabled: Boolean,
    update: (Set<String>) -> Unit,
) {
    var search by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    OutlinedTextField(search, { search = it.take(60) }, Modifier.fillMaxWidth(), enabled = enabled,
        label = { Text("搜索猫咪") }, singleLine = true, shape = RoundedCornerShape(16.dp))
    Text("已选 ${selected.size} / 8 只", style = MaterialTheme.typography.labelLarge,
        color = colors.primary, fontWeight = FontWeight.SemiBold)
    val display = remember(cats, search, initial) {
        val key = search.trim()
        cats.asSequence().filter { panelCatId.matches(it.id) && !it.id.startsWith("cat-multi") }
            .filter { it.name.contains(key, ignoreCase = true) }
            .distinctBy { it.id }.sortedBy { it.id !in initial }.toList()
    }
    if (display.isEmpty()) PanelHint("没有匹配的猫咪。")
    else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 208.dp)) {
        items(display, key = { it.id }) { cat ->
            val picked = cat.id in selected
            Surface(color = if (picked) colors.primaryContainer.copy(alpha = .42f) else colors.surface.copy(alpha = 0f),
                shape = RoundedCornerShape(12.dp)) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    PanelToggle(cat.name, picked, enabled && (picked || selected.size < 8)) { add ->
                        update(if (add) selected + cat.id else selected - cat.id)
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminPhotoAction(title: String, detail: String, enabled: Boolean, danger: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = if (danger) colors.error else colors.primary),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 7.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            PanelHint(detail)
        }
        Mark("M9 5L16 12L9 19", 16.dp)
    }
}

@Composable
internal fun PanelAdminCover(target: MimiNativePanelTarget.AdminCover, state: PanelWork, request: MimiPanelRequest,
    pickPhoto: ((String?) -> Unit) -> Unit, changed: (MimiPanelReceipt) -> Unit, loadPublicPhoto: suspend (String) -> ImageBitmap?) {
    var source by remember { mutableStateOf(target.source?.takeIf(::mimiPanelIsImageData).orEmpty()) }
    var saved by remember { mutableStateOf(false) }
    var x by remember { mutableFloatStateOf(.5f) }
    var y by remember { mutableFloatStateOf(.5f) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val pick = rememberPanelPicker(state, pickPhoto) { source = it; saved = false; x = .5f; y = .5f; zoom = 1f }
    fun readSource() = state.run {
        val photoId = target.source?.takeIf(panelPhotoId::matches) ?: return@run
        val reply = request.execute("catPhoto", JSONObject().put("photo_id", photoId))
        source = reply.mimiStr("image").takeIf(::mimiPanelIsImageData)
            ?: error("没有收到可裁剪的原图，请重新选择照片。")
    }
    LaunchedEffect(target.source) {
        if (source.isEmpty() && panelPhotoId.matches(target.source.orEmpty())) readSource()
    }
    val crop by produceState("", source, x, y, zoom) {
        if (source.isNotBlank()) {
            delay(120)
            value = panelCoverImage(source, x, y, zoom).orEmpty()
        } else value = ""
    }
    PanelForm {
        PanelHint("封面仅应用到当前猫咪档案，保留原相册照片。")
        if (crop.isNotBlank()) {
            PanelPhoto(PanelDisplayImage(crop, "封面裁剪预览"), Modifier.fillMaxWidth().height(200.dp), loadPublicPhoto, true)
            PanelHint("横向位置"); Slider(x, { x = it }, enabled = !state.busy && !saved)
            PanelHint("纵向位置"); Slider(y, { y = it }, enabled = !state.busy && !saved)
            PanelHint("放大"); Slider(zoom, { zoom = it }, valueRange = 1f..3f, enabled = !state.busy && !saved)
        }
        if (source.isBlank() && panelPhotoId.matches(target.source.orEmpty()))
            PanelButton("重读当前照片", { readSource() }, !state.busy, true)
        PanelButton(if (source.isBlank()) "选择封面照片" else "重选照片", pick, !state.busy, true)
        PanelButton("保存封面", {
            val raw = source
            val horizontal = x
            val vertical = y
            val scale = zoom
            state.run {
                val image = panelCoverImage(raw, horizontal, vertical, scale) ?: error("照片无法裁剪，请重新选择。")
                saved = true
                val reply = request.execute("catCover", JSONObject().put("cat_id", target.cat.id).put("image", image))
                check(reply.mimiStr("cat_id") == target.cat.id && reply.mimiStr("cover").isNotBlank()) { "未确认封面更新，请先核对档案。" }
                state.message = "封面已更新。"
                changed(MimiPanelReceipt(target.cat.name, "封面", state.message, catId = target.cat.id,
                    effects = setOf(MimiReceiptEffect.ArchiveMutation)))
            }
        }, !state.busy && !saved && crop.isNotBlank() && panelCatId.matches(target.cat.id))
    }
}
