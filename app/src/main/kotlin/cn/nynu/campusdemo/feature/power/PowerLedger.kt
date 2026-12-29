package cn.nynu.campusdemo.feature.power

import org.json.JSONArray
import org.json.JSONObject
import java.math.RoundingMode
import java.util.concurrent.atomic.AtomicLong

// A display name, floor or washer building label is never a meter identifier.
internal class DormMeter private constructor(
    val area: String, val building: String, val room: String, val company: String
) {
    val key get() = "$area:$building:$room"

    fun query() = JSONObject().put("areaId", area).put("buildId", building)
        .put("roomId", room).put("compCode", company).toString()

    companion object {
        private val digits = Regex("[0-9]{1,20}")
        fun from(obj: JSONObject): DormMeter {
            fun number(field: String) = obj.optString(field).also { require(digits.matches(it)) }
            return DormMeter(number("areaId"), number("buildId"), number("roomId"),
                obj.optString("compCode").takeIf { digits.matches(it) }.orEmpty())
        }
    }
}

internal data class PowerLedger(val last: PowerPoint?, val points: List<PowerPoint>) {
    fun record(result: JSONObject): PowerLedger {
        require(!result.has("error") && result.optString("code", "ok") == "ok")
        val next = requireNotNull(reading(result))
        require(next.at >= (last?.at ?: 0L) && next.at >= (points.lastOrNull()?.at ?: 0L))
        return PowerLedger(next, addReading(points, next))
    }

    fun json(): String {
        val history = JSONArray()
        for (row in points) history.put(JSONObject().put("t", row.at).put("p", row.power))
        val data = JSONObject().put("points", history)
        if (last != null) data.put("reading", JSONObject().put("at", last.at)
            .put("power", last.power.toBigDecimal().setScale(2, RoundingMode.HALF_UP).toPlainString()))
        return data.toString()
    }

    companion object {
        private val amount = Regex("[0-9]+(?:[.][0-9]+)?")
        private fun reading(obj: JSONObject?): PowerPoint? {
            val at = (obj?.opt("at") as? Number)?.toLong() ?: return null
            val raw = obj.optString("power").trim()
            if (at !in 1..8_640_000_000_000_000L || raw.length > 32 || !amount.matches(raw)) return null
            val value = raw.toBigDecimal().setScale(2, RoundingMode.HALF_UP).toDouble()
            return if (value < 1e9) PowerPoint(at, value) else null
        }

        // Old snapshots shared one history across rooms. Only import readings since this binding.
        fun restore(obj: JSONObject, since: Long = 0L): PowerLedger {
            val last = reading(obj.optJSONObject("reading"))?.takeIf { it.at >= since }
            val rows = obj.optJSONArray("points") ?: JSONArray()
            val valid = sortedMapOf<Long, Double>()
            for (i in maxOf(0, rows.length() - 2000) until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val at = (row.opt("t") as? Number)?.toLong() ?: continue
                val power = (row.opt("p") as? Number)?.toDouble() ?: continue
                if (at >= since && at in 1..8_640_000_000_000_000L && power >= 0 && power < 1e9)
                    valid[at] = power
            }
            return PowerLedger(last, valid.map { PowerPoint(it.key, it.value) })
        }
    }
}

// Kept separate from the Activity so binding changes, restarts and stale replies can be tested.
internal class MeterCache(
    private val scope: String,
    private val load: (String) -> String?,
    private val save: (String, String) -> Boolean
) {
    internal data class Snapshot(val encoded: String, val ledger: PowerLedger, val sequence: Long)
    private val sequence = AtomicLong()

    fun update(op: String, room: String, payload: String): String =
        updateSnapshot(op, room, payload)?.encoded.orEmpty()

    fun readStoreKey(room: String): String? {
        if (scope.isEmpty() || room.length !in 1..4096) return null
        return runCatching { "meter.$scope.${DormMeter.from(JSONObject(room)).key}" }.getOrNull()
    }

    // The native UI can restore without initializing storage or importing an unscoped old web payload.
    fun currentSnapshot(room: String): Snapshot? {
        val key = readStoreKey(room) ?: return null
        return try {
            synchronized(locks[key.hashCode() and (locks.size - 1)]) {
                val stored = load(key)
                val parsed = stored?.let { runCatching { JSONObject(it) }.getOrNull() }
                val safe = parsed?.takeIf { it.optJSONArray("points") != null }
                val ledger = safe?.let { PowerLedger.restore(it) } ?: PowerLedger(null, emptyList())
                Snapshot(if (safe == null) ledger.json() else checkNotNull(stored), ledger, sequence.incrementAndGet())
            }
        } catch (_: Exception) { null }
    }

    fun updateSnapshot(op: String, room: String, payload: String): Snapshot? {
        if (scope.isEmpty() || room.length > 4096 || payload.length > 240_000) return null
        return try {
            val binding = JSONObject(room)
            val meter = DormMeter.from(binding)
            val key = "meter.$scope.${meter.key}"
            synchronized(locks[key.hashCode() and (locks.size - 1)]) {
                val cached = load(key)
                if (op == "load" && cached != null) {
                    val parsed = JSONObject(cached)
                    require(parsed.optJSONArray("points") != null)
                    return Snapshot(cached, PowerLedger.restore(parsed), sequence.incrementAndGet())
                }
                val ledger = if (cached == null) PowerLedger(null, emptyList())
                    else PowerLedger.restore(JSONObject(cached))
                val next = when (op) {
                    "load" -> {
                        val old = JSONObject(payload)
                        val since = binding.optLong("savedAt")
                        if (since <= 0) old.remove("points")
                        PowerLedger.restore(old, since)
                    }
                    "record" -> ledger.record(JSONObject(payload))
                    "clear" -> ledger.copy(points = emptyList())
                    else -> return null
                }
                val encoded = next.json()
                if (save(key, encoded)) Snapshot(encoded, next, sequence.incrementAndGet()) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        // Share locks across Activity/bridge instances without growing a key registry.
        val locks = Array(32) { Any() }
    }
}
