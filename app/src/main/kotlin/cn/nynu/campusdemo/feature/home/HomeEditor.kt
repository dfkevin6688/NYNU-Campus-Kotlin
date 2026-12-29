package cn.nynu.campusdemo.feature.home

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.remember
import android.graphics.BitmapFactory
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.designsystem.SceneArtImage

@Composable
internal fun EditorControls(value: Desktop, update: (Desktop) -> Unit, add: () -> Unit,
                            cancel: () -> Unit, save: () -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("编辑首页", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                TextButton(cancel) { Text("取消") }
                Button(save) { Text("保存") }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val shortNames = maxWidth < 300.dp * LocalDensity.current.fontScale
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Scene.entries.chunked(3).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { scene ->
                                val shape = RoundedCornerShape(14.dp)
                                Column(Modifier.weight(1f).semantics { selected = value.scene == scene }.clip(shape).border(if (value.scene == scene) 2.dp else 0.dp,
                                    if (value.scene == scene) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    shape).clickable { update(value.copy(scene = scene)) }.padding(5.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    SceneArtImage(scene, isSystemInDarkTheme(),
                                        Modifier.fillMaxWidth().aspectRatio(1.48f).clip(RoundedCornerShape(10.dp)),
                                        contentScale = ContentScale.Crop, contentDescription = null,
                                        alignment = Alignment.BottomCenter)
                                    Text(if (shortNames) scene.shortLabel else scene.label,
                                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            Text("长按拖动排序，松手放下。点按可换尺寸或移除。", style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton({ update(value.copy(scene = Scene.Lake)) }) { Text("还原风景") }
                TextButton({ update(value.copy(items = HomeLayout.defaults)) }) { Text("还原组件") }
            }
            OutlinedButton(add, Modifier.fillMaxWidth(), enabled = value.items.size < Tile.entries.size) {
                Text(if (value.items.size < Tile.entries.size) "添加组件" else "已添加全部组件")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TileMenu(value: Desktop, picked: Tile?, dismiss: () -> Unit, change: (Desktop) -> Unit) {
    val items = value.items
    val current = items.indexOfFirst { it.tile == picked }
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .4f
    val base = if (dark) Color(0xff142d44) else Color(0xffeaf4ff)
    val card = if (dark) Color(0xff213d55) else Color(0xfffafdff)
    val shape = RoundedCornerShape(18.dp)
    ModalBottomSheet(onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = base, contentColor = colors.onSurface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(42.dp).background(colors.primary.copy(.11f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center) { Mark(picked?.path ?: Glyph.grid, 23.dp, colors.primary) }
                Text(picked?.label ?: "添加组件", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                TextButton(dismiss) { Text("关闭") }
            }
            if (picked == null) {
                val options = Tile.entries.filter { option -> items.none { it.tile == option } }
                options.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { option ->
                            Row(Modifier.weight(1f).clip(shape).background(card).clickable {
                                change(value.copy(items = items + HomeLayout.choices(option).first()))
                            }.heightIn(min = 64.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Mark(option.path, 21.dp, colors.primary)
                                Text(option.label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            } else if (current >= 0) {
                Text("组件尺寸", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                HomeLayout.choices(picked).sortedWith(compareBy({ it.width * it.height }, { it.width })).forEach { choice ->
                    val active = choice == items[current]
                    Row(Modifier.fillMaxWidth().clip(shape)
                        .background(if (active) lerp(card, colors.primary, .12f) else card)
                        .then(if (active) Modifier.border(1.dp, colors.primary.copy(.65f), shape) else Modifier)
                        .selectable(selected = active, role = Role.RadioButton) {
                            change(value.copy(items = items.toMutableList().apply { set(current, choice) }))
                        }.heightIn(min = 72.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(50.dp, 37.dp)) {
                            repeat(12) { i ->
                                Box(Modifier.offset(((i % 4) * 13).dp, ((i / 4) * 13).dp)
                                    .size(11.dp).background(colors.primary.copy(.10f), RoundedCornerShape(3.dp)))
                            }
                            Box(Modifier.size((choice.width * 13 - 2).dp, (choice.height * 13 - 2).dp)
                                .background(colors.primary.copy(if (active) 1f else .58f), RoundedCornerShape(4.dp)))
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("${choice.width} × ${choice.height}", fontWeight = FontWeight.Bold)
                            Text(choice.description(), style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant)
                        }
                        if (active) Mark("M4 12L10 18L20 6", 22.dp, colors.primary)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(-1 to "前移", 1 to "后移").forEach { (step, label) ->
                        Button({ change(value.copy(items = HomeLayout.move(items, current, current + step))) },
                            Modifier.weight(1f).heightIn(min = 48.dp), enabled = current + step in items.indices,
                            shape = shape, contentPadding = PaddingValues(5.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = card, contentColor = colors.primary)) {
                            Text(label)
                        }
                    }
                    Button({ change(value.copy(items = items.filterNot { it.tile == picked })) },
                        Modifier.weight(1f).heightIn(min = 48.dp), shape = shape, contentPadding = PaddingValues(5.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.error.copy(.09f), contentColor = colors.error)) {
                        Text("移除")
                    }
                }
            }
        }
    }
}
