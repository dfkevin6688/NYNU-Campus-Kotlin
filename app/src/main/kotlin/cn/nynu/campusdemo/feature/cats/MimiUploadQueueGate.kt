package cn.nynu.campusdemo.feature.cats

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.withLock

/**
 * 上传队列本地提交区与进程退出清理的互斥闸门。
 *
 *  - 队列实例在构造时取得当前代次；能力标记、入队写图片、状态迁移、取消、清理与重新调度
 *    都在读锁内并核对代次，已退出的旧代次写者被永久拒绝；
 *  - 退出清理取得写锁：等待已进入本地提交区的写者结束后递增代次并执行清理，
 *    因此清理成功后旧任务不能重建队列行、图片或系统调度；
 *  - 网络发送不持有该锁；退出的幂等键、未确认语义与服务端协议保持不变。
 */
internal class MimiUploadQueueGate {
    private val lock = ReentrantReadWriteLock()
    @Volatile private var generation = 0L

    fun currentToken(): Long = lock.readLock().withLock { generation }

    fun isActive(token: Long): Boolean = lock.readLock().withLock { generation == token }

    fun <T> active(token: Long, fallback: () -> T, block: () -> T): T {
        val read = lock.readLock()
        read.lock()
        try {
            return if (token == generation) block() else fallback()
        } finally {
            read.unlock()
        }
    }

    /** 取得写锁（等待在途本地提交完成），递增代次使所有旧队列实例失效，然后执行清理。 */
    fun <T> exclusiveExit(block: (newToken: Long) -> T): T {
        val write = lock.writeLock()
        write.lock()
        try {
            generation += 1
            return block(generation)
        } finally {
            write.unlock()
        }
    }

    companion object {
        val shared = MimiUploadQueueGate()
    }
}

/** 退出清理：等待本地提交区排空、使旧写者失效后执行可验证的逐项清理。 */
internal fun clearMimiUploadStateExclusive(
    gate: MimiUploadQueueGate,
    io: MimiUploadCleanupIo,
): MimiUploadCleanupResult = gate.exclusiveExit { clearMimiUploadState(io) }
