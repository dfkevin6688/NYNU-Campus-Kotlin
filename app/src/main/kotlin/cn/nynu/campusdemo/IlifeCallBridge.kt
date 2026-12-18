package cn.nynu.campusdemo

import java.util.function.BooleanSupplier
import java.util.function.Consumer
import org.json.JSONException
import org.json.JSONObject

/**
 * 慧生活非只读桥（session / sendCode / login / logout / start / end / openUrl / points）。
 *
 * 保留旧实现约定：id 形状校验、params 必须是 JSON 对象、调度失败回退到调用线程、
 * 回包前重新检查当前页面、迟到回包丢弃、错误文案通过 [IlifeCallFlow] 返回。
 * 只读操作仍由 [IlifeReadBridge] 处理。
 */
internal object IlifeCallBridge {
    private val validId = Regex("[A-Za-z0-9_-]{1,64}")

    fun interface Scheduler {
        fun submit(task: Runnable, busy: Runnable): Boolean
    }

    @JvmStatic
    fun submit(
        id: String?, name: String?, params: String?,
        flow: IlifeCallFlow,
        scheduler: Scheduler,
        fallback: Consumer<Runnable>,
        busy: Runnable,
        postToUi: Consumer<Runnable>,
        mayDeliver: BooleanSupplier,
        deliver: Consumer<String>,
    ) {
        if (id == null || !validId.matches(id) || name == null || params == null) return
        val args = try {
            JSONObject(params)
        } catch (_: JSONException) {
            return
        }
        val task = Runnable {
            val reply = flow.handle(name, args)
            postToUi.accept(Runnable {
                if (mayDeliver.asBoolean) {
                    deliver.accept("window.ilifeResult?.(${JSONObject.quote(id)},${reply.data},${JSONObject.quote(reply.issue)})")
                }
            })
        }
        if (!scheduler.submit(task, busy)) fallback.accept(task)
    }
}
