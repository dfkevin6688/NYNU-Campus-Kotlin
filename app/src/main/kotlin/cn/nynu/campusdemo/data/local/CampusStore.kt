package cn.nynu.campusdemo

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.LocalDate
import cn.nynu.campusdemo.feature.academic.Academic
import cn.nynu.campusdemo.feature.timetable.Occurrence
import cn.nynu.campusdemo.feature.timetable.Schedule
import cn.nynu.campusdemo.core.model.validOwner

@Entity(tableName = "session")
internal data class Session(
    @PrimaryKey val id: Int = 1,
    val owner: String = "",
    val name: String = "",
    val expired: Boolean = false
)

@Entity(tableName = "terms", primaryKeys = ["owner", "term"])
internal data class Term(
    val owner: String, val term: String, val synced: Long, val coverage: Int, val count: Int, val slots: String
)

internal data class StoredOccurrence(
    val week: Int, val day: Int, val start: Int, val length: Int,
    val name: String, val room: String, val time: String,
    val method: String = "", val badge: String = "", val teacher: String = "", val code: String = "",
    @androidx.room.Embedded(prefix = "meta_") val meta: cn.nynu.campusdemo.core.model.AssessmentMeta = cn.nynu.campusdemo.core.model.AssessmentMeta()
)

private fun StoredOccurrence.domain() = Occurrence(week, day, start, length, name, room, time, method, badge, teacher, code, meta)
private fun Occurrence.stored() = StoredOccurrence(week, day, start, length, name, room, time, method, badge, teacher, code, meta)

@Entity(tableName = "lessons", primaryKeys = ["owner", "term", "ordinal"])
internal data class LessonRecord(
    val owner: String, val term: String, val ordinal: Int, @Embedded val row: StoredOccurrence
)

@Entity(tableName = "academics", primaryKeys = ["owner", "topic"])
internal data class AcademicCache(val owner: String, val topic: String, val synced: Long, val payload: String)

@Entity(tableName = "account_history")
internal data class SavedAccountHistory(@PrimaryKey val id: Int = 1, val owners: String)

@Dao
internal interface CampusDao {
    @Query("SELECT * FROM account_history WHERE id=1") suspend fun accountHistoryRow(): SavedAccountHistory?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(row: SavedAccountHistory)
    @Query("SELECT * FROM academics WHERE owner = :owner AND topic = :topic")
    suspend fun academic(owner: String, topic: String): AcademicCache?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(cache: AcademicCache)
    @Query("DELETE FROM academics WHERE owner = :owner AND topic = :topic")
    suspend fun dropAcademic(owner: String, topic: String)
    @Query("DELETE FROM academics") suspend fun dropAcademics()
    @Query("SELECT * FROM session WHERE id = 1") suspend fun session(): Session?
    @Query("SELECT * FROM terms WHERE owner = :owner ORDER BY term DESC LIMIT 1")
    suspend fun latest(owner: String): Term?
    @Query("SELECT * FROM lessons WHERE owner = :owner AND term = :term ORDER BY ordinal")
    suspend fun rows(owner: String, term: String): List<LessonRecord>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(session: Session)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(term: Term)
    @Insert suspend fun insert(rows: List<LessonRecord>)
    @Query("DELETE FROM lessons WHERE owner = :owner AND term = :term")
    suspend fun dropRows(owner: String, term: String)
    @Query("DELETE FROM lessons") suspend fun dropLessons()
    @Query("DELETE FROM terms") suspend fun dropTerms()
}

@Database(entities = [Session::class, Term::class, LessonRecord::class, AcademicCache::class, SavedAccountHistory::class], version = 5)
internal abstract class CampusDb : RoomDatabase() {
    abstract fun campus(): CampusDao
    companion object {
        @Volatile private var instance: CampusDb? = null
        fun get(context: Context): CampusDb = instance ?: synchronized(this) {
            instance ?: openLocal(context.applicationContext).also { instance = it }
        }
        internal fun openLocal(context: Context): CampusDb =
            CampusEncryptedStore.open(context) { name, key ->
                Room.databaseBuilder(context.applicationContext, CampusDb::class.java, name)
                .openHelperFactory(net.zetetic.database.sqlcipher.SupportOpenHelperFactory(key))
                // Keep the Room schema upgrades for recent 0.7 dev databases (the phone's earlier
                // dev build was v4). This is Room schema evolution, not 0.6 Java/Legacy data import.
                .addMigrations(object : androidx.room.migration.Migration(1, 2) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        for (column in listOf("method", "badge", "teacher", "code"))
                            db.execSQL("ALTER TABLE lessons ADD COLUMN $column TEXT NOT NULL DEFAULT ''")
                        db.execSQL("ALTER TABLE terms ADD COLUMN slots TEXT NOT NULL DEFAULT ''")
                    }
                }, object : androidx.room.migration.Migration(2, 3) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE academics (owner TEXT NOT NULL, topic TEXT NOT NULL, " +
                            "synced INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(owner, topic))")
                    }
                }, object : androidx.room.migration.Migration(3, 4) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        for (column in listOf("category", "credits", "hours", "note"))
                            db.execSQL("ALTER TABLE lessons ADD COLUMN meta_$column TEXT NOT NULL DEFAULT ''")
                    }
                }, object : androidx.room.migration.Migration(4, 5) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE account_history (id INTEGER NOT NULL, owners TEXT NOT NULL, PRIMARY KEY(id))")
                    }
                }).build()
            }
    }
}

internal val Context.campusPrefs by preferencesDataStore("native_display")
private val weekly = booleanPreferencesKey("weekly")

internal interface ScheduleStore {
    suspend fun restore(): Session
    suspend fun cached(owner: String): Schedule?
    suspend fun planCache(owner: String): AcademicCache? = null
    suspend fun commit(session: Session, schedule: Schedule?)
    suspend fun logout()
    suspend fun isWeekly(): Boolean
    suspend fun setWeekly(value: Boolean)
}

internal class RoomStore(private val app: Context,
                         private val openDb: (Context) -> CampusDb = CampusDb.Companion::get) : ScheduleStore {
    private suspend fun <T> transact(block: suspend CampusDao.() -> T): T =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val db = openDb(app)
            db.withTransaction { db.campus().block() }
        }

    // 0.7 does not import legacy .dev WebView confirmations; the encrypted Room session is authoritative.
    override suspend fun restore(): Session = transact {
        session()?.also { require(it.owner.isEmpty() || validOwner(it.owner)) } ?: Session()
    }

    override suspend fun planCache(owner: String): AcademicCache? = transact {
        if (session()?.owner != owner) null else academic(owner, Academic.Plan.kind)
    }

    override suspend fun cached(owner: String): Schedule? = transact {
        require(validOwner(owner) && session()?.owner == owner)
        val t = latest(owner) ?: return@transact null
        val rows = rows(owner, t.term).map { it.row.domain() }
        val covered = (1..24).filterTo(mutableSetOf()) { t.coverage and (1 shl it) != 0 }
        require(rows.size == t.count && rows.isNotEmpty() && rows.all {
            it.week in covered && it.day in 1..7 && it.start in 1..24 && it.length in 1..(25 - it.start) &&
                it.name.isNotBlank() && it.time.isNotBlank()
        })
        Schedule(owner, LocalDate.parse(t.term), Instant.ofEpochMilli(t.synced), covered, rows,
            t.slots.split('|').filter { it.isNotBlank() })
    }

    override suspend fun commit(session: Session, schedule: Schedule?) = transact {
        val owner = session.owner
        require(validOwner(owner) && session()?.owner.orEmpty().let { it.isEmpty() || it == owner })
        save(session)
        if (schedule != null) {
            require(schedule.owner == owner && schedule.rows.isNotEmpty())
            val term = schedule.termStart.toString()
            val mask = schedule.covered.fold(0) { bits, w -> bits or (1 shl w) }
            save(Term(owner, term, schedule.synced.toEpochMilli(), mask, schedule.rows.size, schedule.slots.joinToString("|")))
            dropRows(owner, term)
            insert(schedule.rows.mapIndexed { i, row -> LessonRecord(owner, term, i, row.stored()) })
        }
    }

    override suspend fun logout() = transact {
        save(Session())
        dropLessons()
        dropTerms()
        dropAcademics()
    }

    override suspend fun isWeekly() = app.campusPrefs.data.first()[weekly] ?: true
    override suspend fun setWeekly(value: Boolean) { app.campusPrefs.edit { it[weekly] = value } }
}
