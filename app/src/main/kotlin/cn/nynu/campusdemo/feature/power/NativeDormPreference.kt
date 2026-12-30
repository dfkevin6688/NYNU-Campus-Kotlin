package cn.nynu.campusdemo.feature.power

import org.json.JSONObject

internal val EMPTY_DORM_LEDGER = PowerLedger(null, emptyList()).json()

internal fun DormDirectory.binding(choice: DormChoice, at: Long): NativeDormBinding? {
    val area = areas.firstOrNull { it.id == choice.area } ?: return null
    val building = buildings(area).firstOrNull { it.id == choice.building } ?: return null
    val room = groups(building)?.asSequence()?.flatMap { it.rooms.asSequence() }
        ?.firstOrNull { it.id == choice.room } ?: return null
    return dormBinding(building, room, at)
}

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
