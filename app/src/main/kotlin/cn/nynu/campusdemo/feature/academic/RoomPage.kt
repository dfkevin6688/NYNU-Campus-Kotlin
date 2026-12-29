package cn.nynu.campusdemo.feature.academic

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.feature.map.mappableRoomTarget
import cn.nynu.campusdemo.feature.map.openCampusMap

@Composable
internal fun RoomCover(page: AcademicPage, busy: Boolean, change: (RoomFilter) -> Unit) {
    val filter = page.filter
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AcademicCover(
            Scene.Hall,
            if (filter.mode == "room") "教室占用表" else "寻找自习室",
            when {
                page.catalog == null -> "教务系统"
                page.catalogTerm != filter.term -> "使用内置目录，查询时核对所选学期"
                else -> "空闲情况实时查询"
            },
            Glyph.grid,
        )
        if (page.catalog == null) {
            AcademicPanel {
                RoomSelect("学期", filter.term, page.terms, !busy, selectedLabel = ::roomSelectedTermLabel) { change(filter.copy(term = it)) }
            }
        } else {
            AcademicTabs("按时间", "按教室", filter.mode == "room", enabled = !busy) { roomMode ->
                val mode = if (roomMode) "room" else "time"
                if (filter.mode != mode) change(filter.copy(mode = mode, building = "", type = "", room = ""))
            }
        }
    }
}

internal fun LazyListScope.roomItems(
    catalog: JSONObject,
    f: RoomFilter,
    terms: List<Pair<String, String>>,
    change: (RoomFilter) -> Unit,
    answer: RoomAnswer?,
    busy: Boolean,
    search: () -> Unit
) {
    val campuses = catalog.optJSONArray("campusOptions")?.let { arr ->
        (0 until arr.length()).mapNotNull { i ->
            val p = arr.optJSONArray(i) ?: return@mapNotNull null
            val id = p.optString(0)
            val name = p.optString(1)
            if (id.isEmpty() || catalog.optJSONObject("campuses")?.optJSONObject(id) == null) null else id to name
        }
    } ?: emptyList()

    val campusObj = catalog.optJSONObject("campuses")?.optJSONObject(f.campus)
    val timeCat = campusObj?.optJSONObject("timeCatalog")
    val roomCat = campusObj?.optJSONObject("roomCatalog")

    val buildings: List<Pair<String, String>> = when (f.mode) {
        "room" -> roomCat?.optJSONArray("buildings")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id")
                val name = o.optString("name")
                if (id.isEmpty()) null else id to name
            }
        } ?: emptyList()
        else -> timeCat?.optJSONArray("buildings")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val p = arr.optJSONArray(i) ?: return@mapNotNull null
                val id = p.optString(0)
                if (id.isEmpty()) null else id to p.optString(1)
            }
        } ?: emptyList()
    }

    val types: List<Pair<String, String>> = timeCat?.optJSONArray("types")?.let { arr ->
        (0 until arr.length()).mapNotNull { i ->
            val p = arr.optJSONArray(i) ?: return@mapNotNull null
            val id = p.optString(0)
            if (id.isEmpty()) null else id to p.optString(1)
        }
    } ?: emptyList()

    val weeks = roomCat?.optInt("termWeeks")?.takeIf { it in 1..30 } ?: 30
    val rooms: List<Pair<String, String>> = roomCat?.optJSONArray("buildings")?.let { arr ->
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            if (o.optString("id") != f.building) null else o.optJSONArray("rooms")
        }
    }?.firstOrNull()?.let { ra ->
        (0 until ra.length()).mapNotNull { i ->
            val p = ra.optJSONArray(i) ?: return@mapNotNull null
            val id = p.optString(0)
            if (id.isEmpty()) null else id to p.optString(1)
        }
    } ?: emptyList()

    item(key = "room-form") {
        val enabled = !busy
        AcademicPanel {
            RoomSection("查询范围", Glyph.pin)
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RoomSelect("学期", f.term, terms, enabled, Modifier.weight(1f).fillMaxHeight(), ::roomSelectedTermLabel) {
                    change(f.copy(term = it))
                }
                RoomSelect("校区", f.campus, campuses, enabled, Modifier.weight(1f).fillMaxHeight()) {
                    change(f.copy(campus = it, building = "", type = "", room = "", week = 1))
                }
            }
            val weekOptions = (1..weeks).map { it.toString() to "第${it}周" }
            if (f.mode == "time") {
                RoomSection("上课时段", Glyph.clock)
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RoomSelect("周次", f.week.toString(), weekOptions, enabled, Modifier.weight(1f).fillMaxHeight()) {
                        change(f.copy(week = it.toIntOrNull() ?: 1))
                    }
                    val days = (1..7).map { it.toString() to "星期${weekdays[it - 1]}" }
                    RoomSelect("星期", f.day.toString(), days, enabled, Modifier.weight(1f).fillMaxHeight()) {
                        change(f.copy(day = it.toIntOrNull() ?: 1))
                    }
                }
                val periods = (1..12).map { it.toString() to "第${it}节" }
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RoomSelect("开始节次", f.from.toString(), periods, enabled, Modifier.weight(1f).fillMaxHeight()) {
                        change(f.copy(from = it.toInt(), to = maxOf(it.toInt(), f.to)))
                    }
                    RoomSelect("结束节次", f.to.toString(), periods, enabled, Modifier.weight(1f).fillMaxHeight()) {
                        change(f.copy(to = it.toInt(), from = minOf(it.toInt(), f.from)))
                    }
                }
                if (buildings.isNotEmpty() || types.isNotEmpty()) {
                    RoomSection("教室筛选", roomFunnel)
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (buildings.isNotEmpty()) {
                            RoomSelect("楼栋", f.building, listOf("" to "不限") + buildings, enabled,
                                Modifier.weight(1f).fillMaxHeight()) { change(f.copy(building = it)) }
                        }
                        if (types.isNotEmpty()) {
                            RoomSelect("类型", f.type, listOf("" to "不限") + types, enabled,
                                Modifier.weight(1f).fillMaxHeight()) { change(f.copy(type = it)) }
                        }
                    }
                }
            } else {
                RoomSection("教室与周次", Glyph.grid)
                RoomSelect("楼栋", f.building, listOf("" to "请选择") + buildings, enabled,
                    Modifier.fillMaxWidth()) { change(f.copy(building = it, room = "")) }
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RoomSelect("周次", f.week.toString(), weekOptions, enabled, Modifier.weight(1f).fillMaxHeight()) {
                        change(f.copy(week = it.toIntOrNull() ?: 1))
                    }
                    if (f.building.isNotEmpty()) {
                        RoomSelect("教室", f.room, listOf("" to "请选择") + rooms, enabled,
                            Modifier.weight(1f).fillMaxHeight()) { change(f.copy(room = it)) }
                    }
                }
            }
            Button(
                onClick = search,
                enabled = enabled && (f.mode == "time" || f.room.isNotEmpty()),
                modifier = Modifier.fillMaxWidth().heightIn(min = 49.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(contentColor = MaterialTheme.colorScheme.surface),
            ) {
                Mark(academicSearch, 19.dp)
                Spacer(Modifier.width(7.dp))
                Text(
                    when {
                        busy -> "查询中"
                        f.mode == "time" -> "查询空教室"
                        else -> "查询教室占用"
                    }
                )
            }
        }
    }

    if (answer != null) roomResults(answer, f, buildings, rooms)
}

private const val weekdays = "一二三四五六日"

private const val roomFunnel = "M3 5H21L15 12V17L9 20V12Z"
private val roomTermId = Regex("""(20[0-9]{2}),([01])""")

/** Compact only on the closed selector. Never change filter IDs or the official option text. */
internal fun roomSelectedTermLabel(id: String, official: String): String {
    val (year, half) = roomTermId.matchEntire(id)?.destructured ?: return official
    val semester = if (half == "0") "第一学期" else "第二学期"
    return "$year–${year.toInt() + 1} · $semester"
}

private fun keepRoomTermTogether(label: String): String {
    val (year, semester) = label.split(" · ", limit = 2).takeIf { it.size == 2 } ?: return label
    // NBSP keeps the dot beside the year. Word joiners allow wrapping before, never inside, the semester.
    return "$year\u00A0· " + semester.toList().joinToString("\u2060")
}

@Composable
private fun RoomSection(title: String, icon: String) {
    Row(
        Modifier.padding(top = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Mark(icon, 17.dp, MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun RoomSelect(
    title: String,
    currentId: String,
    options: List<Pair<String, String>>,
    enabled: Boolean,
    modifier: Modifier = Modifier.fillMaxWidth(),
    selectedLabel: ((id: String, official: String) -> String)? = null,
    onSelect: (String) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val currentOption = options.firstOrNull { it.first == currentId }
    val official = currentOption?.second?.takeIf { it.isNotBlank() } ?: "未选择"
    val currentName = if (selectedLabel != null && currentOption != null) {
        val compact = selectedLabel(currentId, official)
        if (compact == official) official else keepRoomTermTogether(compact)
    } else official
    Column(
        modifier.heightIn(min = 64.dp).clip(RoundedCornerShape(12.dp)).background(academicTint(.055f))
            .clickable(enabled = enabled && options.isNotEmpty(), role = Role.Button) { open = true }
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = academicMuted())
            Mark(Glyph.chevronDown, 15.dp, colors.primary)
        }
        Text(currentName, color = colors.onSurface, style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    if (open && enabled && options.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { open = false },
            confirmButton = { TextButton(onClick = { open = false }) { Text("关闭") } },
            title = { Text(title) },
            containerColor = colors.surface,
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(options) { (id, name) ->
                        val selected = id == currentId
                        Text(
                            name,
                            color = if (selected) colors.primary else colors.onSurface,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) academicTint(.10f) else colors.surface)
                                .selectable(selected = selected, role = Role.RadioButton) {
                                    open = false
                                    onSelect(id)
                                }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                        )
                    }
                }
            },
        )
    }
}

private fun LazyListScope.roomResults(
    answer: RoomAnswer,
    filter: RoomFilter,
    buildings: List<Pair<String, String>>,
    rooms: List<Pair<String, String>>,
) {
    if (answer.schedule.isNotEmpty()) {
        item(key = "room-results") {
            val room = rooms.firstOrNull { it.first == filter.room }?.second.orEmpty()
            val building = buildings.firstOrNull { it.first == filter.building }?.second.orEmpty()
            val place = listOf(building.takeUnless { it.isNotEmpty() && room.startsWith(it) }.orEmpty(), room)
                .filter(String::isNotBlank).joinToString(" ")
            val target = mappableRoomTarget(room, building)
            val context = LocalContext.current
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    RoomResultHeading("教室占用表", listOf("第${filter.week}周", place)
                        .filter(String::isNotBlank).joinToString(" · "))
                }
                if (target != null) {
                    TextButton(
                        onClick = { context.openCampusMap(target) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "在地图查看$place" },
                    ) { Text("看地图") }
                }
            }
        }
        item(key = "room-matrix") { RoomWeekSchedule(answer.schedule) }
    } else {
        item(key = "room-results") {
            if (answer.free.isEmpty()) {
                AcademicEmpty(academicSearch, "该时段未查到空教室", "可试试调整节次或楼栋。")
            } else {
                val day = weekdays.getOrNull(filter.day - 1)?.let { "星期$it" }.orEmpty()
                val range = if (filter.from == filter.to) "第${filter.from}节" else "第${filter.from}–${filter.to}节"
                val count = if (answer.more) "已显示 ${answer.free.size} 间" else "${answer.free.size} 间空教室"
                RoomResultHeading(count, "第${filter.week}周  $day  $range")
            }
        }
        items(answer.free) { (name, seats) ->
            val building = buildings.firstOrNull { it.first == filter.building }?.second.orEmpty()
            val target = mappableRoomTarget(name, building)
            val context = LocalContext.current
            AcademicPanel {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Box(Modifier.size(34.dp).background(academicTint(.085f), RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center) {
                        Mark(Glyph.grid, 17.dp, MaterialTheme.colorScheme.primary)
                    }
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                    if (seats.toIntOrNull() != null) {
                        Text("$seats 座", Modifier.background(academicTint(.06f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 7.dp, vertical = 4.dp), color = academicMuted(),
                            style = MaterialTheme.typography.labelMedium)
                    }
                    if (target != null) {
                        TextButton(
                            onClick = { context.openCampusMap(target) },
                            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "在地图查看$name" },
                        ) { Text("看地图") }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoomResultHeading(title: String, detail: String) {
    Column(Modifier.padding(horizontal = 3.dp, vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = academicMuted())
    }
}
