package cn.nynu.campusdemo.feature.power

import java.util.function.BooleanSupplier
import org.json.JSONObject
import cn.nynu.campusdemo.host.HostPageReadReply
import cn.nynu.campusdemo.ReadOnlyWebReply

/** App-local dorm electricity admission, request ownership and responses only. */
internal class DormPowerBridge<Page : Any>(private val page: HostPageReadReply<Page>) {
    @Volatile private var powerRequest = ""

    fun interface PowerStart {
        @Throws(Exception::class)
        fun read(id: String, mode: String, params: String)
    }

    fun interface PowerProblem {
        fun reply(id: String, data: JSONObject, issue: String)
    }

    /**
     * An explicitly scoped Compose refresh uses the original read, UI queue and ownership gate.
     * Refusal is terminal for dispatch; the caller's existing watchdog still owns UI completion.
     */
    fun requestNativeRead(
        id: String?,
        params: String?,
        allowsOriginalPage: BooleanSupplier,
        ownsNativeRequest: BooleanSupplier,
        busy: BooleanSupplier,
        start: PowerStart,
        releaseSync: Runnable,
        feedback: PowerProblem,
    ) = request(id, "read", params, BooleanSupplier {
        allowsOriginalPage.asBoolean && ownsNativeRequest.asBoolean
    }, busy, start, releaseSync, feedback)

    fun request(
        id: String?,
        mode: String?,
        params: String?,
        allowsRequest: BooleanSupplier,
        busy: BooleanSupplier,
        start: PowerStart,
        releaseSync: Runnable,
        feedback: PowerProblem,
    ) {
        page.post(Runnable {
            if (!allowsRequest.asBoolean || id.isNullOrEmpty() || id.length > 64) return@Runnable
            fun fail(code: String, message: String) {
                feedback.reply(id, ReadOnlyWebReply.dormIssue(code, message), message)
            }
            // Recordable IDs get the existing visible failure; missing or overlong IDs don't.
            if (!READ_ID.matches(id) || params == null || params.length > 4096 ||
                mode == null || mode !in POWER_REQUESTS) {
                fail("upstream", "查询请求无效")
                return@Runnable
            }
            if (busy.asBoolean) {
                fail("busy", "正在同步其他数据，请稍后")
                return@Runnable
            }
            try {
                beginPower(id)
                start.read(id, mode, params)
            } catch (_: Exception) {
                releaseSync.run()
                fail("upstream", "暂时无法查询电费")
            }
        })
    }

    internal fun beginPower(id: String) {
        powerRequest = id
    }

    fun currentPower(): String = powerRequest

    fun interface NativeResult {
        fun consume(id: String, data: JSONObject?, issue: String?): Boolean
    }

    @JvmOverloads
    fun complete(
        id: String?,
        data: JSONObject?,
        issue: String?,
        releaseOwner: Runnable,
        native: NativeResult = NativeResult { _, _, _ -> false },
    ) {
        page.post(Runnable {
            if (id.isNullOrEmpty()) return@Runnable
            // A busy reply for a different read does not own the running sync.
            if (id == powerRequest) {
                powerRequest = ""
                releaseOwner.run()
            }
            if (!page.allowsDisplay()) return@Runnable
            if (native.consume(id, data, issue)) return@Runnable
            page.deliver { ReadOnlyWebReply.dormReading(id, data, issue) }
        })
    }

    private companion object {
        val READ_ID = Regex("[A-Za-z0-9_-]{1,64}")
        val POWER_REQUESTS = setOf("areas", "rooms", "read")
    }
}
