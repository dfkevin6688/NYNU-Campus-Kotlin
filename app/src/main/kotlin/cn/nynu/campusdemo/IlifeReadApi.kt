package cn.nynu.campusdemo

import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

/** Existing read operations only. The established Java transport stays responsible for the service session. */
internal class IlifeReadApi(private val read: Reader) {
    fun interface Reader {
        @Throws(Exception::class)
        fun get(path: String, query: Map<String, String>?, session: String): JSONObject
    }

    @Throws(Exception::class)
    fun deviceStatus(id: String, session: String): JSONObject =
        read.get(STATUS, linkedMapOf("did" to id), session)

    @Throws(Exception::class)
    fun bills(session: String): JSONObject = bills(session, 1)

    @Throws(Exception::class)
    fun bills(session: String, page: Int): JSONObject =
        read.get(BILLS, linkedMapOf("page" to page.toString(), "size" to "3"), session)

    @Throws(Exception::class)
    fun todaySpend(session: String): JSONObject = spendOn(session, LocalDate.now(zone))

    @Throws(Exception::class)
    fun spendOn(session: String, day: LocalDate, first: JSONObject? = null): JSONObject =
        LegacyWaterDaily.calculate(day, zone) { page ->
            if (page == 1 && first != null) first else bills(session, page)
        }

    @Throws(Exception::class)
    fun deviceHome(id: String, session: String): JSONObject =
        read.get(DEVICE, linkedMapOf("did" to id), session)

    @Throws(Exception::class)
    fun billFull(id: String, session: String): JSONObject =
        read.get(BILL, linkedMapOf("id" to id), session)

    @Throws(Exception::class)
    fun scoreLedger(session: String): JSONObject =
        read.get(LEDGER, linkedMapOf("page" to "0", "size" to "50", "hasCount" to "1", "src" to ""), session)

    @Throws(Exception::class)
    fun scoreBalance(session: String): JSONObject = read.get(BALANCE, null, session)

    companion object {
        private const val STATUS = "/ui/app/dev/status"
        private const val BILLS = "/bill/lst-owner"
        private const val DEVICE = "/ui/app/dev/home/1"
        private const val BILL = "/bill/view-full"
        private const val LEDGER = "/acc/score/score-lst"
        private const val BALANCE = "/acc/score/mission-lst"
        private val zone = ZoneId.of("Asia/Shanghai")

        @JvmField
        val live = IlifeReadApi { path, query, session -> IlifeApi.get(path, query, session) }
    }
}
