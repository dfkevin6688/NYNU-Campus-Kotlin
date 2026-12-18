package cn.nynu.campusdemo

import android.os.Bundle
import androidx.compose.foundation.background
import androidx.compose.runtime.LaunchedEffect
import cn.nynu.campusdemo.feature.water.*
import cn.nynu.campusdemo.feature.laundry.LaundryFlowPreview
import kotlinx.coroutines.delay
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalTime
import java.time.temporal.ChronoUnit

// Debug-only fixture. No user session or network access.
class NativePreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val demo = intent.getStringExtra("demo")
        if (demo == "login" || demo == "login-night") {
            val style = if (demo == "login-night") androidx.activity.SystemBarStyle.dark(0)
                else androidx.activity.SystemBarStyle.light(0, 0)
            enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        }
        if (demo in setOf("water-service", "laundry-service") && !simulatorFlowsVisible(this)) {
            finish()
            return
        }
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    when (demo) {
                        "login", "login-night" -> {
                            val dark = demo == "login-night"
                            CampusAppearance(dark) {
                                MaterialTheme(colorScheme = campusRootScheme(dark)) {
                                    var step by remember { mutableStateOf("") }
                                    LaunchedEffect(Unit) {
                                        delay(2800)
                                        step = "正在验证校园账号"
                                        delay(1800)
                                        step = "已核对身份，正在读取课表"
                                        delay(1500)
                                        step = ""
                                    }
                                    FirstLoginPage(CampusState(LoginState.SignedOut, progress = step), dark,
                                        "", true, null, { finish() }, {}, { _, _, _ -> })
                                }
                            }
                        }
                        "water" -> CampusServicePalette { WaterDemo { finish() } }
                        "water-service" -> CampusServicePalette {
                            Box(Modifier.fillMaxSize().background(CampusServiceBackground()).safeDrawingPadding()) {
                                WaterFlowPreview { finish() }
                            }
                        }
                        "laundry-service" -> CampusServicePalette {
                            Box(Modifier.fillMaxSize().background(CampusServiceBackground()).safeDrawingPadding()) {
                                LaundryFlowPreview { finish() }
                            }
                        }
                        "timetable-swipe" -> TimetableSwipeDemo()
                        "tasks-menu" -> CampusServicePalette { TasksMenuDemo() }
                        else -> SchedulePreview()
                    }
                }
            }
        }
    }
}

@Composable
private fun TimetableSwipeDemo() {
    val instant = remember { java.time.Instant.now() }
    val now = remember(instant) { instant.atZone(campusZone).toLocalDateTime() }
    val demo = remember(now) {
        val start = now.toLocalDate().minusDays(now.dayOfWeek.value.toLong() - 1).minusWeeks(2)
        val weeks = 1..5
        val names = listOf("数据结构", "软件工程", "大学英语", "操作系统", "计算机网络")
        val rows = weeks.flatMap { week -> (1..7).flatMap { day ->
            (0..4).map { slot ->
                Occurrence(week, day, slot * 2 + 1, 2, names[(slot + day + week) % names.size], "逸夫楼 302", "")
            }
        } }
        Schedule("demo", start, instant, weeks.toSet(), rows)
    }
    var weekly by rememberSaveable { mutableStateOf(true) }
    TimetablePage(CampusState(login = LoginState.SignedIn, schedule = demo, weekly = weekly),
        now, { weekly = it }, sync = {}, profile = {})
}

@Composable
private fun TasksMenuDemo() {
    val data = remember {
        val example = org.json.JSONObject().put("title", "演示作业")
            .put("course", "演示课程").put("status", "未交")
            .put("endAt", System.currentTimeMillis() + 86_400_000L)
        org.json.JSONObject().put("connected", true).put("ready", true)
            .put("items", org.json.JSONArray().put(example))
    }
    NativeTasks(data, action = {}, primaryTab = true)
}

private data class Lesson(val name: String, val room: String, val start: LocalTime, val end: LocalTime)

private val lessons = listOf(
    Lesson("数据结构", "博睿楼 302", LocalTime.of(8, 0), LocalTime.of(9, 40)),
    Lesson("大学英语", "逸夫楼 206", LocalTime.of(10, 0), LocalTime.of(11, 40))
)

@Composable
private fun SchedulePreview() {
    var clock by rememberSaveable { mutableStateOf("07:42") }
    val now = LocalTime.parse(clock)
    val next = lessons.firstOrNull { now < it.end }
    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("今日日程", style = MaterialTheme.typography.headlineLarge)
        Text("示例课表 · 切换时间预览")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("07:42", "08:00", "09:40", "11:40").forEach { time ->
                FilterChip(selected = time == clock, onClick = { clock = time }, label = { Text(time) })
            }
        }
        if (next == null) Text("今天的课程已结束")
        lessons.forEach { lesson ->
            val colors = if (lesson == next) CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer
            ) else CardDefaults.cardColors()
            Card(Modifier.fillMaxWidth(), colors = colors) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${lesson.start} – ${lesson.end}")
                    Text(lesson.name, style = MaterialTheme.typography.titleLarge)
                    Text(lesson.room)
                    when {
                        now >= lesson.end -> Text("已结束")
                        now >= lesson.start -> Text("上课中")
                        lesson == next -> Text("还有 ${ChronoUnit.MINUTES.between(now, lesson.start)} 分钟上课")
                    }
                }
            }
        }
    }
}


@Composable
private fun WaterDemo(close: () -> Unit) {
    var dispensing by rememberSaveable { mutableStateOf(false) }
    var favorite by rememberSaveable { mutableStateOf(true) }
    var selected by rememberSaveable { mutableStateOf(false) }
    var finished by rememberSaveable { mutableStateOf(false) }
    var notice by rememberSaveable { mutableStateOf("") }
    val device = WaterFav("DEMO-01", "西区11号楼 · 6楼西1")
    fun select() { selected = true; finished = false; notice = "" }
    fun reset() { selected = false; finished = false; notice = "" }
    LaunchedEffect(dispensing) {
        if (dispensing) {
            delay(3500)
            finished = true
            dispensing = false
        }
    }
    val state = WaterNativeState(stage = WaterStage.READY, did = if (selected) device.did else "",
        favorites = if (favorite) listOf(device) else emptyList(),
        deviceName = device.label, online = 1, running = if (dispensing) 1 else 99,
        favorite = favorite, authorized = dispensing, pourEnded = finished, estimatedLiters = if (finished) .42 else null,
        bills = listOf(WaterBillRow("demo-receipt", "¥0.03", "08:12", "演示饮水机", 0, volumeMl = 268)),
        billsLoaded = true, todayCents = 3,
        message = if (dispensing) "模拟接水中…" else "")
    Column(Modifier.fillMaxSize().background(CampusServiceBackground()).safeDrawingPadding()
        .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CampusServiceBar("喝水 · 模拟", close) {
            TextButton({ reset() }, enabled = !dispensing) { Text("返回列表") }
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WaterDevicePanel(state, { select(); dispensing = true }, { finished = true; dispensing = false },
                { reset() }, { favorite = !favorite }, onScan = { select() }, onAlbum = { select() })
            WaterFavorites(state, { select() }, { notice = "演示模式不保存备注" }, { favorite = false })
            WaterReceipts(state) { notice = "这是演示账单，不连接慧生活。" }
            Text(notice.ifEmpty { "仅供预览，不连接设备，不扣费。" },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
