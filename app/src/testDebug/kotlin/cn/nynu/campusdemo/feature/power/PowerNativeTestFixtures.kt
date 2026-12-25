package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.DormBuilding
import cn.nynu.campusdemo.DormDirectory
import cn.nynu.campusdemo.DormFloor
import cn.nynu.campusdemo.DormRoom
import cn.nynu.campusdemo.MeterCache
import cn.nynu.campusdemo.NativeDormBinding
import cn.nynu.campusdemo.NativeDormPreference
import cn.nynu.campusdemo.StaticDormLevels
import cn.nynu.campusdemo.dormBinding
import java.time.ZoneId
import java.time.ZonedDateTime
import org.json.JSONArray
import org.json.JSONObject

/** 合成时间：2026-12-16 12:00（上海，非结算时段）。 */
internal val TEST_NOON: Long =
    ZonedDateTime.of(2026, 12, 16, 12, 0, 0, 0, ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()

/** 合成时间：2026-12-16 23:00（上海，官方结算时段）。 */
internal val TEST_SETTLING: Long =
    ZonedDateTime.of(2026, 12, 16, 23, 0, 0, 0, ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()

/** 合成时间：2026-12-17 02:29（上海，仍在结算时段）。 */
internal val TEST_EARLY: Long =
    ZonedDateTime.of(2026, 12, 17, 2, 29, 0, 0, ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()

/**
 * 合成目录（非真实学校数据）：
 *  - 甲1楼（buildId 10）：资产内置房间 A101/A102（Bundled）；
 *  - 甲2楼（buildId 11）：资产内置楼层 A1/A2，房间需官方读（Static）；
 *  - 甲3楼（buildId 12）：无内置楼层/房间，整栋走官方 rooms 读（Official，模拟 19 栋）；
 *  - 乙1楼（buildId 20）：另一校区，无内置目录。
 */
private const val DIRECTORY_JSON =
    """{"areas":[{"id":"1","name":"甲校区"},{"id":"2","name":"乙校区"}],""" +
        """"buildings":[{"areaId":"1","buildId":"10","compCode":"1","title":"甲1楼"},""" +
        """{"areaId":"1","buildId":"11","compCode":"1","title":"甲2楼"},""" +
        """{"areaId":"1","buildId":"12","compCode":"1","title":"甲3楼"},""" +
        """{"areaId":"2","buildId":"20","compCode":"1","title":"乙1楼"}],""" +
        """"rooms":{"1:10":[{"roomId":"101","title":"A101"},{"roomId":"102","title":"A102"}]}}"""

private const val STATIC_JSON =
    """{"version":1,"buildings":[{"area":"甲校区","building":"甲2楼","levels":[{"wing":"A","number":1},{"wing":"A","number":2}]}]}"""

internal fun areasData(): JSONObject = JSONObject()
    .put(
        "areas",
        JSONArray()
            .put(JSONObject().put("id", "1").put("name", "甲校区"))
            .put(JSONObject().put("id", "2").put("name", "乙校区")),
    )
    .put(
        "buildings",
        JSONArray()
            .put(JSONObject().put("areaId", "1").put("buildId", "10").put("compCode", "1").put("title", "甲1楼"))
            .put(JSONObject().put("areaId", "1").put("buildId", "11").put("compCode", "1").put("title", "甲2楼"))
            .put(JSONObject().put("areaId", "1").put("buildId", "12").put("compCode", "1").put("title", "甲3楼")),
    )

internal fun roomsData(vararg rows: Pair<String, String>): JSONObject = JSONObject().put(
    "rooms",
    JSONArray().apply {
        rows.forEach { (id, title) -> put(JSONObject().put("roomId", id).put("title", title)) }
    },
)

internal fun readData(power: String, at: Long, roomName: String = ""): JSONObject =
    JSONObject().put("power", power).put("at", at).put("roomName", roomName)

internal fun loginRequiredData(message: String): JSONObject =
    JSONObject().put("code", "login_required").put("error", message)

internal class FakeGateway : PowerAuthorizedGateway {
    data class Call(
        val ticket: PowerTicket,
        val request: PowerReadRequest,
        val complete: (PowerReadReply) -> Unit,
    )

    val calls = mutableListOf<Call>()
    val cancelled = mutableListOf<PowerTicket>()
    var accept = true
    var throwOnStart = false
    var beforeRead: (() -> Unit)? = null

    override fun read(ticket: PowerTicket, request: PowerReadRequest, complete: (PowerReadReply) -> Unit): Boolean {
        if (throwOnStart) throw IllegalStateException("synthetic gateway failure")
        if (!accept) return false
        beforeRead?.invoke()
        calls += Call(ticket, request, complete)
        return true
    }

    override fun cancel(ticket: PowerTicket) { cancelled += ticket }

    fun calls(kind: PowerReadKind): List<Call> = calls.filter { it.request.kind == kind }

    fun reply(
        index: Int = calls.lastIndex,
        data: JSONObject? = null,
        issue: String? = null,
        authRequired: Boolean = false,
    ) {
        calls[index].complete(PowerReadReply(data = data, issue = issue, authRequired = authRequired))
    }

    fun replyTo(
        ticketId: String,
        data: JSONObject? = null,
        issue: String? = null,
        authRequired: Boolean = false,
    ) {
        val call = calls.firstOrNull { it.ticket.id == ticketId } ?: error("unknown synthetic ticket $ticketId")
        call.complete(PowerReadReply(data = data, issue = issue, authRequired = authRequired))
    }

    fun lastTicketId(): String = calls.last().ticket.id
}

internal class PowerFixture(
    private val dispatch: PowerLedgerDispatch = PowerLedgerDispatch { work, done -> done(work()) },
    private val now: () -> Long = { TEST_NOON },
    withBundledDirectory: Boolean = true,
) {
    val directory: DormDirectory = requireNotNull(DormDirectory.parse(DIRECTORY_JSON))
    val staticLevels: StaticDormLevels = requireNotNull(StaticDormLevels.parse(STATIC_JSON, directory))
    val port = BundledDormDirectory(directory, staticLevels)
    val area1 = directory.areas.first { it.id == "1" }
    val bundledBuilding: DormBuilding = directory.buildings(area1).first { it.name == "甲1楼" }
    val staticBuilding: DormBuilding = directory.buildings(area1).first { it.name == "甲2楼" }
    val officialBuilding: DormBuilding = directory.buildings(area1).first { it.name == "甲3楼" }
    val gateway = FakeGateway()
    val bindingMap = LinkedHashMap<String, String>()
    val meterMap = LinkedHashMap<String, String>()
    var failBindingWrites = false
    var failMeterWrites = false
    var bindingWrites = 0
        private set
    var meterWrites = 0
        private set
    val states = mutableListOf<PowerNativeState>()
    val automaticSuccesses = mutableListOf<Long>()
    val bindingPreference = NativeDormPreference(
        "owner-1",
        "epoch-1",
        { key -> bindingMap[key] },
        { key, body ->
            bindingWrites++
            if (failBindingWrites) false else {
                bindingMap[key] = body
                true
            }
        },
    )
    val meterCache = MeterCache(
        "epoch-1",
        { key -> meterMap[key] },
        { key, json ->
            meterWrites++
            if (failMeterWrites) false else {
                meterMap[key] = json
                true
            }
        },
    )
    val flow = PowerNativeFlow(
        directory = port.takeIf { withBundledDirectory },
        gateway = gateway,
        bindings = PowerNativeBindingStore(bindingPreference),
        readings = PowerNativeReadingStore(meterCache),
        ledgerDispatch = dispatch,
        clock = now,
        publish = { states += it },
        entryRefreshLast = { 0L },
        entryRefreshMark = { true },
        entryRefreshSuccessfulAt = { 0L },
        entryRefreshSuccess = automaticSuccesses::add,
    )

    fun bindingOf(building: DormBuilding, room: DormRoom, at: Long = 1_000L): NativeDormBinding =
        requireNotNull(dormBinding(building, room, at))

    fun seedBinding(binding: NativeDormBinding) {
        check(bindingPreference.choose(binding)) { "synthetic binding seed failed" }
        bindingWrites = 0
    }

    fun seedReading(binding: NativeDormBinding, power: String, at: Long) {
        check(
            meterCache.updateSnapshot("record", binding.raw, readData(power, at).toString()) != null,
        ) { "synthetic reading seed failed" }
        meterWrites = 0
    }

    /** 让 `start()` 发起官方 areas 授权读并返回合法授权回包；调用前 flow 尚未 start 或刚 reset。 */
    fun authorize(): FakeGateway.Call {
        flow.start()
        val call = gateway.calls.lastOrNull { it.request.kind == PowerReadKind.Areas }
            ?: error("no areas authorization read was dispatched")
        gateway.reply(gateway.calls.indexOf(call), data = areasData())
        check(flow.state.authorization === PowerAuthorization.Authorized) { "synthetic authorization failed" }
        return call
    }

    /** 已授权后打开选择器并进入指定楼栋；返回最后发出的官方读（若有）。 */
    fun openBuilding(building: DormBuilding, areaId: String = "1") {
        check(flow.openSelection().accepted)
        check(flow.selectArea(areaId).accepted)
        check(flow.selectBuilding(building.id).accepted)
    }

    companion object {
        fun floor(wing: String, number: Int) = DormFloor(wing, number)
    }
}
