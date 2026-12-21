package cn.nynu.campusdemo.feature.map

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope

/**
 * 为地图页创建并持有高清实景控制器：随页面组合存活，关闭图层/管理面板不销毁；
 * 页面恢复时重读本地登录状态，退出页面时保存未完成分片并停止任务（下次进入可续传）。
 */
@Composable
internal fun rememberMapHdController(
    context: Context,
    scope: CoroutineScope,
    obliqueLoader: ObliqueTileLoader,
    baseVersion: String,
    demo: Boolean,
    hasObliqueBase: () -> Boolean,
): MapHdController {
    val controller = remember(context, baseVersion) {
        MapHdController(context, scope, obliqueLoader, baseVersion, demo, hasObliqueBase)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) controller.refreshLogin(scope)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.dispose()
        }
    }
    LaunchedEffect(controller) { controller.refreshLogin(scope) }
    return controller
}
