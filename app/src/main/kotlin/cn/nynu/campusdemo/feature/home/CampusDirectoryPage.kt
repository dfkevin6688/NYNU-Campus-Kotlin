package cn.nynu.campusdemo.feature.home

import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.nynu.campusdemo.feature.academic.Academic
import cn.nynu.campusdemo.CampusServiceBackground
import cn.nynu.campusdemo.CampusServicePalette
import cn.nynu.campusdemo.Destination
import cn.nynu.campusdemo.designsystem.DirectoryCampusArt
import cn.nynu.campusdemo.designsystem.DirectoryHotArt
import cn.nynu.campusdemo.designsystem.DirectoryHotDusk
import cn.nynu.campusdemo.designsystem.DirectoryLandscape
import cn.nynu.campusdemo.designsystem.DirectoryMeadow
import cn.nynu.campusdemo.designsystem.DirectoryMimiArt
import cn.nynu.campusdemo.designsystem.DirectoryQuickArt
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.startup.rememberFirstFramePassed
import cn.nynu.campusdemo.services

private const val roomsIcon = "M5 3H8Q10 3 10 5V8Q10 10 8 10H5Q3 10 3 8V5Q3 3 5 3Z" +
    "M16 3H19Q21 3 21 5V8Q21 10 19 10H16Q14 10 14 8V5Q14 3 16 3Z" +
    "M5 14H8Q10 14 10 16V19Q10 21 8 21H5Q3 21 3 19V16Q3 14 5 14Z" +
    "M16 14H19Q21 14 21 16V19Q21 21 19 21H16Q14 21 14 19V16Q14 14 16 14Z"
private const val planIcon = "M7 3H17Q19 3 19 5V19Q19 21 17 21H7Q5 21 5 19V5Q5 3 7 3ZM9 8H15M9 12H15M9 16H12"
private const val climateIcon = "M5 4H19Q22 4 22 7V12Q22 15 19 15H5Q2 15 2 12V7Q2 4 5 4ZM2 11H22M8 18L7 21M12 18V21M16 18L17 21"
private const val dryerIcon = "M6 4H17V13H6A4.5 4.5 0 0 1 6 4ZM17 6L22 5V12L17 11M7 13L8 21H12L11 13"
private const val upIcon = "M12 20V4M6 10L12 4L18 10"
private const val downIcon = "M12 4V20M6 14L12 20L18 14"
private const val customizeIcon = "M4 20L5 15L16 4Q18 2 20 4Q22 6 20 8L9 19ZM14 6L18 10M13 20H21"
private const val campusMapIcon = "M3 6L9 3L15 6L21 3V18L15 21L9 18L3 21ZM9 3V18M15 6V21"


internal enum class CampusDirectoryTint(
    private val day: Long, private val dayInk: Long, private val night: Long, private val nightInk: Long,
) {
    Sky(0xFFD9EEFC, 0xFF1F6692, 0xFF253F5B, 0xFFACD8FD),
    Violet(0xFFE7E5FA, 0xFF564CA3, 0xFF353650, 0xFFD0C8FD),
    Apricot(0xFFF8EAD4, 0xFF825832, 0xFF423948, 0xFFF2CEA5),
    Mint(0xFFDDF1E7, 0xFF24725C, 0xFF24443F, 0xFFA5E3CE),
    Blue(0xFFDFEBFA, 0xFF295A9D, 0xFF263C5A, 0xFFB1D0FF),
    Amber(0xFFF8ECCA, 0xFF825B14, 0xFF453C30, 0xFFF2D287),
    Coral(0xFFFAE6E1, 0xFF9D503D, 0xFF483946, 0xFFF7BCA9),
    Teal(0xFFDDF1F2, 0xFF246B72, 0xFF263F4F, 0xFFA4DFE8);

    fun back(dark: Boolean) = Color(if (dark) night else day)
    fun ink(dark: Boolean) = Color(if (dark) nightInk else dayInk)
}

// 快捷入口、分类和咪咪横卡复用同一对象。学习通不是底栏的本地待办。
internal class CampusDirectory(
    academic: (Academic) -> Unit, service: (Tile) -> Unit, learning: () -> Unit, openMap: () -> Unit = {},
    openQuiz: () -> Unit = {},
) {
    class Entry(
        val id: String, val title: String, val icon: String, val tint: CampusDirectoryTint, val open: () -> Unit,
    )

    private val rooms = Entry("rooms", Academic.Rooms.title, roomsIcon, CampusDirectoryTint.Sky) { academic(Academic.Rooms) }
    private val grades = Entry("grades", Academic.Grades.title, Glyph.chart, CampusDirectoryTint.Violet) { academic(Academic.Grades) }
    private val library = Entry("library", Tile.Library.label, Glyph.book, CampusDirectoryTint.Apricot) { service(Tile.Library) }
    private val laundry = Entry("laundry", "洗衣机", Glyph.washer, CampusDirectoryTint.Mint) { service(Tile.Laundry) }

    val shortcuts = listOf(rooms, grades, library, laundry)
    val studies = listOf(
        grades, rooms,
        Entry("plan", Academic.Plan.title, planIcon, CampusDirectoryTint.Violet) { academic(Academic.Plan) },
        Entry("agenda", Tile.Agenda.label, Glyph.grid, CampusDirectoryTint.Blue) { service(Tile.Agenda) },
        Entry("learning", "学习通", Glyph.tasks, CampusDirectoryTint.Coral, learning),
        library,
        Entry("quiz", "思政刷题", Glyph.edit, CampusDirectoryTint.Violet, openQuiz),
    )
    val campus = listOf(
        Entry("power", Tile.Power.label, Glyph.bolt, CampusDirectoryTint.Amber) { service(Tile.Power) },
        Entry("water", Tile.Water.label, Glyph.drop, CampusDirectoryTint.Sky) { service(Tile.Water) },
        laundry,
        Entry("climate", Tile.Climate.label, climateIcon, CampusDirectoryTint.Blue) { service(Tile.Climate) },
        Entry("dryer", Tile.Dryer.label, dryerIcon, CampusDirectoryTint.Coral) { service(Tile.Dryer) },
        Entry("trace", Academic.Trace.title, Glyph.pin, CampusDirectoryTint.Teal) { academic(Academic.Trace) },
    )
    val mimi = Entry("mimi", "南师咪咪", Glyph.cats, CampusDirectoryTint.Apricot) { service(Tile.Cats) }
    // 校园地图：只进“可添加”与 byId，由校园页标题右侧的独立入口打开，不占下方网格格子。
    val map = Entry("campus_map", "校园地图", campusMapIcon, CampusDirectoryTint.Teal, openMap)
    val all = studies + campus + mimi + map
    val byId = all.associateBy(Entry::id)
    val defaultIds = shortcuts.map(Entry::id)
}

@Composable
internal fun CampusDirectoryPage(
    academic: (Academic) -> Unit, service: (Tile) -> Unit, learning: () -> Unit, openMap: () -> Unit,
    openHot: () -> Unit = {}, openQuiz: () -> Unit = {},
    scrollState: ScrollState = rememberScrollState(),
) {
    val directory = remember(academic, service, learning, openMap, openQuiz) {
        CampusDirectory(academic, service, learning, openMap, openQuiz)
    }
    val context = LocalContext.current
    val prefs = remember(context) { context.applicationContext.services() }
    var saved by remember(prefs) { mutableStateOf(prefs.getString(campusQuickServicesKey, null)) }
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    val quickIds = remember(saved, directory) { campusQuickIds(saved, directory.byId.keys, directory.defaultIds) }
    val dark = isSystemInDarkTheme()
    // Header / Mimi / quick services are above the fold; mount the two lower illustration grids
    // after the first frame so they no longer inflate the tab's first measure/layout pass.
    // A restored non-zero viewport needs the full height immediately. Otherwise the
    // first-frame skeleton can clamp it to the shorter above-the-fold range.
    val returningScrolled = remember(scrollState) { scrollState.value > 0 }
    val firstFramePassed = rememberFirstFramePassed()
    val secondaryReady = returningScrolled || firstFramePassed
    CampusServicePalette {
        val scale = LocalDensity.current.fontScale
        BoxWithConstraints(Modifier.fillMaxSize().background(CampusServiceBackground()).statusBarsPadding(),
            contentAlignment = Alignment.TopCenter) {
            val tight = maxWidth < 360.dp || scale > 1.30f
            val columns = if (maxWidth < 296.dp || scale > 1.42f) 2 else 3
            Column(
                Modifier.widthIn(max = 580.dp).fillMaxWidth().verticalScroll(scrollState)
                    .navigationBarsPadding()
                    .padding(bottom = 100.dp),
            ) {
                DirectoryHeader(dark, tight, openMap)
                Column(Modifier.padding(horizontal = if (tight) 12.dp else 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    DirectoryMimi(directory.mimi, dark)
                    DirectoryHot(dark, openHot)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            DirectoryHeading("常用服务")
                            IconButton(onClick = { draft = quickIds.joinToString(",") },
                                modifier = Modifier.semantics { contentDescription = "自定义常用服务" }) {
                                Mark(customizeIcon, 19.dp, MaterialTheme.colorScheme.primary)
                            }
                        }
                        for (row in quickIds.chunked(2)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (id in row) {
                                    DirectoryQuickCard(directory.byId.getValue(id), dark, tight, Modifier.weight(1f))
                                }
                            }
                        }
                    }
                    if (secondaryReady) {
                        DirectoryGrid("教务学习", directory.studies, columns, dark)
                        DirectoryGrid("校园生活", directory.campus, columns, dark)
                    }
                }
            }
        }
        draft?.let { edit ->
            val current = edit.split(',').filter { it in directory.byId }.distinct().take(campusQuickServiceCount)
            DirectoryQuickEditor(
                directory = directory, selected = current, dark = dark,
                update = { draft = it.joinToString(",") }, cancel = { draft = null },
                save = {
                    val encoded = current.joinToString(",")
                    prefs.edit().putString(campusQuickServicesKey, encoded).apply()
                    saved = encoded
                    draft = null
                },
            )
        }
    }
}

@Composable
private fun DirectoryHeader(dark: Boolean, tight: Boolean, onOpenMap: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().heightIn(min = 144.dp)) {
        DirectoryLandscape(dark, Modifier.matchParentSize())
        DirectoryCampusArt(dark, Modifier.align(Alignment.BottomEnd).fillMaxWidth(.64f)
            .padding(bottom = 25.dp).height(104.dp))
        Text(Destination.Campus.title, Modifier.align(Alignment.TopStart).padding(start = 19.dp, top = 17.dp, bottom = 70.dp)
            .semantics { heading() }, color = colors.onSurface, fontSize = 34.sp,
            lineHeight = 43.sp, fontWeight = FontWeight.Bold)
        // 校园地图入口：标题右侧空白区；窄屏/大字时挪到标题下方，避免压住标题
        Surface(
            onClick = onOpenMap,
            modifier = Modifier
                .align(if (tight) Alignment.TopStart else Alignment.TopEnd)
                .padding(start = if (tight) 19.dp else 0.dp, end = if (tight) 0.dp else 16.dp, top = if (tight) 62.dp else 16.dp)
                .heightIn(min = 48.dp)
                .semantics { contentDescription = "打开校园地图" },
            shape = RoundedCornerShape(16.dp),
            color = colors.surface.copy(alpha = .9f),
            contentColor = colors.primary,
            shadowElevation = 1.dp,
            tonalElevation = 0.dp,
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Mark(campusMapIcon, 18.dp)
                Text("校园地图", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun DirectoryHeading(title: String) {
    Text(title, Modifier.padding(start = 3.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.onSurface, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun DirectoryQuickCard(entry: CampusDirectory.Entry, dark: Boolean, tight: Boolean, modifier: Modifier) {
    val back = entry.tint.back(dark)
    Surface(onClick = entry.open, modifier = modifier, color = back, contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(20.dp)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 96.dp).background(Brush.linearGradient(
            listOf(Color.White.copy(if (dark) .04f else .25f), entry.tint.ink(dark).copy(.08f))))) {
            DirectoryQuickArt(entry, dark, Modifier.align(Alignment.BottomEnd)
                .offset(x = 4.dp, y = 6.dp).width(if (tight) 80.dp else 94.dp).height(74.dp))
            Text(entry.title, Modifier.padding(start = 14.dp, top = 12.dp, end = 10.dp, bottom = 60.dp),
                fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun DirectoryGrid(title: String, entries: List<CampusDirectory.Entry>, columns: Int, dark: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DirectoryHeading(title)
        for (row in entries.chunked(columns)) {
            Row(Modifier.fillMaxWidth()) {
                for (entry in row) {
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(11.dp))
                            .clickable(role = Role.Button, onClick = entry.open)
                            .heightIn(min = 64.dp).padding(horizontal = 1.dp, vertical = 5.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                    ) {
                        DirectoryIcon(entry, dark)
                        Text(entry.title, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun DirectoryIcon(entry: CampusDirectory.Entry, dark: Boolean) {
    Box(Modifier.size(42.dp).background(entry.tint.back(dark), RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center) {
        Mark(entry.icon, 24.dp, entry.tint.ink(dark))
    }
}

@Composable
private fun DirectoryMimi(entry: CampusDirectory.Entry, dark: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = entry.open, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = if (dark) Color(0xFF243F43) else Color(0xFFE0F4E9), contentColor = colors.onSurface) {
        Box(Modifier.fillMaxWidth().heightIn(min = 106.dp)) {
            DirectoryMeadow(dark, Modifier.matchParentSize())
            DirectoryMimiArt(dark, Modifier.align(Alignment.BottomEnd).fillMaxWidth(.40f).height(102.dp))
            Column(Modifier.align(Alignment.CenterStart).fillMaxWidth(.61f).padding(start = 16.dp, top = 12.dp, bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(entry.title, Modifier.weight(1f, fill = false), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Mark(Glyph.arrow, 16.dp, colors.onSurfaceVariant)
                }
                Text("去看看校园里的小家伙们", color = colors.onSurfaceVariant, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
    }
}

/** 与「南师咪咪」横幅卡同一套版式：圆角横卡、边缘插画、标题 + 副标题；主题换成暖色暮光与火焰。 */
@Composable
private fun DirectoryHot(dark: Boolean, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onOpen, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        color = if (dark) Color(0xFF3B2C3A) else Color(0xFFFCE9DA), contentColor = colors.onSurface) {
        Box(Modifier.fillMaxWidth().heightIn(min = 106.dp)) {
            DirectoryHotDusk(dark, Modifier.matchParentSize())
            DirectoryHotArt(dark, Modifier.align(Alignment.BottomEnd).fillMaxWidth(.40f).height(102.dp))
            Column(Modifier.align(Alignment.CenterStart).fillMaxWidth(.61f).padding(start = 16.dp, top = 12.dp, bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("今日热点", Modifier.weight(1f, fill = false), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Mark(Glyph.arrow, 16.dp, colors.onSurfaceVariant)
                }
                Text("24 小时热榜 · 看看南师在聊什么", color = colors.onSurfaceVariant, fontSize = 12.sp,
                    lineHeight = 17.sp, maxLines = 2)
            }
        }
    }
}

@Composable
private fun DirectoryQuickEditor(
    directory: CampusDirectory, selected: List<String>, dark: Boolean,
    update: (List<String>) -> Unit, cancel: () -> Unit, save: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val max = campusQuickServiceCount
    fun move(from: Int, to: Int) {
        if (to in selected.indices) update(selected.toMutableList().apply { add(to, removeAt(from)) })
    }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text("自定义常用服务") },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("选满 $max 个，按排列顺序显示（${selected.size}/$max）", color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                Column(Modifier.fillMaxWidth().heightIn(max = 310.dp).verticalScroll(rememberScrollState())) {
                    Text("已选", color = colors.primary, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 3.dp, bottom = 3.dp).semantics { heading() })
                    selected.forEachIndexed { index, id ->
                        val item = directory.byId.getValue(id)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            DirectoryEditorOption(item, dark, true, true, Modifier.weight(1f)) { update(selected - id) }
                            DirectoryOrderButton("上移${item.title}", upIcon, index > 0) { move(index, index - 1) }
                            DirectoryOrderButton("下移${item.title}", downIcon, index < selected.lastIndex) { move(index, index + 1) }
                        }
                    }
                    Text("可添加", color = colors.primary, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 12.dp, bottom = 3.dp).semantics { heading() })
                    for (item in directory.all.filterNot { it.id in selected }) {
                        DirectoryEditorOption(item, dark, false, selected.size < max, Modifier.fillMaxWidth()) {
                            update(selected + item.id)
                        }
                    }
                }
                TextButton(onClick = { update(directory.defaultIds) }) { Text("恢复默认") }
            }
        },
        confirmButton = { TextButton(onClick = save, enabled = selected.size == max) { Text("完成") } },
        dismissButton = { TextButton(onClick = cancel) { Text("取消") } },
        containerColor = colors.surface,
        titleContentColor = colors.onSurface,
        textContentColor = colors.onSurface,
    )
}

@Composable
private fun DirectoryEditorOption(
    item: CampusDirectory.Entry, dark: Boolean, checked: Boolean, enabled: Boolean,
    modifier: Modifier, toggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
        .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = { toggle() }),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.size(25.dp))
        DirectoryIcon(item, dark)
        Text(item.title, color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun DirectoryOrderButton(label: String, icon: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(48.dp).semantics { contentDescription = label }, enabled = enabled) {
        Mark(icon, 16.dp)
    }
}
