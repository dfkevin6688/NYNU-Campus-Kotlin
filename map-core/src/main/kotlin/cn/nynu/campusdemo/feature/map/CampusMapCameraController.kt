package cn.nynu.campusdemo.feature.map

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector3D
import androidx.compose.animation.core.tween
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * P4.5 统一地图相机控制：单一动画入口 + 明确优先级 + 旧动画不可覆盖新操作。
 *
 * 优先级从低到高：
 *  - RESTORE（上次浏览恢复）< AUTO_FOLLOW（定位跟随，GPS 高频）< PANORAMA < ROUTE_OVERVIEW
 *  < SELECTION（分区/选楼/选点/室内楼层）< NAV_FOLLOW（动态导航）< LOCATE_CLICK（用户点定位）
 *  - 手动手势（拖动/缩放/双击）调用 [userGesture]：立即取消进行中的自动动画并退出跟随，
 *    随后 [snapManual] 以最低优先级写入用户选择，直到下一次显式动作（搜索/选楼/路线/定位）。
 *  - 相机状态本身是普通 snapshot state：手动吸附同步写入，不经过协程/互斥锁，保证捏合缩放
 *    当帧跟手；只有程序化动画由 [Animatable] 驱动并逐帧写回该状态。
 */
enum class MapCameraOwner(val priority: Int) {
    MANUAL(0),
    RESTORE(10),
    AUTO_FOLLOW(20),
    PANORAMA(40),
    ROUTE_OVERVIEW(50),
    SELECTION(60),
    NAV_FOLLOW(70),
    LOCATE_CLICK(80),
}

class MapCameraController(private val scope: CoroutineScope) {
    private val cameraState: MutableState<MapCamera> = mutableStateOf(MapCamera(0f, 0f, 1f))
    /** Read-only camera state; manual gestures update it synchronously in the input frame. */
    val camera: State<MapCamera> get() = cameraState
    private val driver = Animatable(MapCamera(0f, 0f, 1f), MapCameraConverter)
    var ready by mutableStateOf(false)
    var activeOwner by mutableStateOf(MapCameraOwner.RESTORE)
        private set
    private var seq = 0L
    private var job: Job? = null
    private var lastGestureAt = 0L

    /** 取消当前动画（不改变活跃优先级）。 */
    fun cancel() {
        seq++
        job?.cancel()
        job = null
    }

    /** 用户主动手势：取消动画，解除自动跟随的相机占用；不立即写入相机。 */
    fun userGesture() {
        lastGestureAt = SystemClock.elapsedRealtime()
        cancel()
        activeOwner = MapCameraOwner.MANUAL
    }

    /** 最近约 180ms 内是否有用户手势，用于暂停瓦片加载等重活。 */
    fun isUserInteracting(now: Long = SystemClock.elapsedRealtime()): Boolean =
        now - lastGestureAt in 0 until 180L

    /** 最后一次用户手势的单调时钟时间（仅调试性能日志测量用；0 表示尚未发生手势）。 */
    fun lastGestureAt(): Long = lastGestureAt

    fun snapManual(target: MapCamera) {
        activeOwner = MapCameraOwner.MANUAL
        snapDirect(target)
    }

    /** 立即吸附（布局/坐标系切换等需要无动画对齐的场景）；高优先级才能打断。 */
    fun snap(owner: MapCameraOwner, target: MapCamera, force: Boolean = false): Boolean {
        if (!force && owner.priority < activeOwner.priority) return false
        cancel()
        activeOwner = owner
        snapDirect(target)
        return true
    }

    private fun snapDirect(target: MapCamera) {
        seq++
        job?.cancel()
        job = null
        cameraState.value = target
    }

    /** 新的显式/自动相机动作：同优先级后到者生效，低优先级不打断高优先级；旧动画自动取消。 */
    fun request(owner: MapCameraOwner, target: MapCamera, durationMs: Int = 280, force: Boolean = false): Boolean {
        if (!force && owner.priority < activeOwner.priority) return false
        cancel()
        activeOwner = owner
        val my = ++seq
        val start = cameraState.value
        job = scope.launch {
            if (my != seq) return@launch
            driver.snapTo(start)
            driver.animateTo(target, tween(durationMs)) {
                if (my == seq) cameraState.value = value
            }
        }
        return true
    }

    fun current(): MapCamera = cameraState.value
}
