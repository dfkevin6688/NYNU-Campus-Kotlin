package cn.nynu.campusdemo

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import cn.nynu.campusdemo.feature.home.HomePreferences
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.designsystem.SceneArtImage

@Composable
internal fun WidgetGallery() {
    val context = LocalContext.current
    var installed by remember { mutableStateOf(emptyMap<Panel,List<Int>>()) }
    var editing by remember { mutableStateOf<Pair<Panel,Int>?>(null) }
    LifecycleResumeEffect(context) {
        installed = Panel.entries.associateWith { it.ids(context).sorted() }
        onPauseOrDispose {}
    }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("示例预览 · 添加后可单独设置风景、快捷入口与隐私。长按桌面组件可调整大小。", style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant)
        Panel.entries.forEach { panel ->
            val category = when (panel) {
                Panel.Mini -> "学习课程"
                Panel.Power -> "校园生活"
                Panel.Quick -> "个性与快捷"
                else -> null
            }
            if (category != null) Text(category, Modifier.padding(top = 8.dp), color = colors.primary,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Surface(shape = RoundedCornerShape(22.dp),color = colors.primary.copy(alpha = .065f)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val square = panel in listOf(Panel.Mini, Panel.Water, Panel.Laundry, Panel.Quick)
                    val preview = when (panel) {
                        Panel.Homework -> R.drawable.preview_wide_homework
                        Panel.Power -> R.drawable.preview_wide_power
                        else -> panel.preview
                    }
                    Image(painterResource(preview), null, Modifier.align(Alignment.CenterHorizontally)
                        .widthIn(max = if (square) 140.dp else 318.dp).fillMaxWidth()
                        .aspectRatio(if (square) 1f else if (panel == Panel.Week) 1.15f else 2.2f)
                        .clip(RoundedCornerShape(18.dp)), contentScale = ContentScale.Fit)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(panel.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                            Text(panel.sizes, color = colors.primary, style = MaterialTheme.typography.labelLarge)
                        }
                        FilledTonalButton(onClick = {
                            if (!runCatching { CampusWidget.requestPin(context,panel.key) }.getOrDefault(false))
                                Toast.makeText(context,"请长按桌面空白处，在小组件列表中选择南师一览",Toast.LENGTH_LONG).show()
                        }) { Text("添加到桌面") }
                    }
                    Text(panel.detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    if (panel in listOf(Panel.Scenic, Panel.Quick, Panel.Homework, Panel.Power)) {
                        installed[panel].orEmpty().forEachIndexed { index,id ->
                            val settings = remember(id,editing) { context.settingsFor(id) }
                            val caption = when (panel) {
                                Panel.Scenic -> settings.scene?.label ?: "跟随首页"
                                Panel.Quick -> settings.links.joinToString(" / ") { it.linkTitle }
                                else -> if (settings.privateMode) "已隐藏详情" else "显示详情"
                            }
                            TextButton(onClick = { editing = panel to id }) {
                                Text("设置 ${index+1}  ·  $caption")
                            }
                        }
                    }
                }
            }
        }
    }
    editing?.let { (panel,id) ->
        WidgetOptions(panel,context.settingsFor(id), { editing = null }) { value ->
            if (id in panel.ids(context)) {
                context.widgetPrefs().edit().putString("panel.$id", value.encode()).apply()
                CampusWidget.refreshSaved(context)
            }
            editing = null
        }
    }
}

@Composable
private fun WidgetOptions(panel: Panel, initial: WidgetSettings, close: () -> Unit, save: (WidgetSettings) -> Unit) {
    val context = LocalContext.current
    var draft by remember { mutableStateOf(initial) }
    var slot by remember { mutableIntStateOf(-1) }
    AlertDialog(onDismissRequest = close, title = { Text(panel.title) }, text = {
        Column {
            when (panel) {
                Panel.Scenic -> {
                    Box(Modifier.fillMaxWidth().height(124.dp).clip(RoundedCornerShape(16.dp))) {
                        val current by produceState(Scene.Lake) {
                            value = HomePreferences(context.applicationContext).desktop.first().scene
                        }
                        SceneArtImage(draft.scene ?: current, androidx.compose.foundation.isSystemInDarkTheme(),
                            Modifier.fillMaxSize(), contentScale = ContentScale.Crop, contentDescription = draft.scene?.label)
                    }
                    TextButton(onClick = { slot = 0 }) { Text(draft.scene?.label ?: "跟随首页") }
                    DropdownMenu(expanded = slot == 0, onDismissRequest = { slot = -1 }) {
                        (listOf(null) + Scene.entries).forEach { scene ->
                            DropdownMenuItem(text = { Text(scene?.label ?: "跟随首页") },
                                onClick = { draft = draft.copy(scene = scene); slot = -1 })
                        }
                    }
                }
                Panel.Quick -> draft.links.forEachIndexed { i, link ->
                    Box {
                        TextButton(onClick = { slot = i }, modifier = Modifier.fillMaxWidth()) {
                            Text("入口 ${i+1}     ${link.linkTitle}   ›")
                        }
                        DropdownMenu(expanded = slot == i, onDismissRequest = { slot = -1 }) {
                            widgetLinks.keys.forEach { option ->
                                DropdownMenuItem(text = { Text(option.linkTitle) }, onClick = {
                                    val links = draft.links.toMutableList()
                                    val old = links.indexOf(option)
                                    if (old >= 0) links[old] = link
                                    links[i] = option
                                    draft = draft.copy(links = links)
                                    slot = -1
                                })
                            }
                        }
                    }
                }
                else -> Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                    draft = draft.copy(privateMode = !draft.privateMode)
                },verticalAlignment = Alignment.CenterVertically) {
                    Text(if (panel == Panel.Homework) "隐藏作业详情" else "隐藏宿舍房间号",Modifier.weight(1f))
                    Switch(draft.privateMode,null)
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { save(draft) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } })
}
