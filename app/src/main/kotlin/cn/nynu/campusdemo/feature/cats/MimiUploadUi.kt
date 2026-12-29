package cn.nynu.campusdemo.feature.cats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.nynu.campusdemo.designsystem.CatImage
import cn.nynu.campusdemo.Mark

@Composable
internal fun UploadCatLabel(cat: MimiPanelCat, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CatImage(cat.photoKey, Modifier.size(36.dp).clip(CircleShape))
        Text(cat.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        panelStatuses[cat.status]?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A null selection starts a new submission. For a group, edit a draft until the user confirms. */
@Composable
internal fun MimiCatPicker(
    cats: List<MimiPanelCat>, initial: Set<String>?, onDismiss: () -> Unit, confirm: (Set<String>) -> Unit,
) {
    var search by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf(initial.orEmpty()) }
    val choices = remember(cats, initial, search) {
        mimiUploadCandidates(cats, search).sortedBy { it.id !in initial.orEmpty() }
    }
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 540.dp).fillMaxWidth().padding(12.dp).imePadding().fillMaxHeight(.88f),
            shape = RoundedCornerShape(24.dp), color = colors.surface) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (initial == null) "选择投稿的猫咪" else "已选 ${draft.size} / 8 只",
                        Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    TextButton(onDismiss) { Text("取消") }
                    if (initial != null) {
                        Button({ confirm(draft) }, enabled = draft.isNotEmpty()) { Text("完成") }
                    }
                }
                MimiSearch(search, "搜索名字或别名") { search = it.take(60) }
                if (choices.isEmpty()) PanelHint("没有找到猫咪，换个名字试试")
                key(search) {
                    LazyColumn(Modifier.weight(1f)) {
                        items(choices, key = { it.id }) { cat ->
                            val checked = cat.id in draft
                            val enabled = checked || draft.size < 8
                            val behavior = if (initial == null) Modifier.clickable(role = Role.Button) {
                                confirm(setOf(cat.id))
                            } else Modifier.toggleable(checked, enabled, role = Role.Checkbox) { add ->
                                draft = if (add) draft + cat.id else draft - cat.id
                            }
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .background(if (checked) colors.primaryContainer else colors.surface)
                                .then(behavior).heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                UploadCatLabel(cat, Modifier.weight(1f))
                                if (initial != null) Checkbox(checked, onCheckedChange = null, enabled = enabled)
                                else Mark(panelChevron, 16.dp, colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun UploadPhotoTile(
    photo: String, choose: () -> Unit, enabled: Boolean, loadPublicPhoto: suspend (String) -> ImageBitmap?,
) {
    val colors = MaterialTheme.colorScheme
    val label = if (photo.isBlank()) "选择照片" else "更换照片"
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(colors.surface)
        .clickable(enabled, role = Role.Button, onClick = choose), contentAlignment = Alignment.Center) {
        if (photo.isBlank()) {
            Column(Modifier.padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(52.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                    Mark(panelPhotoMark, 26.dp, colors.primary)
                }
                Text(label, style = MaterialTheme.typography.titleMedium, color = colors.primary)
            }
        } else {
            PanelPhoto(PanelDisplayImage(photo, "已选照片"), Modifier.fillMaxWidth().height(186.dp), loadPublicPhoto, fit = true)
            Text(label, Modifier.align(Alignment.BottomEnd).padding(10.dp).background(colors.surface, CircleShape)
                .padding(horizontal = 12.dp, vertical = 7.dp), color = colors.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun UploadOptions(title: String, options: List<String>, current: String, enabled: Boolean, select: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth().selectableGroup().height(IntrinsicSize.Min)
            .background(colors.surfaceContainerHigh, RoundedCornerShape(15.dp)).padding(3.dp)) {
            options.forEach { option ->
                val active = current == option
                Box(Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                    .background(if (active) colors.primaryContainer else colors.surfaceContainerHigh)
                    .selectable(active, enabled, Role.RadioButton) { select(option) },
                    contentAlignment = Alignment.Center) {
                    Text(option, color = if (active) colors.primary else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

@Composable
internal fun UploadCatSummary(cats: List<MimiPanelCat>, ids: Set<String>, enabled: Boolean, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled, role = Role.Button, onClick = choose),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val chosen = ids.mapNotNull { id -> cats.firstOrNull { it.id == id } }
        chosen.firstOrNull()?.let { CatImage(it.photoKey, Modifier.size(36.dp).clip(CircleShape)) }
        Text(chosen.joinToString("、") { it.name }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Text(if (ids.size < 2) "添加猫咪" else "编辑 (${ids.size}/8)", color = colors.primary, style = MaterialTheme.typography.labelLarge)
        Mark(panelChevron, 16.dp, colors.primary)
    }
}
