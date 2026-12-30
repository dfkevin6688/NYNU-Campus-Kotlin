package cn.nynu.campusdemo.feature.profile

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import cn.nynu.campusdemo.feature.learning.LearningAccountBody
import kotlin.math.roundToInt
import cn.nynu.campusdemo.CampusActivity
import cn.nynu.campusdemo.common.CampusSyncActions
import cn.nynu.campusdemo.Destination
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.feature.home.HomePreferences
import cn.nynu.campusdemo.LEARNING_ACCOUNT_DESTINATION
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.common.NativeStats
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.designsystem.SceneArtImage
import cn.nynu.campusdemo.ServiceSyncRecords
import cn.nynu.campusdemo.WidgetGallery
import cn.nynu.campusdemo.openService
import cn.nynu.campusdemo.startup.rememberFirstFramePassed
import cn.nynu.campusdemo.serviceValue
import cn.nynu.campusdemo.services
import androidx.core.net.toUri

internal data class ProfileInfo(
    val name: String,
    val owner: String,
    val school: String,
    val connected: Boolean,
    val busy: Boolean = false,
    val opening: Boolean = false,
    val scheduleStamp: String? = null,
    val authRequired: Boolean = false,
) {
    val learningReady get() = connected && !authRequired && !opening
    val learningStatus get() = when {
        opening -> "读取中"
        authRequired -> "需验证"
        connected -> "已登录"
        else -> "未登录"
    }
}

internal enum class ProfileAction { Account, Sync, Edit, Exit }

private enum class ProfilePanel(val title: String) {
    Logs("同步记录"), Services("其他服务账号"), Theme("外观主题"),
    Font("字体大小"), Startup("启动页面"), Widgets("桌面小组件"), RandomScene("随机首页背景图"),
    Learning("学习通设置"), Data("数据与同步"), About("关于南师一览")
}

private val cardShape = RoundedCornerShape(22.dp)
private val lakeBlue = Color(0xff166bb6)
private val teal = Color(0xff007a73)
private val violet = Color(0xff7752b3)
private val copper = Color(0xffa95b22)
private val displayModes = listOf("跟随系统", "浅色", "深色")
private const val check = "M4 12L10 18L20 6"
private const val shield = "M12 2L21 6V11Q21 18 12 22Q3 18 3 11V6ZM8 12L11 15L16 9"
private const val widgets = "M3 3H10V10H3ZM14 3H21V10H14ZM3 14H10V21H3ZM17.5 14V21M14 17.5H21"
private const val paletteMark = "M20 13A9 9 0 1 0 11 21C16 21 12 15 16 15Q20 15 20 13ZM7 11h.1M10 7h.1M15 8h.1"
private const val letters = "M2 19L8 5L14 19M4 15H12M16 11Q22 8 22 13V19M22 14Q15 13 16 17Q17 21 22 18"
private const val feedback = "M5 4H19Q21 4 21 6V15Q21 17 19 17H11L5 21V17Q3 17 3 15V6Q3 4 5 4ZM8 9H16M8 13H13"
private const val information = "M3 12A9 9 0 1 1 21 12A9 9 0 1 1 3 12M12 8V8.2M12 12V16"
private const val turn = "M4 10A8 8 0 0 1 18 6L21 9M21 4V9H16M20 14A8 8 0 0 1 6 18L3 15M3 20V15H8"
private const val pictureMark = "M4 5H20Q22 5 22 7V17Q22 19 20 19H4Q2 19 2 17V7Q2 5 4 5ZM2 16L8 10L12 14L15 11L22 17M7 9H7.1"

internal fun maskedProfileId(owner: String): String {
    val id = owner.trim()
    return if (id.length <= 4) "••••" else id.take(2) + "•".repeat((id.length - 4).coerceAtMost(8)) + id.takeLast(2)
}

@Composable
internal fun ProfilePage(
    info: ProfileInfo,
    notice: @Composable () -> Unit = {},
    allowHomeEdit: Boolean = true,
    act: (ProfileAction) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.services() }
    val homePrefs = remember(context) { HomePreferences(context.applicationContext) }
    val randomScene by homePrefs.randomEnabled.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    val appearance = serviceValue("appearance").takeIf { it in displayModes } ?: displayModes.first()
    val launchName = serviceValue("launch")
    val launch = Destination.entries.firstOrNull { it.name == launchName } ?: Destination.Home
    val font = campusFontPercent()
    val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    var panel by remember(info.owner) { mutableStateOf<ProfilePanel?>(null) }
    var accountSheet by remember(info.owner) { mutableStateOf(false) }
    var otherAccount by remember(info.owner) { mutableStateOf<OtherServiceAccount?>(null) }
    val accountHost = (context as? CampusActivity)?.learningAccount
    val updater = CampusActivity.lastAppUpdate
    val color = MaterialTheme.colorScheme
    val tasksEnabled = !info.busy && !info.opening
    fun route(module: String, command: String = "") {
        panel = null
        context.openService(module, command)
    }
    fun choose(key: String, value: String) {
        prefs.edit { putString(key, value) }
        panel = null
    }
    val account = { act(ProfileAction.Account) }
    // 其他条目都是底部菜单；学习通账号也改为底部菜单（独立窗口仅作无法创建宿主时的兜底）。
    val learningAccount = {
        panel = null
        if (accountHost != null) {
            accountSheet = true
            accountHost.open()
        } else route("tasks", LEARNING_ACCOUNT_DESTINATION)
    }
    // First-frame split: LakeIdentity is the above-the-fold shell; mount the settings groups on
    // the next frame so entering 我的 does not compose and measure all visible groups at once.
    val groupsReady = rememberFirstFramePassed()
    LazyColumn(Modifier.fillMaxSize().background(color.background).navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally, contentPadding = PaddingValues(bottom = 104.dp)) {
        item("identity") { LakeIdentity(info, account) }
        if (groupsReady) {
            item("notice") { notice() }
            item("actions") {
                ProfileGroup {
                    CampusSyncActions(info.learningReady, info.busy, info.opening,
                        onSchedule = { act(ProfileAction.Sync) },
                        onTasks = { route("tasks", it) }, onRecords = { panel = ProfilePanel.Logs })
                }
            }
            item("accounts") {
                ProfileGroup("账号与服务") {
                    OptionRow(shield, lakeBlue, "学校统一认证", info.school, enabled = !info.busy, click = account)
                    Rule()
                    OptionRow(Glyph.book, violet, "学习通账号",
                        info.learningStatus,
                        enabled = tasksEnabled, click = learningAccount)
                    Rule()
                    OptionRow(Glyph.user, teal, "其他服务账号", enabled = !info.busy) { panel = ProfilePanel.Services }
                }
            }
            item("customize") {
                ProfileGroup("个性化") {
                    if (allowHomeEdit) {
                        OptionRow(Glyph.edit, copper, "首页自定义") { act(ProfileAction.Edit) }
                        Rule()
                    }
                    OptionRow(pictureMark, copper, "随机首页背景图", if (randomScene) "已开启" else "已关闭") {
                        panel = ProfilePanel.RandomScene
                    }
                    Rule()
                    OptionRow(paletteMark, violet, "外观主题", appearance) { panel = ProfilePanel.Theme }
                    Rule()
                    OptionRow(letters, lakeBlue, "字体大小", "$font%") { panel = ProfilePanel.Font }
                    Rule()
                    OptionRow(Glyph.home, teal, "启动页面", launch.title) { panel = ProfilePanel.Startup }
                    Rule()
                    OptionRow(widgets, lakeBlue, "桌面小组件") { panel = ProfilePanel.Widgets }
                }
            }
            item("general") {
                ProfileGroup("通用") {
                    OptionRow(Glyph.tasks, violet, "学习通设置", enabled = tasksEnabled) { panel = ProfilePanel.Learning }
                    Rule()
                    OptionRow(turn, teal, "数据与同步") { panel = ProfilePanel.Data }
                    Rule()
                    OptionRow(feedback, copper, "意见反馈") { route("feedback") }
                    Rule()
                    // message 优先：检查/下载中与安装失败都必须能看到原因，
                    // 否则 available 恒为 true 会把失败提示永久遮蔽（0.1.2 修正）。
                    val updateValue = when {
                        updater == null -> "暂不可用"
                        updater.message.isNotBlank() -> updater.message
                        updater.available -> "发现 ${updater.targetVersion}"
                        else -> "点击检查最新版本"
                    }
                    OptionRow(Glyph.arrow, lakeBlue, "检查更新", updateValue, wideValue = true,
                        enabled = updater != null && !updater.busy) { updater?.check() }
                    if (updater?.available == true) {
                        Rule()
                        OptionRow(Glyph.bolt, teal, "下载并安装", updater.targetVersion,
                            enabled = !updater.busy) { updater.install() }
                    }
                    Rule()
                    OptionRow(information, lakeBlue, "关于南师一览", version) { panel = ProfilePanel.About }
                }
            }
            item("exit") {
                ProfileGroup {
                    Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = !info.busy, role = Role.Button) {
                        act(ProfileAction.Exit)
                    }, contentAlignment = Alignment.Center) {
                        Text("退出或切换账号", color = color.error, fontSize = 16.sp)
                    }
                }
            }
        }
    }
    panel?.let { current ->
        ProfileSheet(current.title, { panel = null }) {
            when (current) {
                ProfilePanel.Theme -> ThemeChoices(appearance) { choose("appearance", it) }
                ProfilePanel.Font -> FontChoice(font) { prefs.edit { putString("scale", it.toString()) } }
                ProfilePanel.Startup -> Destination.entries.forEach { dest ->
                    OptionRow(dest.path, lakeBlue, dest.title, checked = dest == launch) { choose("launch", dest.name) }
                }
                ProfilePanel.RandomScene -> RandomSceneChoices(randomScene) { enabled ->
                    scope.launch { runCatching { homePrefs.setRandomScene(enabled) } }
                }
                ProfilePanel.Widgets -> WidgetGallery()
                ProfilePanel.Logs -> {
                    info.scheduleStamp?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = color.primary) }
                    ServiceSyncRecords()
                }
                ProfilePanel.Services -> {
                    OptionRow(Glyph.washer, teal, "U净洗衣机") {
                        panel = null
                        otherAccount = OtherServiceAccount.Ujing
                    }
                    OptionRow(Glyph.drop, lakeBlue, "慧生活喝水") {
                        panel = null
                        otherAccount = OtherServiceAccount.Water
                    }
                }
                ProfilePanel.Learning -> {
                    OptionRow(Glyph.user, violet, "学习通账号", enabled = tasksEnabled, click = learningAccount)
                    if (info.learningReady) {
                        OptionRow(Glyph.book, lakeBlue, "课程范围", enabled = tasksEnabled) { route("tasks", "scope") }
                        OptionRow(Glyph.tasks, teal, "全量查找", enabled = tasksEnabled) { route("tasks", "full") }
                    }
                }
                ProfilePanel.Data -> ProfileDataChoices()
                ProfilePanel.About -> ProfileAboutChoices(version)
            }
        }
    }
    if (accountSheet && accountHost != null) {
        // 官方验证/登录页显示时让位给 WebView（覆盖层由宿主隐藏），结束后菜单自动回来展示结果。
        if (!accountHost.verifying) {
            ProfileSheet("学习通账号", {
                if (!accountHost.dismiss()) accountSheet = false
            }) {
                LearningAccountBody(accountHost.state, accountHost.progress, accountHost.feedback,
                    accountHost.actions, Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    checking = accountHost.checking)
            }
        }
        DisposableEffect(accountHost) {
            onDispose { accountHost.close() }
        }
    }
    otherAccount?.let { current ->
        OtherServiceAccountSheet(current) { otherAccount = null }
    }
}

@Composable
private fun LakeIdentity(info: ProfileInfo, open: () -> Unit) {
    val dark = isSystemInDarkTheme()
    val color = MaterialTheme.colorScheme
    val sky = if (dark) Color(0xff102338) else Color(0xffcee9ff)
    val inset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(inset + 162.dp)) {
            SceneArtImage(Scene.Lake, dark, Modifier.matchParentSize(),
                contentScale = ContentScale.Crop, contentDescription = null, alignment = Alignment.BottomCenter)
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to sky, .52f to sky.copy(alpha = .05f), 1f to color.background)))
            Text("我的", Modifier.padding(start = 22.dp, top = inset + 12.dp).semantics { heading() },
                fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold, color = color.onSurface)
        }
        Surface(Modifier.align(Alignment.TopCenter).padding(top = inset + 104.dp).widthIn(max = 580.dp)
            .fillMaxWidth().padding(horizontal = 16.dp), shape = cardShape, color = color.surface) {
            Box(Modifier.clickable(enabled = !info.busy, role = Role.Button, onClickLabel = "学校账号管理", onClick = open)) {
                SceneArtImage(Scene.Library, dark,
                    Modifier.align(Alignment.BottomEnd).size(148.dp, 98.dp).alpha(if (dark) .19f else .105f),
                    contentScale = ContentScale.Crop, contentDescription = null, alignment = Alignment.BottomEnd)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CampusAvatar()
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(info.name.ifBlank { "姓名待同步" }, fontWeight = FontWeight.Bold,
                            fontSize = 20.sp, lineHeight = 26.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(maskedProfileId(info.owner), color = color.primary, fontSize = 14.sp,
                            lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("南阳师范学院", fontSize = 13.sp, lineHeight = 18.sp, color = color.onSurface.copy(.74f))
                    }
                    Mark(Glyph.arrow, 16.dp, color.onSurface.copy(.65f))
                }
            }
        }
    }
}

@Composable
private fun CampusAvatar() {
    val face = remember { Path().apply {
        moveTo(10f, 30f); lineTo(10f, 10f); quadraticTo(11f, 6f, 24f, 17f)
        quadraticTo(32f, 15f, 40f, 17f); quadraticTo(54f, 6f, 54f, 10f)
        lineTo(54f, 30f); cubicTo(63f, 53f, 43f, 55f, 32f, 55f)
        cubicTo(21f, 55f, 1f, 53f, 10f, 30f); close()
    } }
    Canvas(Modifier.size(60.dp).background(Color(0xffd3ebf9), CircleShape)) {
        scale(size.width / 64f, pivot = Offset.Zero) {
            val ink = Color(0xff493840)
            drawPath(face, Color(0xffffb560))
            drawOval(Color(0xfffff7e9), Offset(15f, 32f), androidx.compose.ui.geometry.Size(34f, 23f))
            for (x in listOf(21f, 43f)) {
                drawCircle(ink, 2.5f, Offset(x, 32f))
                drawCircle(Color(0xffff9482), 2.9f, Offset(if (x < 32f) 15f else 49f, 39f))
            }
            for (x in listOf(26f, 32f, 38f))
                drawLine(Color(0xffda8038), Offset(x, 18f), Offset(x, if (x == 32f) 24f else 22f), 2.7f, StrokeCap.Round)
            drawCircle(ink, 2f, Offset(32f, 39f))
            drawLine(ink, Offset(28f, 43f), Offset(32f, 40f), 1.6f, StrokeCap.Round)
            drawLine(ink, Offset(36f, 43f), Offset(32f, 40f), 1.6f, StrokeCap.Round)
        }
    }
}

@Composable
private fun ProfileGroup(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 16.dp).padding(top = 18.dp)) {
        if (title != null) Text(title, Modifier.padding(start = 8.dp, bottom = 7.dp).semantics { heading() },
            fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface.copy(.72f))
        Surface(Modifier.fillMaxWidth(), shape = cardShape, color = MaterialTheme.colorScheme.surface) {
            Column(content = content)
        }
    }
}

@Composable
private fun Rule() {
    HorizontalDivider(Modifier.padding(start = 60.dp), color = MaterialTheme.colorScheme.onSurface.copy(.085f))
}

@Composable
private fun OptionRow(
    icon: String, tint: Color, name: String, value: String = "", enabled: Boolean = true,
    checked: Boolean? = null, wideValue: Boolean = false, click: () -> Unit,
) {
    val color = MaterialTheme.colorScheme
    val accent = if (isSystemInDarkTheme()) lerp(tint, Color.White, .53f) else tint
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .clickable(enabled = enabled, role = if (checked == null) Role.Button else Role.RadioButton, onClick = click)
        .semantics { if (checked != null) selected = checked }
        .padding(horizontal = 14.dp, vertical = 8.dp).alpha(if (enabled) 1f else .58f),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).background(accent.copy(.12f), RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
            Mark(icon, 20.dp, accent)
        }
        Spacer(Modifier.width(12.dp))
        Text(name, Modifier.weight(1f), fontSize = 16.sp, lineHeight = 22.sp, color = color.onSurface)
        if (value.isNotEmpty()) Text(value, Modifier.padding(start = 5.dp).widthIn(max = if (wideValue) 190.dp else 100.dp),
            fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.End,
            color = color.onSurface.copy(.72f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(7.dp))
        when (checked) {
            null -> Mark(Glyph.arrow, 15.dp, color.onSurface.copy(.48f))
            true -> Mark(check, 22.dp, color.primary)
            false -> Spacer(Modifier.width(22.dp))
        }
    }
}

/** Settings sheet rows intentionally reuse the same flat list language as 学习通设置. */
@Composable
private fun SheetHint(text: String) {
    Text(
        text,
        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun RandomSceneChoices(enabled: Boolean, toggle: (Boolean) -> Unit) {
    OptionRow(pictureMark, copper, "每次打开随机换一张首页背景", if (enabled) "开启" else "关闭", checked = enabled) {
        toggle(!enabled)
    }
    SheetHint("开启后每次启动 App 会从 ${Scene.entries.size} 张校园风景里随机选一张（不会与当前背景重复），开启时立即切换一次；关闭后保留当前背景，可在首页自定义里重新选择。")
}

@Composable
private fun ProfileDataChoices() {
    val context = LocalContext.current
    val prefs = context.services()
    val autoOn = serviceValue("auto", "") != "false"
    val statsOn = serviceValue("stats", "") == "true"
    OptionRow(turn, teal, "学习通自动同步", if (autoOn) "开启" else "关闭", checked = autoOn) {
        prefs.edit { putString("auto", if (autoOn) "false" else "true") }
    }
    SheetHint("首次同步后，回到首页或打开待办时按需检查收件箱和课程。")
    OptionRow(shield, lakeBlue, "共享使用统计", if (statsOn) "开启" else "关闭", checked = statsOn) {
        NativeStats.setEnabled(context, !statsOn)
        if (!statsOn) NativeStats.record(context, "open", "app")
    }
    SheetHint("统计设备标识、应用版本、启动和功能使用次数，以及登录和同步是否成功。不会上传密码或课表内容。")
}

@Composable
private fun ProfileAboutChoices(version: String) {
    val context = LocalContext.current
    var linkFailed by remember { mutableStateOf(false) }
    Text(
        "南师一览 · $version",
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
        color = MaterialTheme.colorScheme.onSurface,
    )
    SheetHint("Kotlin + Jetpack Compose 原生版。旧 Java / WebView 版本已停止维护。")
    OptionRow(Glyph.book, violet, "在 GitHub 查看项目", "GitHub") {
        linkFailed = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/dfkevin6688/NYNU-Campus-Kotlin".toUri()))
        }.isFailure
    }
    if (linkFailed) SheetHint("没有可用的浏览器")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileSheet(title: String, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).semantics { heading() },
                fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 29.sp)
            content()
        }
    }
}

@Composable
private fun ThemeChoices(current: String, choose: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        displayModes.forEachIndexed { index, mode ->
            val active = mode == current
            val color = MaterialTheme.colorScheme
            val shape = RoundedCornerShape(15.dp)
            Column(Modifier.weight(1f).clip(shape).clickable(role = Role.RadioButton) { choose(mode) }
                .semantics { selected = active }.padding(3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(104.dp).clip(shape)) {
                    // Show both appearances on the same campus scene for the automatic option.
                    Row(Modifier.matchParentSize()) {
                        when (index) {
                            0 -> { PreviewHalf(false, Modifier.weight(1f)); PreviewHalf(true, Modifier.weight(1f)) }
                            1 -> PreviewHalf(false, Modifier.weight(1f))
                            else -> PreviewHalf(true, Modifier.weight(1f))
                        }
                    }
                    if (active) {
                        Box(Modifier.matchParentSize().border(2.dp, color.primary, shape))
                        Box(Modifier.padding(7.dp).size(21.dp).background(color.primary, CircleShape),
                            contentAlignment = Alignment.Center) { Mark(check, 14.dp, color.onPrimary) }
                    }
                }
                Text(mode, Modifier.padding(vertical = 9.dp), textAlign = TextAlign.Center,
                    fontSize = 14.sp, lineHeight = 19.sp, color = if (active) color.primary else color.onSurface)
            }
        }
    }
}

@Composable
private fun PreviewHalf(dark: Boolean, modifier: Modifier) {
    val paper = if (dark) Color(0xff192f46) else Color.White
    val accent = if (dark) Color(0xff94cfff) else lakeBlue
    Column(modifier.fillMaxHeight().background(if (dark) Color(0xff102338) else Color(0xffe3effd))) {
        SceneArtImage(Scene.Lake, dark, Modifier.fillMaxWidth().height(50.dp),
            contentScale = ContentScale.Crop, contentDescription = null, alignment = Alignment.BottomCenter)
        Column(Modifier.padding(6.dp).fillMaxWidth().background(paper, RoundedCornerShape(6.dp)).padding(5.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.fillMaxWidth(.54f).height(5.dp).background(accent, CircleShape))
            repeat(2) { Box(Modifier.fillMaxWidth(if (it == 0) 1f else .77f).height(4.dp).background(accent.copy(.22f), CircleShape)) }
        }
    }
}

/** 应用字体缩放默认值：未设置过「字体大小」时按 100% 显示。 */
private const val defaultFontPercent = 100

@Composable
internal fun campusFontPercent() =
    serviceValue("scale", defaultFontPercent.toString()).toIntOrNull()?.coerceIn(85, 145) ?: defaultFontPercent

@Composable
private fun FontChoice(current: Int, save: (Int) -> Unit) {
    var preview by remember(current) { mutableIntStateOf(current) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    Column(Modifier.padding(horizontal = 16.dp)) {
        Surface(Modifier.fillMaxWidth(), shape = cardShape, color = MaterialTheme.colorScheme.background) {
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                Density(density.density, density.fontScale * preview / current)) {
                Column(Modifier.padding(18.dp)) {
                    Text("南师一览", fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
                    Text("今天也要元气满满。", fontSize = 15.sp, lineHeight = 22.sp)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("A", fontSize = 13.sp)
            Slider(value = preview.toFloat(), onValueChange = { preview = it.roundToInt() },
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics {
                    contentDescription = "字体大小"; stateDescription = "$preview%"
                },
                valueRange = 85f..145f, steps = 11, onValueChangeFinished = { save(preview) })
            Text("A", fontSize = 22.sp)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("$preview%", Modifier.weight(1f), fontWeight = FontWeight.Bold)
            TextButton({ preview = defaultFontPercent; save(defaultFontPercent) }) { Text("恢复默认") }
        }
    }
}
