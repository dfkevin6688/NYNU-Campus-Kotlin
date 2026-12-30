package cn.nynu.campusdemo.feature.academic

import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import cn.nynu.campusdemo.AcademicCache
import cn.nynu.campusdemo.CampusDb
import cn.nynu.campusdemo.core.model.validOwner

/**
 * Persistent fitness-score cache, stored per owner in the encrypted `academics` table under
 * their own topic. Only successful replies (scores or an explicit empty result) are stored;
 * failures stay transient so a later retry is not blocked by a bad response.
 *
 * The cache is only read for the owner that currently owns the encrypted session, and
 * [RoomStore.logout] clears all `academics` rows, including this one.
 */
internal const val FITNESS_CACHE_TOPIC = "fitness"

internal class FitnessGradesCache(private val app: Context) {
    suspend fun load(owner: String): Map<Int, FitnessResult> = withContext(Dispatchers.IO) {
        if (!validOwner(owner)) return@withContext emptyMap()
        val db = CampusDb.get(app)
        val cached = db.withTransaction {
            // Never leak a previous account's cached scores after an account switch.
            if (db.campus().session()?.owner != owner) null else db.campus().academic(owner, FITNESS_CACHE_TOPIC)
        } ?: return@withContext emptyMap()
        decodeFitnessCache(cached.payload)
    }

    /** Persists one successful year without discarding other cached years. */
    suspend fun save(owner: String, year: Int, result: FitnessResult): Boolean = withContext(Dispatchers.IO) {
        if (!validOwner(owner) || year !in FITNESS_CACHE_MIN_YEAR..FITNESS_CACHE_MAX_YEAR ||
            result is FitnessResult.Failure) return@withContext false
        val db = CampusDb.get(app)
        db.withTransaction {
            val dao = db.campus()
            if (dao.session()?.owner != owner) return@withTransaction false
            val merged = dao.academic(owner, FITNESS_CACHE_TOPIC)?.let { decodeFitnessCache(it.payload) }.orEmpty()
                .plus(year to result)
            val body = encodeFitnessCache(merged)
            if (body.length > 100_000) return@withTransaction false
            dao.save(AcademicCache(owner, FITNESS_CACHE_TOPIC, System.currentTimeMillis(), body))
            true
        }
    }

    suspend fun clear(owner: String) = withContext(Dispatchers.IO) {
        if (!validOwner(owner)) return@withContext
        val db = CampusDb.get(app)
        db.withTransaction {
            if (db.campus().session()?.owner == owner) db.campus().dropAcademic(owner, FITNESS_CACHE_TOPIC)
        }
    }
}
