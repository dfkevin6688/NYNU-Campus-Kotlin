package cn.nynu.campusdemo

import android.content.Context
import android.content.Intent
import android.hardware.ConsumerIrManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import cn.nynu.campusdemo.common.CampusImageCaches
import cn.nynu.campusdemo.common.CampusWindowTheme
import cn.nynu.campusdemo.feature.library.CatalogueAccess
import cn.nynu.campusdemo.feature.library.CatalogueScreen
import cn.nynu.campusdemo.feature.library.CatalogueViewModel
import cn.nynu.campusdemo.feature.home.Climate
import cn.nynu.campusdemo.feature.home.ClimateEditOutcome
import cn.nynu.campusdemo.feature.home.ClimateFrameQueue
import cn.nynu.campusdemo.feature.home.ClimatePanel
import cn.nynu.campusdemo.feature.home.ClimateSendOutcome
import cn.nynu.campusdemo.feature.feedback.FeedbackViewModel
import cn.nynu.campusdemo.common.GreeEncoder
import cn.nynu.campusdemo.feature.feedback.NativeFeedback
import cn.nynu.campusdemo.common.NativeStats
import cn.nynu.campusdemo.designsystem.ServiceTheme
import cn.nynu.campusdemo.designsystem.rememberServiceDarkMode
import cn.nynu.campusdemo.feature.library.openCataloguePersonal
import cn.nynu.campusdemo.feature.home.sendClimateFrame
import cn.nynu.campusdemo.feature.home.offerClimateEdit
import cn.nynu.campusdemo.feature.academic.combinedTimings
import cn.nynu.campusdemo.core.model.campusZone
import cn.nynu.campusdemo.host.suppressCampusCloseTransition

class ToolsActivity : ComponentActivity() {
    private val catalogue: CatalogueViewModel by viewModels()
    private val feedback: FeedbackViewModel by viewModels()

    override fun finish() {
        super.finish()
        suppressCampusCloseTransition()
    }

    override fun finishAfterTransition() {
        super.finishAfterTransition()
        suppressCampusCloseTransition()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        CampusImageCaches.trim(level)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(CampusWindowTheme.themedContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val module = intent.getStringExtra("module").orEmpty()
        val descriptor = ServiceRegistry.find(module)
        if (descriptor == null || descriptor.surface != CampusServiceSurface.TOOL) { finish(); return }
        val access = when (descriptor.kind) {
            ServiceKind.CATALOGUE -> CatalogueAccess.Member
            ServiceKind.GUEST_CATALOGUE -> CatalogueAccess.Guest
            else -> null
        }
        val books = access?.let { catalogue.controller(it) }
        enableEdgeToEdge()
        setContent {
            CampusWindowTheme.SystemBars(rememberServiceDarkMode())
            ServiceTheme {
                CampusServiceEntrance {
                    Surface(
                        Modifier.fillMaxSize().background(CampusServiceBackground()),
                        color = androidx.compose.ui.graphics.Color.Transparent,
                    ) {
                        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            CampusServiceBar(
                                title = if (books != null) "馆藏查询" else descriptor.displayName,
                                onBack = { if (books?.back() != true) finish() },
                            ) {
                                if (access == CatalogueAccess.Member) {
                                    CampusServiceAction("我的借阅", { openCataloguePersonal(this@ToolsActivity) })
                                }
                            }
                            when (descriptor.kind) {
                                ServiceKind.CATALOGUE, ServiceKind.GUEST_CATALOGUE -> CatalogueScreen(checkNotNull(books))
                                // 空调页占满剩余一屏，不上下滑动。
                                ServiceKind.CLIMATE -> Box(Modifier.fillMaxWidth().weight(1f)) { ClimateRemote() }
                                ServiceKind.SETTINGS -> ServiceSettings()
                                ServiceKind.FEEDBACK -> Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp)) {
                                    NativeFeedback(feedback)
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ClimateRemote() {
    val context = LocalContext.current
    val prefs = context.services()
    val frames = remember { ClimateFrameQueue(Climate.restore(prefs.getString("climate", "").orEmpty())) }
    var state by remember { mutableStateOf(frames.desired) }
    var supported by remember { mutableStateOf<Boolean?>(null) }
    var message by remember { mutableStateOf("") }
    // Only the notification is conflated. Edits have already run against the latest desired frame.
    val changes = remember { Channel<Unit>(Channel.CONFLATED) }
    DisposableEffect(changes) { onDispose { changes.cancel() } }
    LaunchedEffect(Unit) {
        val ir = withContext(Dispatchers.IO) {
            runCatching { context.getSystemService(ConsumerIrManager::class.java)?.takeIf { it.hasIrEmitter() } }
                .getOrNull()
        }
        supported = ir != null
        if (ir == null) return@LaunchedEffect
        for (signal in changes) {
            val next = frames.begin() ?: continue
            val outcome = withContext(Dispatchers.IO) {
                sendClimateFrame(next.state,
                    transmit = { ir.transmit(38000, GreeEncoder.pattern(GreeEncoder.encode(it))) },
                    persist = { frame -> prefs.edit { putString("climate", frame.json()) } })
            }
            if (frames.complete(next.ticket, outcome.sent) == true) {
                state = frames.desired
                message = when (outcome) {
                    ClimateSendOutcome.SENT -> "已发送红外信号"
                    ClimateSendOutcome.SENT_NOT_SAVED -> "已发送红外信号，但设置未保存"
                    ClimateSendOutcome.FAILED -> "发送失败，请检查设备"
                }
            }
        }
    }
    if (supported == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else Column(Modifier.fillMaxSize()) {
        ClimatePanel(state, message) { edit ->
            when (offerClimateEdit(supported, frames, edit)) {
                ClimateEditOutcome.NO_EMITTER ->
                    Toast.makeText(context, "此设备无红外", Toast.LENGTH_SHORT).show()
                ClimateEditOutcome.QUEUED -> {
                    state = frames.desired
                    message = ""
                    changes.trySend(Unit)
                }
                ClimateEditOutcome.UNCHANGED -> Unit
            }
        }
    }
}

@Composable
private fun ServiceSwitch(key: String, label: String, default: Boolean) {
    val context = LocalContext.current
    val prefs = context.services()
    val current = serviceValue(key).toBooleanStrictOrNull()
    val pending = current == null && serviceValue("scope").isNotEmpty() && serviceValue("auto").isEmpty()
    fun choose(enabled: Boolean) {
        if (key == "stats") {
            NativeStats.setEnabled(context, enabled)
        } else {
            prefs.edit { putString(key, enabled.toString()) }
        }
        if (key == "stats" && enabled) NativeStats.record(context, "open", "app")
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (pending) {
            TextButton({ choose(true) }) { Text("开启") }
            TextButton({ choose(false) }) { Text("关闭") }
        } else Switch(current ?: default, ::choose)
    }
    if (pending)
        Text("沿用原设置，打开一次学习通后可读取已有选择。", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ServiceSettings() {
    val context = LocalContext.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ServiceDataSettings()
        ServiceSyncRecords()
        ServiceAbout(version)
    }
}

@Composable
internal fun ServiceDataSettings() {
    val context = LocalContext.current
    Glass {
        ServiceSwitch("auto", "学习通自动同步", true)
        Text("首次同步后，回到首页或打开待办时按需检查收件箱和课程。", style = MaterialTheme.typography.bodySmall)
        TextButton({ context.openService(ServiceKind.LEARNING, "manage") }) { Text("学习通登录与会话") }
    }
    Glass {
        ServiceSwitch("stats", "共享使用统计", false)
        Text("统计设备标识、应用版本、启动和功能使用次数，以及登录和同步是否成功。不会上传密码或课表内容。",
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun ServiceSyncRecords() {
    val raw = serviceValue("timings")
    val school = serviceValue("schoolTimings")
    val records = remember(raw, school) { combinedTimings(raw, school) }
    Glass {
        Text("最近同步耗时", style = MaterialTheme.typography.titleMedium)
        if (records.length() == 0) Text("暂无服务同步记录")
        for (index in 0 until records.length()) {
            val row = records.optJSONObject(index) ?: continue
            val time = Instant.ofEpochMilli(row.optLong("at")).atZone(campusZone)
                .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
            val mode = if (row.optBoolean("automatic")) "自动" else "手动"
            Text("${row.optString("name")} · $mode · $time · ${row.optLong("ms")} ms")
            val phases = row.optJSONArray("phases") ?: continue
            for (i in 0 until phases.length()) {
                val phase = phases.optJSONObject(i) ?: continue
                Text("${phase.optString("name")}  ${phase.optLong("ms")} ms",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
internal fun ServiceAbout(version: String) {
    val context = LocalContext.current
    var linkFailed by remember { mutableStateOf(false) }
    Glass {
        Text("南师一览  $version", style = MaterialTheme.typography.titleMedium)
        TextButton({
            linkFailed = runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/dfkevin6688/NYNU-Campus-Kotlin".toUri()))
            }.isFailure
        }) { Text("在 GitHub 查看项目") }
        if (linkFailed) Text("没有可用的浏览器")
    }
}
