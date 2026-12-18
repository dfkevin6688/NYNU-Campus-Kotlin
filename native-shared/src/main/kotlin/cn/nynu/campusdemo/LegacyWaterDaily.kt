package cn.nynu.campusdemo

import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

/** One descending, read-only day's fold for the compatibility receipt view. */
private class DailyReceiptFold(
    private val startMillis: Long,
    private val endMillis: Long,
) {
    enum class Step { CONTINUE, END_OF_DAY, INVALID_TIME, INVALID_AMOUNT }

    private val seenIds = HashSet<String>()
    private var previousMillis = Long.MAX_VALUE
    var cents = 0L
        private set

    fun accept(id: String, time: () -> Long, amount: () -> Double): Step {
        // Duplicate or older rows must not evaluate malformed fields never read before migration.
        if (id.isNotEmpty() && !seenIds.add(id)) return Step.CONTINUE
        val rawTime = time()
        if (rawTime <= 0L) return Step.INVALID_TIME
        val millis = if (rawTime < 100_000_000_000L) rawTime * 1_000L else rawTime
        if (millis >= endMillis || millis > previousMillis) return Step.INVALID_TIME
        previousMillis = millis
        if (millis < startMillis) return Step.END_OF_DAY
        val value = amount()
        if (!value.isFinite() || value < 0.0 || value >= 1_000_000_000.0) return Step.INVALID_AMOUNT
        cents += java.lang.Math.round(value * 100.0)
        return Step.CONTINUE
    }
}

/**
 * Compatibility reader: keeps the existing page sizes, days, error results and
 * end-of-list behavior. The caller still owns the read and the active session.
 */
object LegacyWaterDaily {
    fun interface PageSource {
        @Throws(Exception::class)
        fun page(index: Int): JSONObject
    }

    @JvmStatic
    @Throws(Exception::class)
    fun calculate(today: LocalDate, zone: ZoneId, source: PageSource): JSONObject {
        val from = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val until = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val fold = DailyReceiptFold(from, until)
        for (index in 1..20) {
            val reply = source.page(index)
            if (reply.optInt("code", -999) != 0) return reply
            val rows = reply.optJSONArray("data") ?: break
            var complete = rows.length() < 3
            for (slot in 0 until rows.length()) {
                val row = rows.getJSONObject(slot)
                val id = if (row.isNull("id")) "" else row.optString("id", "")
                when (fold.accept(id, { row.optLong("ctime") }, { row.optDouble("payment") })) {
                    DailyReceiptFold.Step.CONTINUE -> Unit
                    DailyReceiptFold.Step.END_OF_DAY -> { complete = true; break }
                    DailyReceiptFold.Step.INVALID_TIME -> return problem("账单时间异常")
                    DailyReceiptFold.Step.INVALID_AMOUNT -> return problem("账单金额不完整")
                }
            }
            if (complete) return JSONObject().put("code", 0).put("date", today.toString()).put("cents", fold.cents)
        }
        return problem("今日账单尚未读取完整")
    }

    private fun problem(message: String): JSONObject = JSONObject().put("code", -999).put("msg", message)
}
