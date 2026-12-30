package cn.nynu.campusdemo.feature.academic

import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import cn.nynu.campusdemo.AcademicCache
import cn.nynu.campusdemo.data.local.BundledCampusDirectories
import cn.nynu.campusdemo.CampusDb
import cn.nynu.campusdemo.Glyph
import cn.nynu.campusdemo.core.model.Schedule
import cn.nynu.campusdemo.feature.timetable.SyncReply
import cn.nynu.campusdemo.feature.trajectory.TraceRow
import cn.nynu.campusdemo.core.model.campusDay
import cn.nynu.campusdemo.core.model.validOwner
import cn.nynu.campusdemo.feature.trajectory.mergeTrace
import cn.nynu.campusdemo.feature.trajectory.parseTrace

internal enum class Academic(val title: String, val kind: String, val icon: String) {
    Grades("成绩查询", "grades", Glyph.chart),
    Trace("行为轨迹", "trajectory", Glyph.pin),
    Plan("培养方案", "curriculum", Glyph.book),
    Rooms("空教室", "classroom", Glyph.grid)
}

internal data class AcademicPage(
    val topic: Academic, val synced: Long = 0, val issue: String = "",
    val grades: List<GradeRow> = emptyList(), val current: String = "",
    val trace: List<TraceRow> = emptyList(), val plan: StudyPlan? = null,
    val terms: List<Pair<String, String>> = emptyList(),
    val catalog: JSONObject? = null, val catalogTerm: String = "", val filter: RoomFilter = RoomFilter(""), val answer: RoomAnswer? = null
)

internal fun academicPage(topic: Academic, schedule: Schedule?): AcademicPage {
    val start = schedule?.termStart ?: campusDay()
    val fall = start.monthValue >= 8
    val year = if (fall) start.year else start.year - 1
    val today = campusDay()
    return AcademicPage(topic, terms = listOf(("$year," + if (fall) "0" else "1") to ("$year 学年" + if (fall) "第一学期" else "第二学期")), current = "$year-" + if (fall) "1" else "2",
        filter = RoomFilter("$year," + if (fall) "0" else "1",
            week = schedule?.weekAt(today) ?: 1, day = today.dayOfWeek.value))
}

internal fun checkedAcademicData(owner: String, topic: Academic, reply: SyncReply): JSONObject {
    // Even a matching identity cannot authorize a payload accompanying an expired session.
    require(!reply.auth && validOwner(owner) && reply.owner.equals(owner, true))
    val data = requireNotNull(reply.data)
    // The portal reader checks each event's owner before returning the compact list.
    if (topic != Academic.Trace) require(data.optString("schoolAccount").equals(owner, true))
    return data
}

internal fun decodeAcademic(base: AcademicPage, data: JSONObject): AcademicPage = when (base.topic) {
    Academic.Grades -> base.copy(grades = parseGrades(data),
        current = data.optString("currentTerm").takeIf { it.matches(Regex("20[0-9]{2}-[12]")) } ?: base.current)
    Academic.Plan -> base.copy(plan = parsePlan(data))
    Academic.Trace -> base.copy(trace = mergeTrace(parseTrace(data.getJSONArray("rows")), emptyList()))
    Academic.Rooms -> error("教室目录只读取安装包")
}

// Only the directory snapshot is shared between terms, never a live occupancy result.
internal fun bundledRoomPage(base: AcademicPage, snapshots: JSONObject): AcademicPage {
    require(base.topic == Academic.Rooms)
    val source = base.filter.term.takeIf(snapshots::has)
        ?: snapshots.keys().asSequence().filter { it.matches(Regex("20[0-9]{2},[01]")) }.maxOrNull()
        ?: error("安装包缺少教室目录")
    val catalog = snapshots.getJSONObject(source)
    val options = catalog.getJSONArray("campusOptions")
    val nodes = catalog.getJSONObject("campuses")
    val ids = List(options.length()) { options.getJSONArray(it).getString(0) }.filter {
        val node = nodes.optJSONObject(it)
        node?.optJSONObject("timeCatalog") != null || node?.optJSONObject("roomCatalog") != null
    }
    val campus = base.filter.campus.takeIf { it in ids } ?: ids.first()
    val node = nodes.getJSONObject(campus)
    val weeks = node.optJSONObject("roomCatalog")?.optInt("termWeeks", 30) ?: 30
    require(weeks in 1..30)
    val all = catalog.optJSONArray("terms")
    val terms = (0 until (all?.length() ?: 0)).mapNotNull { index ->
        val option = all?.optJSONArray(index) ?: return@mapNotNull null
        val id = option.optString(0)
        if (id.matches(Regex("20[0-9]{2},[01]"))) id to option.optString(1) else null
    }
    return base.copy(terms = (terms + base.terms).distinctBy { it.first }, catalog = catalog, catalogTerm = source, filter = base.filter.copy(campus = campus,
        week = base.filter.week.coerceAtMost(weeks), mode = if (node.optJSONObject("timeCatalog") != null) "time" else "room",
        building = "", type = "", room = ""), answer = null)
}

internal class AcademicRepository(
    private val app: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : AcademicDataSource {
    private val db get() = CampusDb.get(app)
    // Never consult a formerly downloaded directory when opening or switching terms.
    private val roomSnapshots by lazy {
        BundledCampusDirectories.read(app.assets, BundledCampusDirectories.CLASSROOM)
    }
    override suspend fun load(owner: String, page: AcademicPage): AcademicPage = withContext(io) {
        if (page.topic == Academic.Rooms) return@withContext bundledRoomPage(page, roomSnapshots)
        val cached = db.withTransaction {
            require(db.campus().session()?.owner == owner)
            db.campus().academic(owner, page.topic.kind)
        }
        if (cached == null) page else decodeAcademic(page, JSONObject(cached.payload)).copy(synced = cached.synced)
    }

    override suspend fun accept(owner: String, page: AcademicPage, reply: SyncReply, search: Boolean): AcademicPage =
        withContext(io) {
            val data = checkedAcademicData(owner, page.topic, reply)
            if (search) {
                require(page.topic == Academic.Rooms)
                return@withContext page.copy(answer = parseAnswer(data.getJSONObject("classroom"), page.filter.mode), issue = "")
            }
            val payload = JSONObject()
            val decoded = when (page.topic) {
                Academic.Grades -> {
                    payload.put("grades", data.getJSONArray("grades"))
                        .put("currentTerm", data.optString("currentTerm"))
                    decodeAcademic(page, payload).also { payload.put("grades", encodeGrades(it.grades)) }
                }
                Academic.Plan -> {
                    payload.put("curriculum", data.getJSONObject("curriculum"))
                    decodeAcademic(page, payload)
                }
                Academic.Trace -> {
                    val fresh = parseTrace(JSONArray(data.getString("rows")))
                    if (fresh.isEmpty() && page.trace.isNotEmpty())
                        return@withContext page.copy(issue = "本次未返回记录，保留上次轨迹。")
                    val merged = mergeTrace(fresh, page.trace)
                    val rows = JSONArray()
                    merged.forEach {
                        rows.put(JSONObject().put("time", it.time).put("place", it.place)
                            .put("direction", it.direction).put("gate", it.gate))
                    }
                    payload.put("rows", rows)
                    // The fresh and cached rows have already been validated by parseTrace.
                    page.copy(trace = merged)
                }
                Academic.Rooms -> error("教室仅支持实时查询")
            }
            val now = System.currentTimeMillis()
            val body = payload.toString()
            require(body.toByteArray().size < 1_500_000)
            db.withTransaction {
                val dao = db.campus()
                require(dao.session()?.owner == owner)
                dao.save(AcademicCache(owner, page.topic.kind, now, body))
            }
            decoded.copy(synced = now, issue = "")
        }
}
