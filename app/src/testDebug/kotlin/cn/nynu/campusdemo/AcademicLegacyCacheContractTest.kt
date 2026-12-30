package cn.nynu.campusdemo

import android.app.Application
import androidx.room.Room
import cn.nynu.campusdemo.core.model.AssessmentMeta
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** A synthetic v5 row written without the new mappers must survive restore AND recommit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class AcademicLegacyCacheContractTest {
    @Test fun oldV5RowKeepsWeekMaskOrderAndEmbeddedMetaWithoutCrossingOwners() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, CampusDb::class.java).allowMainThreadQueries().build()
        try {
            val sql = db.openHelper.writableDatabase
            sql.execSQL("INSERT INTO session(id,owner,name,expired) VALUES(1,'demo-A','',0)")
            sql.execSQL("INSERT INTO terms(owner,term,synced,coverage,count,slots) VALUES('demo-A','2026-09-07',123,10,1,'08:00–08:45|08:55–09:40')")
            sql.execSQL("INSERT INTO lessons(owner,term,ordinal,week,day,start,length,name,room,time,method,badge,teacher,code,meta_category,meta_credits,meta_hours,meta_note) VALUES('demo-A','2026-09-07',0,3,2,1,2,'样例课','教室甲','08:00–09:40','考查','单周','示例教师','DEMO101','必修','2','32','旧备注')")
            val store = RoomStore(context) { db }
            val model = requireNotNull(store.cached("demo-A"))
            assertEquals(setOf(1, 3), model.covered)
            assertEquals(listOf("08:00–08:45","08:55–09:40"), model.slots)
            val row = model.rows.single()
            assertEquals(AssessmentMeta("必修","2","32","旧备注"), row.meta)
            assertEquals("DEMO101", row.code)
            assertEquals("示例教师", row.teacher)
            store.commit(store.restore(), model)
            assertEquals(model, store.cached("demo-A"))
            sql.query("SELECT ordinal,meta_category,meta_credits,meta_hours,meta_note,badge FROM lessons").use {
                assertTrue(it.moveToFirst())
                assertEquals(listOf("0","必修","2","32","旧备注","单周"), (0..5).map(it::getString))
                assertFalse(it.moveToNext())
            }
            assertTrue(runCatching { store.cached("demo-B") }.exceptionOrNull() is IllegalArgumentException)
        } finally { db.close() }
    }
}
