package cn.nynu.campusdemo.feature.learning

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 先登记任务句柄再启动刷新协程：即使实时调度器在首次挂起前同步完成/失败，
 * 收尾逻辑也能通过已登记引用匹配本次任务并释放按钮与进度；旧任务仍不能清理新任务。
 */
internal fun launchLearningRefresh(
    scope: CoroutineScope,
    register: (Job) -> Unit,
    block: suspend () -> Unit,
): Job {
    lateinit var job: Job
    job = scope.launch(start = CoroutineStart.LAZY) { block() }
    register(job)
    job.start()
    return job
}
