package cn.nynu.campusdemo.feature.power

import org.json.JSONObject
import java.security.MessageDigest
import cn.nynu.campusdemo.common.DormBuilding
import cn.nynu.campusdemo.common.DormChoice
import cn.nynu.campusdemo.common.DormDirectory
import cn.nynu.campusdemo.common.DormRoom
import cn.nynu.campusdemo.core.model.validOwner

internal val EMPTY_DORM_LEDGER = PowerLedger(null, emptyList()).json()

/** A user choice for read-only lookup; neither the choice nor directory claims occupancy. */
internal class NativeDormBinding private constructor(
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

internal fun DormDirectory.binding(choice: DormChoice, at: Long): NativeDormBinding? {
    val area = areas.firstOrNull { it.id == choice.area } ?: return null
    val building = buildings(area).firstOrNull { it.id == choice.building } ?: return null
    val room = groups(building)?.asSequence()?.flatMap { it.rooms.asSequence() }
        ?.firstOrNull { it.id == choice.room } ?: return null
    return dormBinding(building, room, at)
}

internal fun dormBinding(building: DormBuilding, room: DormRoom, at: Long): NativeDormBinding? {
    val raw = JSONObject().put("areaId", building.area.id).put("areaName", building.area.name)
        .put("buildId", building.id).put("buildName", building.name).put("compCode", building.company)
        .put("roomId", room.id).put("roomName", room.name).put("savedAt", at)
    return NativeDormBinding.from(raw.toString())
}

internal fun nativeDormScope(owner: String, epoch: String): String? =
    if (!validOwner(owner) || epoch.isBlank() || epoch.length > 64) null
    else "native.dorm.v1." + MessageDigest.getInstance("SHA-256")
        .digest((epoch + ":" + owner).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

/** One scoped preference per confirmed local owner and service epoch. No new account field is persisted. */
internal class NativeDormPreference(
    owner: String, epoch: String,
    private val read: (String) -> String?, private val write: (String, String) -> Boolean,
) {
    private val key = nativeDormScope(owner, epoch)

    fun load(): NativeDormBinding? = key?.let { runCatching { read(it) }.getOrNull() }
        ?.let(NativeDormBinding::from)

    fun choose(binding: NativeDormBinding): Boolean =
        key?.let { runCatching { write(it, binding.raw) }.getOrDefault(false) } ?: false
}

/** Only a fresh save in the explicitly opened compatible selector may enter the new store. */
internal class LegacyDormSelection<Source : Any> {
    private data class Arm<S : Any>(val source: S, val revision: Long, val at: Long, val previous: String?)
    private var armed: Arm<Source>? = null

    fun arm(source: Source, revision: Long, at: Long, previous: String?) {
        armed = Arm(source, revision, at, previous)
    }
    fun clear() { armed = null }

    fun pending(source: Source, revision: Long, choice: NativeDormBinding): Boolean = armed?.let {
        it.source === source && it.revision == revision && choice.selectedAt >= it.at
    } == true

    fun accept(source: Source, revision: Long, choice: NativeDormBinding, currentRaw: String?): Boolean {
        if (!pending(source, revision, choice)) return false
        val samePreference = armed?.previous == currentRaw
        armed = null
        return samePreference
    }
}
