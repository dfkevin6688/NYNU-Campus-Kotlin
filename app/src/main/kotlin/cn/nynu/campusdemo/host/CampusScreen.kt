package cn.nynu.campusdemo

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter
import java.time.Instant
import cn.nynu.campusdemo.feature.profile.AccountPicker
import cn.nynu.campusdemo.feature.timetable.CampusRecovery
import cn.nynu.campusdemo.feature.timetable.CampusState
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.feature.profile.ProfileAction
import cn.nynu.campusdemo.feature.profile.ProfileInfo
import cn.nynu.campusdemo.feature.profile.ProfilePage
import cn.nynu.campusdemo.feature.profile.ProfileSheet
import cn.nynu.campusdemo.feature.home.Scene
import cn.nynu.campusdemo.designsystem.SceneArtImage
import cn.nynu.campusdemo.feature.academic.SchoolGateway
import cn.nynu.campusdemo.common.rememberResumedNow
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.feature.learning.rememberLocalLearningDashboard
import cn.nynu.campusdemo.core.model.validOwner
import cn.nynu.campusdemo.feature.profile.campusFontPercent

@Composable
internal fun CampusScreen(state: CampusState, vm: CampusViewModel, gateway: SchoolGateway, dark: Boolean,
                          profile: Boolean = false, edit: () -> Unit = {}, allowHomeEdit: Boolean = true,
                          showSchoolAccount: Boolean = false, onSchoolAccountShown: () -> Unit = {}) {
    val now = rememberResumedNow(30_000L)
    val date = now.atZone(campusZone).toLocalDate()
    val schedule = state.schedule
    val current = schedule?.weekAt(date)
    val owner = state.session.owner
    val context = androidx.compose.ui.platform.LocalContext.current
    var picker by remember(owner) { mutableStateOf(false) }
    var exit by remember { mutableStateOf(false) }
    var signInAgain by remember(owner) { mutableStateOf(false) }
    val login = state.login == LoginState.SignedOut || state.login == LoginState.Expired || signInAgain
    val palette = MaterialTheme.colorScheme
    val heading = when {
        login -> "重新登录"
        state.weekly -> "每周课表"
        else -> "今日课程"
    }
    val subtitle = date.format(DateTimeFormatter.ofPattern("M月d日")) + (current?.let { "   第 $it 周" } ?: "")
    if (owner.isEmpty()) {
        FirstLoginPage(state, dark, vm.loginHint, vm.schoolStatus?.let { it and 4 != 0 } ?: true,
            accounts = if (vm.accounts.isEmpty()) null else ({ picker = true }),
            cats = { context.openService(ServiceKind.CATS) },
            retry = { vm.retryRecovery(gateway) }
        ) { id, password, remember -> vm.sync(gateway, id, password, remember) }
    } else if (profile) {
        val tasks = rememberLocalLearningDashboard(state, date)
        val school = when (state.login) {
            LoginState.SignedIn -> "已登录"
            LoginState.Expired -> "已过期"
            LoginState.ReadFailure -> "读取失败"
            LoginState.Restoring -> "读取中"
            LoginState.SignedOut -> "未登录"
        }
        val info = ProfileInfo(state.session.name, owner, school, tasks.optBoolean("connected"),
            state.busy, tasks.optBoolean("cacheOpening"), schedule?.let {
                val stamp = it.synced.atZone(campusZone).format(DateTimeFormatter.ofPattern("MM月dd日 HH:mm"))
                "本机课表  ·  $stamp 更新" + if (it.outdated(now)) "  ·  已过期" else ""
            }, authRequired = tasks.optBoolean("authRequired"))
        var account by remember(owner) { mutableStateOf(false) }
        var exitMenu by remember(owner) { mutableStateOf(false) }
        LaunchedEffect(showSchoolAccount) {
            if (showSchoolAccount) {
                account = true
                onSchoolAccountShown()
            }
        }
        ProfilePage(info, allowHomeEdit = allowHomeEdit, notice = {
            if (state.busy || state.message.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                SchoolNotice(state, vm, gateway)
            }
        }) { action ->
            when (action) {
                ProfileAction.Account -> account = true
                ProfileAction.Edit -> if (allowHomeEdit) edit()
                ProfileAction.Sync -> if (state.login == LoginState.SignedIn) vm.sync(gateway, owner, "", false)
                    else account = true
                ProfileAction.Exit -> exitMenu = true
            }
        }
        if (account) ProfileSheet("学校统一认证", { account = false; signInAgain = false }) {
            if (state.busy || state.message.isNotBlank()) SchoolNotice(state, vm, gateway)
            if (login) {
                LoginForm(owner, vm.schoolStatus, state.busy) { id, password, remember ->
                    account = false
                    signInAgain = false
                    vm.sync(gateway, id, password, remember)
                }
                TextButton({
                    if (signInAgain) signInAgain = false else {
                        account = false
                        exitMenu = true
                    }
                }, Modifier.fillMaxWidth(), enabled = !state.busy) {
                    Text(if (signInAgain) "取消重新登录" else "退出或切换账号")
                }
            } else {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(state.session.name.ifBlank { "学校账号" }, fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleMedium)
                            Text(owner, color = palette.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        }
                        Surface(shape = RoundedCornerShape(50), color = palette.primary.copy(alpha = .09f)) {
                            Text(school, Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                color = palette.primary, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    HorizontalDivider(color = palette.onSurface.copy(alpha = .08f))
                    vm.schoolStatus?.let { status ->
                        val saved = status and 1 != 0
                        val remembers = status and 4 != 0
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                                Text("记住密码", fontWeight = FontWeight.Medium)
                                Text(when {
                                    remembers && saved -> "已加密保存，关闭后删除本机密码"
                                    remembers -> "下次登录时加密保存"
                                    else -> "仅在本机加密保存"
                                }, style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant)
                            }
                            Switch(remembers, vm::setSchoolRemember, enabled = !state.busy)
                        }
                        if (status and 3 == 1) TextButton({ vm.setSchoolRemember(true) }, enabled = !state.busy) {
                            Text("恢复自动续登")
                        }
                    }
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (state.login == LoginState.SignedIn) {
                            FilledTonalButton({ signInAgain = true }, Modifier.weight(1f).fillMaxHeight(),
                                enabled = !state.busy, contentPadding = PaddingValues(10.dp)) { Text("重新登录") }
                        }
                        Button({
                            account = false
                            vm.sync(gateway, owner, "", false, sessionOnly = true)
                        }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = !state.busy,
                            contentPadding = PaddingValues(10.dp)) { Text("刷新登录状态") }
                    }
                }
            }
        }
        if (exitMenu) ProfileSheet("退出或切换账号", { exitMenu = false }) {
            TextButton({ exitMenu = false; picker = true }, Modifier.fillMaxWidth(), enabled = !state.busy) {
                Text("切换或管理已保存账号")
            }
            TextButton({ exitMenu = false; exit = true }, Modifier.fillMaxWidth(), enabled = !state.busy) {
                Text("退出当前账号", color = palette.error)
            }
        }
    } else LazyColumn(Modifier.fillMaxSize().background(palette.background).imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally, contentPadding = PaddingValues(bottom = 114.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Box(Modifier.fillMaxWidth().heightIn(min = 314.dp)) {
                SceneArtImage(Scene.Lake, dark,
                    Modifier.matchParentSize().alpha(if (dark) .48f else 1f),
                    contentScale = ContentScale.FillBounds, contentDescription = null,
                    alignment = Alignment.BottomCenter)
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(
                    if (dark) palette.background else Color.Transparent, Color.Transparent, Color.Transparent, Color.Transparent, palette.background),
                    startY = 0f, endY = Float.POSITIVE_INFINITY)))
                Column(Modifier.statusBarsPadding().padding(horizontal = 24.dp, vertical = 22.dp)) {
                    Text(subtitle, fontSize = 15.sp, color = palette.onSurface)
                    Spacer(Modifier.height(9.dp))
                    Text(heading, fontSize = 33.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold,
                        color = palette.onSurface)
                }
            }
        }
        if (state.busy || state.message.isNotBlank()) item { SchoolNotice(state, vm, gateway) }
        if (login) item {
            LoginForm(owner, vm.schoolStatus, state.busy) { account, password, remember ->
                signInAgain = false
                vm.sync(gateway, account, password, remember)
            }
        }
        if (login) item {
            TextButton({ picker = true }, enabled = !state.busy) { Text("学校账号管理") }
        }
        if (schedule == null || current == null) item {
            Glass {
                Text(if (schedule == null) "本机还没有课表" else "当前日期不在已缓存的学期内")
                Text("联网同步后可离线查看课程。", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (!login) item {
            FilledTonalButton({ vm.sync(gateway, owner, "", false) }, enabled = !state.busy) { Text("同步课表") }
        }
        if (login) item { TextButton({ exit = true }, enabled = !state.busy) { Text("退出或切换账号") } }
        item { Spacer(Modifier.navigationBarsPadding()) }
    }
    if (picker && !state.busy) AccountPicker(owner, vm.accounts,
        onSelect = { picker = false; vm.selectAccount(gateway, it) },
        onRemove = { picker = false; vm.selectAccount(gateway, it, remove = true) },
        onDismiss = { picker = false })
    if (exit) AlertDialog(onDismissRequest = { exit = false }, title = { Text("退出校园账号？") },
        text = { Text("将清除原生开发版的课表、成绩、轨迹、培养方案、教室目录、组件、服务账号和本机登录状态。请先处理未完成的洗衣或喝水订单，退出不会取消订单。") },
        confirmButton = { TextButton({ exit = false; vm.logout(gateway) }) { Text("退出登录") } },
        dismissButton = { TextButton({ exit = false }) { Text("取消") } })
}

@Composable
internal fun Glass(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    val dark = isSystemInDarkTheme()
    Surface(Modifier.widthIn(max = 580.dp).fillMaxWidth().padding(horizontal = 14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = .88f), shape = shape,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, Color.White.copy(alpha = if (dark) .16f else .94f))) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
private fun LoginForm(owner: String, status: Int?, busy: Boolean, login: (String, String, Boolean) -> Unit) {
    var secret by remember(owner) { mutableStateOf("") }
    var rememberPassword by rememberSaveable(owner, status) { mutableStateOf(status == null || status and 4 != 0) }
    val focus = LocalFocusManager.current
    val valid = validOwner(owner) && secret.isNotEmpty() && !busy
    val submit = {
        if (valid) {
            focus.clearFocus()
            login(owner, secret, rememberPassword)
            secret = ""
        }
    }
    Glass {
        Text("学号  $owner", fontWeight = FontWeight.SemiBold)
        OutlinedTextField(secret, { if (it.length <= 256) secret = it }, Modifier.fillMaxWidth(),
            label = { Text("统一认证密码") }, singleLine = true, enabled = !busy,
            visualTransformation = PasswordVisualTransformation(), shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }))
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !busy) {
            rememberPassword = !rememberPassword
        }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(rememberPassword, null, enabled = !busy)
            Spacer(Modifier.width(10.dp))
            Text("在本机加密记住密码")
        }
        Button(submit, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = valid) { Text("登录并同步课表") }
    }
}

@Composable
private fun SchoolNotice(state: CampusState, vm: CampusViewModel, gateway: SchoolGateway) {
    val palette = MaterialTheme.colorScheme
    Glass {
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(state.progress.ifBlank { state.message }, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = if (state.busy || state.message == "学校会话已更新。") palette.primary else palette.error)
        if (state.recoveryAction != CampusRecovery.None) {
            TextButton({ vm.retryRecovery(gateway) }) { Text(state.recoveryButtonLabel) }
        }
    }
}

@Composable
internal fun CampusAppearance(dark: Boolean, content: @Composable () -> Unit) {
    val current = androidx.compose.ui.platform.LocalDensity.current
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val scale = campusFontPercent()
    val mode = if (dark) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
    val effective = remember(config, dark) {
        android.content.res.Configuration(config).apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
        }
    }
    CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(
            current.density, current.fontScale * scale / 100f),
        androidx.compose.ui.platform.LocalConfiguration provides effective,
        content = content
    )
}

