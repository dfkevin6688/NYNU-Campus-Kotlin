package cn.nynu.campusdemo.feature.power

import cn.nynu.campusdemo.DormArea
import cn.nynu.campusdemo.DormBuilding
import cn.nynu.campusdemo.DormFloor
import cn.nynu.campusdemo.DormFloorRooms
import cn.nynu.campusdemo.DormGroup
import cn.nynu.campusdemo.PowerReadContract
import cn.nynu.campusdemo.dormRoomRows
import cn.nynu.campusdemo.groupDormRooms
import org.json.JSONObject

/** 原生电费页的用户可见文案；刷新/读取错误保持旧原生与旧页的既有措辞。 */
internal object PowerNativeCopy {
    const val BUSY = "正在同步，请稍后重试"
    const val NOT_AUTHORIZED = "请先完成官方电费授权"
    const val LOGIN_REQUIRED = "电费会话已过期，请在我的页面重新登录"
    const val AUTH_UNAVAILABLE = "暂时无法确认电费授权，请稍后重试"
    const val AUTH_TIMEOUT = "官方授权确认超时，请重试"
    const val DIRECTORY_UNAVAILABLE = "暂未读到可选楼栋，请重试"
    const val AUTH_FORMAT = "电费授权回包格式异常，请重试"
    const val SETTLING = "22:40–02:30 不可用"
    const val ROOM_MISSING = "找不到房间，请重新选择宿舍"
    const val READ_STALE = "刷新失败，已保留上次读数"
    const val READ_FAILED = "查询失败，请稍后重试"
    const val FLOOR_ROOMS_FAILED = "暂未读到这一层的房间，请重试"
    const val BUILDING_ROOMS_FAILED = "暂未读到该楼栋的房间，请重试"
    const val ROOMS_TIMEOUT = "读取房间目录超时，请重试"
    const val ROOMS_REFUSED = "暂时无法读取房间目录，请稍后重试"
    const val SAVE_FAILED = "无法保存宿舍，请重试"
    const val ROOM_INVALID = "房间信息无效，请重新选择"
    const val NO_ROOM = "请先选择宿舍"
    const val NO_SELECTION = "宿舍选择已关闭"
    const val BAD_SELECTION = "该选项已失效，请重新选择"
    const val DETAIL_UNAVAILABLE = "暂无可查看的用量记录"
    const val GATEWAY_FAILED = "暂时无法查询电费，请稍后重试"
    const val ROOMS_NOT_SELECTED = "当前不在选择房间"
    const val FLOOR_NOT_SELECTED = "当前不在选择楼层"
    const val BUILDING_NOT_SELECTED = "当前不在选择楼栋"
    const val AREA_NOT_SELECTED = "当前不在选择校区"
    const val NO_ROOM_RETRY = "当前没有可重试的房间读取"
    const val SELECTION_BUSY = "请先关闭宿舍选择"

    /** 限制长度并去除控制字符；空值回退默认文案。 */
    fun sanitize(raw: String?, fallback: String): String {
        val cleaned = raw.orEmpty().filterNot(Char::isISOControl).trim().take(140)
        return cleaned.ifEmpty { fallback }
    }

    /** 刷新/读数失败文案：与既有 `NativeDormRefresh` 映射保持一致。 */
    fun readFailure(code: String, hasReading: Boolean): String = when (code) {
        "login_required" -> LOGIN_REQUIRED
        "room_missing" -> ROOM_MISSING
        "busy" -> BUSY
        "settling" -> SETTLING
        else -> if (hasReading) READ_STALE else READ_FAILED
    }

    /** 房间目录读取失败文案；登录失败由授权态单独表达。 */
    fun roomsFailure(code: String, hasFloor: Boolean): String = when (code) {
        "busy" -> BUSY
        else -> if (hasFloor) FLOOR_ROOMS_FAILED else BUILDING_ROOMS_FAILED
    }
}

/** 一次官方读回包的归类结果。`Failed.code` 来自回包 code 或已知 issue 代码；`message` 仅用于登录/提示。 */
internal sealed interface PowerReadOutcome {
    data class Accepted(val data: JSONObject) : PowerReadOutcome
    data class Failed(
        val code: String,
        val message: String,
        val authRequired: Boolean = false,
    ) : PowerReadOutcome
}

/**
 * 官方回包校验/归类：复用 `PowerReadContract.decode`（参数/回包/读数范围）与既有 `DormFloorRooms`
 * 房间行规则；不把畸形、空、错误码或登录失败回包变成成功。
 */
internal object PowerOfficialReply {
    private val knownCodes = setOf("login_required", "room_missing", "upstream", "busy", "settling")

    /** 解码一次 `rooms`/`read` 回包；`areas` 只用于授权（见 [authorize]）。 */
    fun read(kind: PowerReadKind, reply: PowerReadReply?): PowerReadOutcome {
        if (reply == null) return PowerReadOutcome.Failed("upstream", PowerNativeCopy.READ_FAILED)
        if (reply.authRequired) {
            return PowerReadOutcome.Failed(
                "login_required",
                PowerNativeCopy.sanitize(reply.issue, PowerNativeCopy.LOGIN_REQUIRED),
                authRequired = true,
            )
        }
        val decoded = PowerReadContract.decode(kind.wire, reply.data?.toString())
        val code = errorCode(reply, decoded)
        if (decoded.auth || code == "login_required") {
            return PowerReadOutcome.Failed(
                "login_required",
                PowerNativeCopy.sanitize(reply.issue ?: decoded.issue, PowerNativeCopy.LOGIN_REQUIRED),
                authRequired = true,
            )
        }
        if (!reply.issue.isNullOrEmpty() || decoded.issue.isNotEmpty() || decoded.waiting || decoded.data == null) {
            return PowerReadOutcome.Failed(code, PowerNativeCopy.sanitize(reply.issue ?: decoded.issue, PowerNativeCopy.READ_FAILED))
        }
        return PowerReadOutcome.Accepted(decoded.data)
    }

    /**
     * 从官方 `areas` 回包判定授权态：只有合法且非空的官方 areas/buildings 才返回 `Authorized`。
     * 登录/续登失败 → `LoginRequired`；其余失败/畸形 → `Unavailable`（不授权）。
     */
    fun authorize(reply: PowerReadReply?): PowerAuthorization {
        if (reply == null) return PowerAuthorization.Unavailable(PowerNativeCopy.AUTH_UNAVAILABLE)
        if (reply.authRequired) {
            return PowerAuthorization.LoginRequired(PowerNativeCopy.sanitize(reply.issue, PowerNativeCopy.LOGIN_REQUIRED))
        }
        val decoded = PowerReadContract.decode(PowerReadKind.Areas.wire, reply.data?.toString())
        val code = errorCode(reply, decoded)
        if (decoded.auth || code == "login_required") {
            return PowerAuthorization.LoginRequired(
                PowerNativeCopy.sanitize(reply.issue ?: decoded.issue, PowerNativeCopy.LOGIN_REQUIRED),
            )
        }
        if (!reply.issue.isNullOrEmpty() || decoded.issue.isNotEmpty() || decoded.waiting || decoded.data == null) {
            val message = when (code) {
                "busy" -> PowerNativeCopy.BUSY
                "settling" -> PowerNativeCopy.SETTLING
                else -> PowerNativeCopy.sanitize(reply.issue ?: decoded.issue, PowerNativeCopy.AUTH_UNAVAILABLE)
            }
            return PowerAuthorization.Unavailable(message)
        }
        if (!PowerOfficialAreas.valid(decoded.data)) {
            return PowerAuthorization.Unavailable(PowerNativeCopy.AUTH_FORMAT)
        }
        return PowerAuthorization.Authorized
    }

    private fun errorCode(reply: PowerReadReply?, decoded: PowerReadContract.Result): String {
        val payload = reply?.data?.optString("code").orEmpty().trim()
        val fromDecoded = decoded.data?.optString("code").orEmpty().trim()
        val issue = reply?.issue?.trim().orEmpty()
        return listOf(payload, fromDecoded, issue).firstOrNull { it in knownCodes } ?: "upstream"
    }
}

/**
 * 官方 `areas` 回包校验：至少存在一个合法校区（数字 ID + 非空名称），且 `buildings` 为有界数组。
 * 与旧选房器一致——畸形/重复的校区或楼栋行被忽略而不是让整次授权失败；没有任何合法校区则不授权。
 * 资产不可用时同时把合法校区、楼栋组成内存目录；房间仍通过官方 rooms 模式按需读取。
 */
internal object PowerOfficialAreas {
    private val id = Regex("[0-9]{1,20}")

    private data class Directory(
        override val areas: List<DormArea>,
        val buildings: Map<DormArea, List<DormBuilding>>,
    ) : PowerDormDirectoryPort {
        override fun buildings(area: DormArea) = buildings[area].orEmpty()
        override fun bundledGroups(building: DormBuilding) = null
        override fun staticFloors(building: DormBuilding) = null
    }

    private fun name(row: JSONObject, key: String): String? =
        (row.opt(key) as? String)?.trim()
            ?.takeIf { it.length in 1..160 && it.none(Char::isISOControl) }

    private fun parse(data: JSONObject?): Directory? {
        val areas = data?.optJSONArray("areas") ?: return null
        val buildings = data.optJSONArray("buildings") ?: return null
        if (areas.length() !in 1..100 || buildings.length() !in 0..1000) return null

        val byId = LinkedHashMap<String, DormArea>()
        for (i in 0 until areas.length()) {
            val row = areas.optJSONObject(i) ?: continue
            val areaId = row.optString("id").trim()
            val label = name(row, "name") ?: continue
            if (id.matches(areaId)) byId.putIfAbsent(areaId, DormArea(areaId, label))
        }
        if (byId.isEmpty()) return null
        val grouped = LinkedHashMap<DormArea, MutableMap<String, DormBuilding>>()
        for (i in 0 until buildings.length()) {
            val row = buildings.optJSONObject(i) ?: continue
            val area = byId[row.optString("areaId").trim()] ?: continue
            val buildingId = row.optString("buildId").trim()
            val label = name(row, "title") ?: continue
            if (!id.matches(buildingId)) continue
            val company = row.optString("compCode").trim().takeIf(id::matches).orEmpty()
            grouped.getOrPut(area, ::LinkedHashMap)
                .putIfAbsent(buildingId, DormBuilding(area, buildingId, label, company))
        }
        return Directory(byId.values.toList(), grouped.mapValues { it.value.values.toList() })
    }

    fun valid(data: JSONObject?): Boolean = parse(data) != null

    fun directory(data: JSONObject?): PowerDormDirectoryPort? =
        parse(data)?.takeIf { it.buildings.isNotEmpty() }
}

/**
 * 官方 `rooms` 回包 → 原生楼层/房间目录（19 栋无内置楼层楼栋不再回退旧选择器）：
 *  - 整栋读取：按既有 `groupDormRooms`/`dormFloor` 规则本地分层，只保留合法房间行；
 *  - 指定楼层：复用既有 `DormFloorRooms.from`（A/B 座与楼层过滤规则不变）。
 */
internal object PowerOfficialRooms {
    fun fromBuilding(building: DormBuilding, reply: JSONObject?): List<PowerFloorChoice>? {
        val rooms = dormRoomRows(reply) ?: return null
        val groups = groupDormRooms(rooms)
        if (groups.isEmpty()) return null
        return groups.map { PowerFloorChoice(it.floor, it.rooms) }
    }

    fun fromFloor(building: DormBuilding, floor: DormFloor, reply: JSONObject?): DormGroup? =
        DormFloorRooms.from(building, floor, reply)?.group
}

/** Keep a known version block until metadata explicitly clears it. */
internal fun powerFallbackVersionIssue(data: JSONObject?, issue: String, blocked: Boolean): String? = when {
    data?.opt("required") == true -> "当前版本过低，请到「我的 → 通用 → 检查更新」更新后重试"
    issue == "upgrade_required" || (blocked && data?.opt("required") != false) ->
        "暂时无法检查更新，请检查网络后重试"
    else -> null
}
