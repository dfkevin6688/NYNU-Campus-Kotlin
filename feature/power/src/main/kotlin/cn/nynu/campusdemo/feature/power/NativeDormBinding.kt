package cn.nynu.campusdemo.feature.power

import org.json.JSONObject
import java.security.MessageDigest
import cn.nynu.campusdemo.core.model.validOwner

/** A user choice for read-only lookup; neither the choice nor directory claims occupancy. */
class NativeDormBinding private constructor(
    private val meter: DormMeter, val raw: String, val selectedAt: Long,
) {
    fun matches(query: String): Boolean = runCatching {
        require(query.length in 1..4096)
        val other = DormMeter.from(JSONObject(query))
        other.key == meter.key && other.company == meter.company
    }.getOrDefault(false)

    companion object {
        fun from(raw: String): NativeDormBinding? = runCatching {
            require(raw.length in 1..4096)
            val source = JSONObject(raw)
            val meter = DormMeter.from(source)
            val at = (source.opt("savedAt") as? Number)?.toLong() ?: error("Missing selection time")
            require(at in 1..8_640_000_000_000_000L)
            fun name(key: String, required: Boolean = true): String {
                val value = (source.opt(key) as? String).orEmpty().trim()
                require((!required || value.isNotEmpty()) && value.length <= 160 && value.none(Char::isISOControl))
                return value
            }
            val canonical = JSONObject().put("areaId", meter.area).put("areaName", name("areaName"))
                .put("buildId", meter.building).put("buildName", name("buildName", false))
                .put("roomId", meter.room).put("roomName", name("roomName"))
                .put("compCode", meter.company).put("savedAt", at)
            NativeDormBinding(meter, canonical.toString(), at)
        }.getOrNull()
    }
}

fun dormBinding(building: DormBuilding, room: DormRoom, at: Long): NativeDormBinding? {
    val raw = JSONObject().put("areaId", building.area.id).put("areaName", building.area.name)
        .put("buildId", building.id).put("buildName", building.name).put("compCode", building.company)
        .put("roomId", room.id).put("roomName", room.name).put("savedAt", at)
    return NativeDormBinding.from(raw.toString())
}

fun nativeDormScope(owner: String, epoch: String): String? =
    if (!validOwner(owner) || epoch.isBlank() || epoch.length > 64) null
    else "native.dorm.v1." + MessageDigest.getInstance("SHA-256")
        .digest((epoch + ":" + owner).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

/** 展示用「校区 · 楼栋 · 房间」标签；字段来自已校验的 [NativeDormBinding]，不参与授权判断。 */
fun NativeDormBinding.displayLabel(): String = runCatching {
    val room = JSONObject(raw)
    listOf("areaName", "buildName", "roomName").mapNotNull { field ->
        (room.opt(field) as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 160 && it.none(Char::isISOControl) }
    }.joinToString(" · ")
}.getOrDefault("")

