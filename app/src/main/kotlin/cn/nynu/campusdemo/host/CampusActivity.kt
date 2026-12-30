package cn.nynu.campusdemo

import cn.nynu.campusdemo.startup.StartupSplashGate

import android.content.Context
import android.os.Bundle
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.input.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import cn.nynu.campusdemo.common.CampusImageCaches
import cn.nynu.campusdemo.feature.learning.CampusLearningAccount
import cn.nynu.campusdemo.common.CampusWindowTheme
import cn.nynu.campusdemo.host.AppDependencies
import cn.nynu.campusdemo.host.appDependencies
import cn.nynu.campusdemo.feature.learning.LearningForeground
import cn.nynu.campusdemo.feature.timetable.LoginState
import cn.nynu.campusdemo.feature.academic.SchoolGateway
import cn.nynu.campusdemo.designsystem.rememberServiceDarkMode
import cn.nynu.campusdemo.widget.CAMPUS_SHORTCUT_ACTION
import cn.nynu.campusdemo.widget.PANEL_ACTION
import cn.nynu.campusdemo.widget.CampusShortcut
import cn.nynu.campusdemo.widget.CampusShortcutRoute
import cn.nynu.campusdemo.widget.parseCampusShortcut
import cn.nynu.campusdemo.widget.routeCampusShortcut

open class CampusActivity : ComponentActivity() {
    companion object {
        /** 个人页等 Compose 层从这里取更新宿主，避免依赖 LocalContext 的具体包装类型。 */
        internal var lastAppUpdate by mutableStateOf<AppUpdateHost?>(null)
    }

    private val vm: CampusViewModel by viewModels { CampusViewModel.factory(appDependencies) }
    private lateinit var gateway: SchoolGateway
    private lateinit var root: FrameLayout
    private lateinit var overlay: ComposeView
    private var splashGate: StartupSplashGate? = null

    internal fun taskSession(invalidated: () -> Unit) =
        LearningTaskSession(this, root, overlay, invalidated)
    internal lateinit var learning: LearningForeground
        private set
    /** 「我的 → 学习通账号」底部菜单的宿主（与独立账号窗口共用状态机，官方验证 WebView 挂在本 Activity 根布局）。 */
    internal lateinit var learningAccount: CampusLearningAccount
        private set
    /** 「我的 → 关于」的更新检查入口，复用校园服务传输与系统安装器。 */
    internal lateinit var appUpdate: AppUpdateHost
        private set

    private class ShortcutTap(val shortcut: CampusShortcut)
    private var shortcut by mutableStateOf<ShortcutTap?>(null)

    private fun readShortcut(intent: android.content.Intent) {
        if (intent.action == PANEL_ACTION || intent.action == CampusWidget.OPEN || intent.action == CAMPUS_SHORTCUT_ACTION) {
            shortcut = parseCampusShortcut(intent.action, intent.getStringExtra("page"))?.let(::ShortcutTap)
            intent.action = android.content.Intent.ACTION_MAIN
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (this !is CompatibilityTimetableActivity) {
            setIntent(intent)
            readShortcut(intent)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(CampusWindowTheme.themedContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val compatibility = this as? CompatibilityTimetableActivity
        if (compatibility == null) readShortcut(intent)
        super.onCreate(savedInstanceState)
        if (compatibility != null && !compatibility.hasLocalScope()) {
            finish()
            return
        }
        enableEdgeToEdge()
        root = FrameLayout(this)
        gateway = SchoolGateway(this, root)
        // A timetable opened above a compatibility page is not a second app foreground poller.
        if (compatibility == null) learning = LearningForeground(this, root, vm)
        setContentView(root)
        if (compatibility == null) {
            // Keep the Android 12+ system splash up until restore resolves, so the app opens
            // straight into Home / Login instead of showing a branded spinner page in between.
            splashGate = StartupSplashGate(window).also { it.install() }
            lifecycleScope.launch {
                vm.state.first { it.login != LoginState.Restoring }
                splashGate?.release()
            }
        }
        overlay = ComposeView(this).apply {
            setContent {
                val state by vm.state.collectAsStateWithLifecycle()
                if (compatibility != null && !compatibility.displays(state)) {
                    LaunchedEffect(state.session.owner) { finish() }
                    return@setContent
                }
                val requested = shortcut
                val route = requested?.let { routeCampusShortcut(it.shortcut, state.login, state.session.owner) }
                LaunchedEffect(requested, route) {
                    if (route is CampusShortcutRoute.PublicTool && shortcut === requested) {
                        shortcut = null
                        openService(route.module)
                    }
                }
                val dark = rememberServiceDarkMode()
                CampusWindowTheme.SystemBars(dark, launchBackground = true)
                val palette = campusRootScheme(dark)
                CampusAppearance(dark) {
                    MaterialTheme(colorScheme = palette) {
                        if (state.session.owner.isEmpty()) {
                            // StartupSplashGate holds the system splash while restoring. If its
                            // timeout fires first (or on API < 31), keep only a plain themed
                            // background — never an in-app title/spinner loading page.
                            if (state.login == LoginState.Restoring) {
                                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
                            }
                            else CampusScreen(state, vm, gateway, dark)
                        }
                        else key(state.session.owner) {
                            CampusShell(state, vm, gateway, dark, (route as? CampusShortcutRoute.CampusPage)?.destination,
                                closeTimetable = compatibility?.let { { it.finish() } }) {
                                if (shortcut === requested) shortcut = null
                            }
                        }
                    }
                }
            }
        }
        root.addView(overlay)
        learningAccount = CampusLearningAccount(this, root, overlay)
        appUpdate = AppUpdateHost(this)
        lastAppUpdate = appUpdate
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        CampusImageCaches.trim(level)
    }

    override fun onDestroy() {
        splashGate?.cancel()
        splashGate = null
        if (::learningAccount.isInitialized) runCatching { learningAccount.close() }
        if (::appUpdate.isInitialized) runCatching { appUpdate.close() }
        lastAppUpdate = null
        if (::gateway.isInitialized) {
            gateway.close()
            vm.interrupted()
        }
        super.onDestroy()
    }
}
