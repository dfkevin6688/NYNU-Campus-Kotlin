package cn.nynu.campusdemo

import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Supplier
import org.json.JSONException
import org.json.JSONObject

/** Only the existing read-only water calls. The host still owns the vault, page and dispatcher. */
internal object IlifeReadBridge {
    private val validId = Regex("[A-Za-z0-9_-]{1,64}")

    internal enum class Operation(val wireName: String) {
        STATUS("status"), SCORE("scoreBalance"), DEVICE("device"), BILL_DETAIL("billDetail"),
        SPEND("todaySpend"), BILLS("bills"),
    }

    private val operations = Operation.entries.associateBy(Operation::wireName)

    @JvmStatic
    fun handles(name: String?): Boolean = name != null && operations.containsKey(name)

    fun interface Scheduler {
        fun submit(task: Runnable, busy: Runnable): Boolean
    }

    fun interface DailyReader {
        @Throws(Exception::class)
        fun read(session: String): JSONObject
    }

    internal fun interface Reader {
        fun read(operation: Operation, args: JSONObject, session: String): JSONObject
    }

    @JvmStatic
    fun submit(
        id: String?, name: String?, params: String?,
        session: Supplier<String>,
        daily: DailyReader,
        scheduler: Scheduler,
        fallback: Consumer<Runnable>,
        busy: Runnable,
        postToUi: Consumer<Runnable>,
        mayDeliver: BooleanSupplier,
        deliver: Consumer<String>,
    ) = submitWithReader(id, name, params, session, Reader { op, args, activeSession ->
        when (op) {
            Operation.STATUS -> IlifeReadApi.live.deviceStatus(args.optString("did"), activeSession)
            Operation.SCORE -> IlifeReadApi.live.scoreBalance(activeSession)
            Operation.DEVICE -> IlifeReadApi.live.deviceHome(args.optString("did"), activeSession)
            Operation.BILL_DETAIL -> IlifeReadApi.live.billFull(args.optString("id"), activeSession)
            Operation.SPEND -> daily.read(activeSession)
            Operation.BILLS -> IlifeReadApi.live.bills(activeSession)
        }
    }, scheduler, fallback, busy, postToUi, mayDeliver, deliver)

    internal fun submitWithReader(
        id: String?, name: String?, params: String?,
        session: Supplier<String>,
        reader: Reader,
        scheduler: Scheduler,
        fallback: Consumer<Runnable>,
        busy: Runnable,
        postToUi: Consumer<Runnable>,
        mayDeliver: BooleanSupplier,
        deliver: Consumer<String>,
    ) {
        val operation = operations[name ?: return] ?: return
        if (id == null || !validId.matches(id) || params == null) return
        val args = try {
            JSONObject(params)
        } catch (_: JSONException) {
            return
        }
        val task = Runnable {
            val packed = execute(operation, args, session, reader)
            postToUi.accept(Runnable {
                if (mayDeliver.asBoolean) {
                    deliver.accept("window.ilifeResult?.(${JSONObject.quote(id)},${packed.data},${JSONObject.quote(packed.issue)})")
                }
            })
        }
        if (!scheduler.submit(task, busy)) fallback.accept(task)
    }

    private fun execute(
        operation: Operation,
        args: JSONObject,
        session: Supplier<String>,
        reader: Reader,
    ): Reply {
        val data = JSONObject()
        var projected = data
        var issue = ""
        try {
            val activeSession = session.get()
            if (operation == Operation.SPEND) data.put("loggedIn", activeSession.isNotEmpty())
            if (activeSession.isEmpty()) {
                if (operation != Operation.SPEND) issue = "请先登录慧生活"
            } else {
                val raw = reader.read(operation, args, activeSession)
                if (operation == Operation.SPEND) {
                    issue = IlifeReadResponses.todaySpend(data, raw)
                } else {
                    val read = when (operation) {
                        Operation.STATUS -> IlifeReadResponses.status(raw)
                        Operation.SCORE -> IlifeReadResponses.score(raw)
                        Operation.DEVICE -> IlifeReadResponses.device(raw)
                        Operation.BILL_DETAIL -> IlifeReadResponses.billDetail(raw)
                        Operation.BILLS -> IlifeReadResponses.bills(raw)
                        Operation.SPEND -> error("Spend was handled above")
                    }
                    projected = read.data
                    issue = read.issue
                }
            }
        } catch (_: Exception) {
            issue = "网络异常，请稍后重试"
        }
        return Reply(projected.toString(), issue)
    }

    private data class Reply(val data: String, val issue: String)
}
