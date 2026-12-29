package cn.nynu.campusdemo

import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import cn.nynu.campusdemo.common.identityPrefs
import cn.nynu.campusdemo.core.model.validOwner

internal fun accountHistory(
    active: String,
    saved: Collection<String>,
    remove: String = ""
): List<String> {
    val removed = remove.trim().lowercase()
    val result = ArrayList<String>(12)
    val seen = HashSet<String>()

    fun add(raw: String) {
        if (result.size >= 12) return
        val id = raw.trim().lowercase()
        if (id.isEmpty() || id == removed || !validOwner(id)) return
        if (seen.add(id)) result.add(id)
    }

    add(active)
    for (item in saved) {
        if (result.size >= 12) break
        add(item)
    }

    return result
}

/** Import once into the encrypted Room store; only remove the old record after commit. */
internal object EncryptedAccountHistory {
    private val lock = Mutex()
    suspend fun update(app: Context, active: String, remove: String = "") = lock.withLock {
        withContext(Dispatchers.IO) {
            val db = CampusDb.get(app)
            val pref = app.identityPrefs()
            val old = pref.getString("history", null)
            val result = db.withTransaction {
                val dao = db.campus()
                val row = dao.accountHistoryRow()
                val list = accountHistory(active, (row?.owners ?: old.orEmpty()).split(','), remove)
                val joined = list.joinToString(",")
                if (row == null || row.owners != joined) dao.save(SavedAccountHistory(owners = joined))
                list
            }
            if (old != null) {
                check(pref.getString("history", null) == old && pref.edit().remove("history").commit()) {
                    "旧账号记录尚未清理"
                }
            }
            result
        }
    }
}
