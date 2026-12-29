package cn.nynu.campusdemo.feature.cats

import android.app.job.JobInfo
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import cn.nynu.campusdemo.MimiUploadJobService

internal object MimiUploadScheduler {
    private const val JOB_ID = 0x4D49_4D49

    /** 返回是否已成功提交给系统调度器；失败或异常由调用方提示“已保存，等待调度上传”。 */
    fun schedule(context: Context, owner: String, scopeKey: String, epoch: String, at: Long? = null): Boolean = try {
        val manager = context.getSystemService(android.app.job.JobScheduler::class.java)
        if (manager == null) {
            false
        } else {
            val extras = PersistableBundle().apply {
                putString("owner", owner)
                putString("scope_key", scopeKey)
                putString("epoch", epoch)
            }
            val builder = JobInfo.Builder(JOB_ID, ComponentName(context, MimiUploadJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setExtras(extras)
            if (at != null) builder.setMinimumLatency((at - System.currentTimeMillis()).coerceAtLeast(1_000L))
            manager.schedule(builder.build()) == android.app.job.JobScheduler.RESULT_SUCCESS
        }
    } catch (_: Exception) {
        false
    }

    fun cancel(context: Context) {
        context.getSystemService(android.app.job.JobScheduler::class.java)?.cancel(JOB_ID)
    }
}
