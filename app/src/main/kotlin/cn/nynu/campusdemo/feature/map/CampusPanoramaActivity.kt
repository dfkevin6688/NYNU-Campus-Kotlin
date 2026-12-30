package cn.nynu.campusdemo.feature.map

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.ViewGroup
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import cn.nynu.campusdemo.CampusServiceEntrance
import cn.nynu.campusdemo.common.CampusWindowTheme
import cn.nynu.campusdemo.Mark
import cn.nynu.campusdemo.designsystem.ServiceTheme
import cn.nynu.campusdemo.host.suppressCampusCloseTransition
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import androidx.core.net.toUri

/**
 * P2.5 官方在线全景/航拍播放器页（独立全屏 Activity，不打包任何媒体）。
 *
 * 只接收 sceneId/名称/类型；页面 URL 由 [officialPanoramaUrl] 用固定官方 https 作品地址生成。
 * 使用独立 WebView：不注入 JS 桥、不传账号/Cookie/位置，不共享教务登录 WebView；
 * 仅允许主框架 https 跳转到 720yun.com 及其子域，其它链接一律拦截；SSL 错误直接拒绝。
 * 官方页面不能内嵌/加载失败时提供“重试”和无凭据系统浏览器打开。
 */
class CampusPanoramaActivity : ComponentActivity() {
    companion object {
        const val EXTRA_SCENE_ID = "panorama_scene_id"
        const val EXTRA_NAME = "panorama_name"
        const val EXTRA_KIND = "panorama_kind"
        internal const val OFFICIAL_HOST = "720yun.com"

        /** 只允许 https + 720yun.com 主域或其子域（用于主框架导航白名单）。 */
        internal fun isOfficialPanoramaHost(host: String?): Boolean {
            val h = host?.lowercase()?.trim()?.trimEnd('.') ?: return false
            return h == OFFICIAL_HOST || h.endsWith(".$OFFICIAL_HOST")
        }
    }

    override fun finish() {
        super.finish()
        suppressCampusCloseTransition()
    }

    override fun finishAfterTransition() {
        super.finishAfterTransition()
        suppressCampusCloseTransition()
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(CampusWindowTheme.themedContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val sceneId = intent?.getStringExtra(EXTRA_SCENE_ID)?.trim().orEmpty()
        val url = officialPanoramaUrl(sceneId)
        if (url == null) {
            finish()
            return
        }
        val title = intent?.getStringExtra(EXTRA_NAME)?.trim()?.take(40).orEmpty().ifBlank { "校园全景" }
        val kind = when (intent?.getStringExtra(EXTRA_KIND)) {
            PanoramaKind.AERIAL.key -> PanoramaKind.AERIAL
            else -> PanoramaKind.GROUND
        }
        setContent {
            ServiceTheme {
                CampusServiceEntrance {
                    PanoramaPlayerScreen(
                        url = url, title = title, kind = kind, window = window,
                        onClose = { finish() },
                    )
                }
            }
        }
    }
}

@Composable
private fun PanoramaPlayerScreen(
    url: String,
    title: String,
    kind: PanoramaKind,
    window: android.view.Window,
    onClose: () -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    BackHandler { onClose() }
    key(attempt) {
        PanoramaAttempt(url, title, kind, window, onClose, onRetry = { attempt++ })
    }
}

private val playerBackground = Color(0xFF0B1622)
private val playerText = Color(0xFFF0F6FF)
private val playerMuted = Color(0xFFBED0E2)

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PanoramaAttempt(
    url: String, title: String, kind: PanoramaKind, window: android.view.Window,
    onClose: () -> Unit, onRetry: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var rendererGone by remember { mutableStateOf(false) }
    var webglUnsupported by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val lifecycle by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)

    DisposableEffect(lifecycleOwner, webView) {
        val view = webView ?: return@DisposableEffect onDispose {}
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> runCatching { view.onResume(); view.resumeTimers() }
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> runCatching { view.onPause(); view.pauseTimers() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(loading, resumed) {
        if (!loading || !resumed) return@LaunchedEffect
        delay(18_000)
        loading = false
        error = "等待官方页面响应超时"
    }
    LaunchedEffect(webView, loading, resumed, error) {
        val view = webView ?: return@LaunchedEffect
        if (loading || !resumed || error != null) return@LaunchedEffect
        delay(3200)
        val first = panoramaFrameLooksBlank(window, view)
        delay(1600)
        if (first && panoramaFrameLooksBlank(window, view)) showHelp = true
    }

    fun openExternally() {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
        }.onFailure { hint = "未找到可用的系统浏览器" }
    }

    Column(Modifier.fillMaxSize().background(playerBackground).statusBarsPadding().navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, modifier = Modifier.size(48.dp).semantics { contentDescription = "返回地图" }) {
                Mark(mapBackIcon, 21.dp, playerText)
            }
            Column(Modifier.weight(1f)) {
                Text(title, color = playerText, style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("学校官方${kind.title} · 在线", color = playerMuted, style = MaterialTheme.typography.labelMedium)
            }
            TextButton(onClick = ::openExternally, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("浏览器打开", color = playerText)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (!rendererGone) AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        // Android WebView reports its LayoutParams (not Compose's measured size)
                        // to Blink as the viewport. Without definite LayoutParams, CSS height
                        // units (100%/100vh) resolve to 0 while innerHeight looks correct, so
                        // the official panorama container collapses and paints black.
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        setBackgroundColor(android.graphics.Color.parseColor("#0B1622"))
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            javaScriptCanOpenWindowsAutomatically = false
                            setSupportMultipleWindows(false)
                            mediaPlaybackRequiresUserGesture = true
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            @Suppress("DEPRECATION")
                            setGeolocationEnabled(false)
                        }
                        setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                if (!request.isForMainFrame) return false
                                val uri = request.url
                                if (uri.scheme == "https" && CampusPanoramaActivity.isOfficialPanoramaHost(uri.host)) return false
                                loading = false
                                error = "官方页面尝试跳转到其他网站"
                                return true
                            }

                            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                loading = true
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                if (error != null) return
                                loading = false
                                // Probe WebGL, the krpano loader (embedpano) and whether the player
                                // actually created its canvas. The loader script comes from a
                                // separate CDN and can fail independently of the main page; the
                                // official page then leaves a black stage with DOM intact.
                                view.evaluateJavascript(
                                    "(function(){try{var c=document.createElement('canvas');" +
                                        "var w=!!(window.WebGLRenderingContext&&(c.getContext('webgl')||c.getContext('experimental-webgl')));" +
                                        "var e=typeof window.embedpano==='function';" +
                                        "var n=document.querySelectorAll('canvas').length>0;return (w?'1':'0')+(e?'1':'0')+(n?'1':'0');}" +
                                        "catch(x){return '000';}})()",
                                ) { result ->
                                    val probe = result.orEmpty().trim().trim('"')
                                    if (probe.length >= 3) {
                                        if (probe[0] == '0') webglUnsupported = true
                                        else if (probe[1] == '0') {
                                            loading = false
                                            error = "全景组件加载失败，请检查网络后重试"
                                        }
                                    }
                                }
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, failure: WebResourceError) {
                                if (!request.isForMainFrame) return
                                loading = false
                                error = "网络连接失败，请检查网络后重试"
                            }

                            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                                if (!request.isForMainFrame || response.statusCode < 400) return
                                loading = false
                                error = "官方页面返回 HTTP ${response.statusCode}"
                            }

                            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, failure: android.net.http.SslError) {
                                handler.cancel()
                                loading = false
                                error = "安全连接校验失败"
                            }

                            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                webView = null
                                rendererGone = true
                                loading = false
                                error = "全景渲染中断"
                                return true
                            }
                        }
                        webView = this
                        loadUrl(url)
                    }
                },
                onRelease = { view ->
                    if (!rendererGone) view.stopLoading()
                    view.destroy()
                    if (webView === view) webView = null
                },
            )
            if (loading) {
                Column(
                    Modifier.align(Alignment.Center).background(playerBackground, RoundedCornerShape(16.dp)).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = playerText)
                    Text("正在加载${kind.title}", color = playerText, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (error != null) {
                Box(Modifier.fillMaxSize().background(playerBackground).padding(16.dp), contentAlignment = Alignment.Center) {
                    PanoramaRecovery(error.orEmpty(), onRetry, ::openExternally)
                }
            } else if (!loading) {
                if (showHelp || webglUnsupported) {
                    Box(Modifier.align(Alignment.BottomCenter).padding(12.dp)) {
                        PanoramaRecovery(
                            if (webglUnsupported) "当前设备无法使用 WebGL" else "画面可能还未正常显示",
                            onRetry, ::openExternally, onDismiss = { showHelp = false; webglUnsupported = false },
                        )
                    }
                } else {
                    TextButton(
                        onClick = { showHelp = true },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                            .background(playerBackground, RoundedCornerShape(12.dp)),
                    ) { Text("画面未显示？", color = playerText) }
                }
            }
            hint?.let { message ->
                Snackbar(
                    modifier = Modifier.align(Alignment.TopCenter).padding(12.dp),
                    action = { TextButton(onClick = { hint = null }) { Text("关闭") } },
                ) { Text(message) }
            }
        }
    }
}

@Composable
private fun PanoramaRecovery(title: String, onRetry: () -> Unit, onBrowser: () -> Unit, onDismiss: (() -> Unit)? = null) {
    Surface(shape = RoundedCornerShape(20.dp), color = Color(0xFF1B344B), contentColor = playerText) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onRetry) { Text("重试", color = playerText) }
                TextButton(onClick = onBrowser) { Text("用系统浏览器打开", color = playerText) }
            }
            if (onDismiss != null) TextButton(onClick = onDismiss) { Text("继续查看", color = playerMuted) }
        }
    }
}

/** Sample the middle of the visible player to flag a persistently blank frame, including GPU output. */
private suspend fun panoramaFrameLooksBlank(window: android.view.Window, view: WebView): Boolean =
    suspendCancellableCoroutine { continuation ->
        val visible = Rect()
        if (!view.getLocalVisibleRect(visible) || visible.width() < 40 || visible.height() < 40) {
            continuation.resume(false)
            return@suspendCancellableCoroutine
        }
        visible.inset(visible.width() / 4, visible.height() / 4)
        val origin = IntArray(2)
        view.getLocationInWindow(origin)
        visible.offset(origin[0], origin[1])
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(window, visible, bitmap, { result ->
                val blank = result == PixelCopy.SUCCESS && (0 until bitmap.height).all { y ->
                    (0 until bitmap.width).all { x ->
                        val pixel = bitmap.getPixel(x, y)
                        android.graphics.Color.red(pixel) < 32 && android.graphics.Color.green(pixel) < 32 &&
                            android.graphics.Color.blue(pixel) < 40
                    }
                }
                bitmap.recycle()
                if (continuation.isActive) continuation.resume(blank)
            }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            bitmap.recycle()
            continuation.resume(false)
        }
    }

/** 统一入口：只传 sceneId 与展示用名称/类型，不传 URL。 */
internal fun openCampusPanorama(context: Context, scene: PanoramaScene) {
    if (!scene.available || officialPanoramaUrl(scene.id) == null) return
    val intent = Intent(context, CampusPanoramaActivity::class.java).apply {
        putExtra(CampusPanoramaActivity.EXTRA_SCENE_ID, scene.id)
        putExtra(CampusPanoramaActivity.EXTRA_NAME, scene.displayName)
        putExtra(CampusPanoramaActivity.EXTRA_KIND, scene.kind.key)
    }
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // 页面不存在时不崩溃，保留地图状态
    }
}
