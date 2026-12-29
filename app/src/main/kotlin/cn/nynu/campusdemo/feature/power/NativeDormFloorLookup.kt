package cn.nynu.campusdemo.feature.power

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import cn.nynu.campusdemo.common.DormBuilding
import cn.nynu.campusdemo.common.DormFloor
import cn.nynu.campusdemo.common.DormGroup

/** UI-confined, single in-flight room directory read for an explicitly selected, bundled floor. */
internal class NativeDormFloorLookup<Page : Any>(
    private val clock: () -> Long,
    private val timeoutMs: Long = 95_000L,
) {
    class Selection<Page : Any>(val source: Page, val revision: Long) {
        var floorRooms: DormFloorRooms? = null
    }

    private class Ticket<Page : Any>(val id: String, val owner: Selection<Page>) {
        val result = CompletableDeferred<JSONObject?>()
    }

    private var pending: Ticket<Page>? = null
    private var serial = 0L

    fun close(selection: Selection<Page>?) {
        pending?.result?.complete(null)
        pending = null
        selection?.floorRooms = null
    }

    /** Internal IDs are consumed here even after close/timeout, never delivered to old JavaScript. */
    fun complete(id: String, data: JSONObject?, issue: String?, isCurrent: (Selection<Page>) -> Boolean): Boolean {
        if (!id.startsWith(PREFIX)) return false
        val active = pending?.takeIf { it.id == id }
        if (active != null) {
            val accepted = isCurrent(active.owner) && issue.isNullOrEmpty() && data != null &&
                !data.has("error") && data.optString("code", "ok") == "ok"
            active.result.complete(data.takeIf { accepted })
        }
        return true
    }

    suspend fun read(
        selection: Selection<Page>,
        building: DormBuilding,
        floor: DormFloor,
        isCurrent: (Selection<Page>) -> Boolean,
        canDispatch: () -> Boolean,
        hasBundledFloor: () -> Boolean,
        dispatch: (source: Page, id: String, request: JSONObject, accepted: (Boolean) -> Unit) -> Unit,
    ): DormGroup? {
        if (!isCurrent(selection) || !canDispatch() || pending != null || !hasBundledFloor()) return null
        selection.floorRooms = null
        val read = Ticket(PREFIX + clock() + "-" + ++serial, selection)
        pending = read
        val request = JSONObject().put("areaId", building.area.id)
            .put("buildId", building.id).put("compCode", building.company)
        val data = try {
            dispatch(selection.source, read.id, request) { accepted ->
                if (!accepted) read.result.complete(null)
            }
            withTimeoutOrNull(timeoutMs) { read.result.await() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            null
        } finally {
            if (pending === read) pending = null
        }
        if (!isCurrent(selection)) return null
        val matching = DormFloorRooms.from(building, floor, data)
        selection.floorRooms = matching
        return matching?.group
    }

    private companion object {
        const val PREFIX = "native-rooms-"
    }
}
