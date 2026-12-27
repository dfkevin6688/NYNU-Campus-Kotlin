package cn.nynu.campusdemo.feature.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 地图宿主登录刷新的请求代次协调：
 *  - 每次触发（含重复的 ON_RESUME/LaunchedEffect）分配递增代次，只有最新代次能产生副作用；
 *  - 受控会话源可让旧读取延迟返回，旧值不得覆盖新账号状态、取消新下载、失效授权或当作退出；
 *  - 读取异常只丢弃该次结果，不伪装成新退出，且不阻断后续最新请求。
 */
internal class MapLoginRefreshDriver(
    private val isDisposed: () -> Boolean,
    private val readSession: suspend () -> Pair<HdLocalLogin, String?>,
    private val apply: (Long, HdLocalLogin, String?) -> Unit,
) {
    private val lock = Any()
    private var sequence = 0L

    fun isCurrent(token: Long): Boolean = synchronized(lock) { token == sequence }

    fun refresh(scope: CoroutineScope) {
        if (isDisposed()) return
        val token = synchronized(lock) {
            sequence += 1
            sequence
        }
        scope.launch {
            if (isDisposed()) return@launch
            val resolved = try {
                readSession()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch
            }
            if (isDisposed() || !isCurrent(token)) return@launch
            apply(token, resolved.first, resolved.second)
        }
    }

    fun syncLogin(state: HdLocalLogin, owner: String?) {
        if (isDisposed()) return
        val token = synchronized(lock) {
            sequence += 1
            sequence
        }
        if (!isDisposed() && isCurrent(token)) apply(token, state, owner)
    }
}
