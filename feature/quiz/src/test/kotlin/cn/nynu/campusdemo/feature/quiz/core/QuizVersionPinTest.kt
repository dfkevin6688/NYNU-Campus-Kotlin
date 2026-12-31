package cn.nynu.campusdemo.feature.quiz.core

import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 题包版本更新/回滚场景：进行中的练习与考试固定原题包版本，用户状态不受更新影响。 */
class QuizVersionPinTest {
    private val shaV1 = "1".repeat(64)
    private val shaV2 = "2".repeat(64)

    private class VersionedSource : QuizQuestionSource {
        var manifest: QuizManifest = QuizManifest("release-v1", emptyList())
        val packs = HashMap<String, QuizCoursePack>()
        var currentSha: String = ""
        var manifestCalls = 0
        var loadCalls = 0
        var failManifest = false

        fun install(courseId: String, release: String, sha: String, questions: List<QuizQuestion>) {
            val counts = QuizType.entries.associateWith { type -> questions.count { it.type == type } }
            val info = QuizCourseInfo(courseId, "思想道德与法治", "思修", 1, counts, sha, 100)
            packs["$courseId#$sha"] = QuizCoursePack(info, questions)
            currentSha = sha
            manifest = QuizManifest(release, listOf(info))
        }

        fun activateVersion(courseId: String, release: String, sha: String) {
            val info = packs.getValue("$courseId#$sha").info
            manifest = QuizManifest(release, listOf(info))
            currentSha = sha
        }

        override suspend fun manifest(): QuizManifest {
            manifestCalls++
            if (failManifest) throw IllegalStateException("offline")
            return manifest
        }

        override suspend fun loadCourse(courseId: String): List<QuizQuestion> {
            loadCalls++
            return packs["$courseId#$currentSha"]?.questions ?: throw QuizPackFormatException("no pack")
        }

        override suspend fun loadCourseVersion(courseId: String, packSha256: String): QuizCoursePack? {
            loadCalls++
            return packs["$courseId#$packSha256"]
        }
    }

    private fun newCore(source: QuizQuestionSource, storage: QuizStorage): QuizStudyCore =
        QuizStudyCore(source, storage, Random(7), { 1000L }, { "session-fixed" })

    private fun courseA(vararg questions: QuizQuestion): List<QuizQuestion> = questions.toList()

    @Test
    fun ongoingSequenceStaysOnPinnedPackAfterUpgrade() = runTest {
        val source = VersionedSource()
        val v1 = courseA(
            QuizFixtures.single("A-001", "第一版题干一", "B"),
            QuizFixtures.single("A-002", "第一版题干二", "A"),
        )
        source.install(QuizFixtures.COURSE_A, "release-v1", shaV1, v1)
        val storage = QuizMemoryStorage()
        val core = newCore(source, storage)
        core.initialize()
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)!!
        assertEquals(shaV1, core.current().session(id)!!.packSha256)
        assertTrue(core.choose(id, "B"))
        assertTrue(core.jump(id, 1))
        assertTrue(core.toggleFavorite("1001/A-001"))

        // 服务端发布第二版：题干与答案都变了，且删除了 A-002、新增 A-003
        val v2 = courseA(
            QuizFixtures.single("A-001", "第二版题干一", "A"),
            QuizFixtures.single("A-003", "第二版新增题", "C"),
        )
        source.install(QuizFixtures.COURSE_A, "release-v2", shaV2, v2)
        core.manifest(force = true)
        assertEquals("release-v2", core.manifest().version)

        // 旧会话仍按第一版题包恢复：原题序、原题干、原判分、答题与错题不受影响
        val resumed = core.sessionSnapshot(id)!!
        assertEquals(listOf("1001/A-001", "1001/A-002"), resumed.session.questionIds)
        assertEquals("第一版题干二", resumed.question.stem)
        assertEquals(shaV1, resumed.session.packSha256)
        assertEquals(2, resumed.total)
        assertEquals(1, resumed.session.position)
        assertEquals(setOf(0), resumed.answeredPositions)
        assertNull(resumed.feedback)
        assertTrue(core.choose(id, "B")) // 仍在第一版上作答（A-002 第一版答案 A，选 B 判错）
        val state = core.current()
        assertEquals(setOf("1001/A-001", "1001/A-002"), state.completed)
        assertEquals(1, state.wrong["1001/A-002"])
        assertTrue("1001/A-001" in state.favorites)

        // 新开的随机/考试会话使用第二版题包，并固定第二版
        val randomId = core.startSession(QuizFixtures.COURSE_A, QuizMode.Random, 2)!!
        assertEquals(shaV2, core.current().session(randomId)!!.packSha256)
        val fresh = core.sessionSnapshot(randomId)!!
        assertEquals(setOf("1001/A-001", "1001/A-003"), fresh.session.questionIds.toSet())
        assertEquals("第二版题干一", fresh.session.questionIds.map { core.findQuestion(it)!!.stem }.first { it.contains("题干一") })

        // 旧会话中已被第二版删除的题目仍可收藏/取消（按缓存的第一版题包解析）
        assertTrue(core.toggleFavorite("1001/A-002"))
        assertTrue("1001/A-002" in core.current().favorites)
        assertTrue(core.toggleFavorite("1001/A-002"))
        assertFalse("1001/A-002" in core.current().favorites)

        // 退出重进（新核心实例）仍按第一版恢复旧会话
        val restarted = newCore(source, storage)
        restarted.initialize()
        val again = restarted.sessionSnapshot(id)!!
        assertEquals("第一版题干二", again.at(1).question.stem)
        assertEquals(shaV1, again.session.packSha256)
        assertEquals(setOf(0, 1), again.answeredPositions)
        assertTrue(again.feedback?.correct == false)
    }

    @Test
    fun examIsGradedAgainstPinnedPackAfterUpgradeAndRollback() = runTest {
        val source = VersionedSource()
        source.install(QuizFixtures.COURSE_A, "release-v1", shaV1, courseA(
            QuizFixtures.single("A-001", "一题", "B"),
            QuizFixtures.single("A-002", "二题", "A"),
        ))
        val storage = QuizMemoryStorage()
        val core = newCore(source, storage)
        core.initialize()
        val examId = core.startSession(QuizFixtures.COURSE_A, QuizMode.Exam, 2)!!
        val session = core.current().session(examId)!!
        assertEquals(shaV1, session.packSha256)
        val first = session.questionIds[0].substringAfter('/')
        val second = session.questionIds[1].substringAfter('/')
        // 第一题选对（第一版答案），第二题故意选错
        assertTrue(core.choose(examId, if (first == "A-001") "B" else "A"))
        assertTrue(core.jump(examId, 1))
        assertTrue(core.choose(examId, "C")) // 第二题两版答案均非 C
        assertTrue(core.toggleFavorite("1001/A-001"))
        assertTrue(core.toggleFavorite("1001/A-002"))

        // 发布第二版：两题答案互换，旧试卷不能按新答案判分
        source.install(QuizFixtures.COURSE_A, "release-v2", shaV2, courseA(
            QuizFixtures.single("A-001", "一题 v2", "A"),
            QuizFixtures.single("A-002", "二题 v2", "B"),
        ))
        core.manifest(force = true)
        val outcome = core.submitExam(examId)!!
        assertEquals(2, outcome.summary.total)
        assertEquals(1, outcome.summary.correct)
        assertEquals(1, outcome.summary.wrong)
        assertEquals(0, outcome.summary.unanswered)
        assertEquals(50, outcome.summary.score)
        assertEquals(1, outcome.wrongItems.size)
        assertEquals(1, core.current().wrong[outcome.wrongItems.single().question.key])
        assertEquals(setOf("1001/A-001", "1001/A-002"), core.current().completed)
        assertEquals(setOf("1001/A-001", "1001/A-002"), core.current().favorites)
        assertTrue(core.current().results.containsKey(examId))

        // 重复交卷幂等，不重复记错
        val again = core.submitExam(examId)!!
        assertTrue(again.alreadySubmitted)
        assertEquals(50, again.summary.score)
        assertEquals(1, core.current().wrong.values.sum())

        // 回滚到第一版后再开考试：新试卷使用回滚后的题包版本
        source.activateVersion(QuizFixtures.COURSE_A, "release-v1", shaV1)
        core.manifest(force = true)
        val nextExam = core.startSession(QuizFixtures.COURSE_A, QuizMode.Exam, 2)!!
        assertEquals(shaV1, core.current().session(nextExam)!!.packSha256)

        // 退出重进仍保留错题/收藏/成绩与固定版本
        val restarted = newCore(source, storage)
        restarted.initialize()
        val state = restarted.current()
        assertEquals(1, state.wrong.values.sum())
        assertEquals(2, state.favorites.size)
        assertEquals(50, state.results[examId]?.score)
        assertEquals(shaV1, state.session(examId)?.packSha256)
    }

    @Test
    fun missingPinnedPackFallsBackToCurrentAndMigratesByStableId() = runTest {
        val source = VersionedSource()
        source.install(QuizFixtures.COURSE_A, "release-v1", shaV2, courseA(
            QuizFixtures.single("A-001", "新版保留题", "A"),
            QuizFixtures.single("A-003", "新版题目", "C"),
        ))
        val pinnedMissing = shaV1 // 来源与本地缓存都没有第一版
        val legacy = QuizState(
            sessions = listOf(QuizSessionState(
                id = "old-session", courseId = QuizFixtures.COURSE_A, mode = QuizMode.Sequence,
                types = setOf(QuizType.Single), questionIds = listOf("1001/A-001", "1001/A-REMOVED"),
                position = 1, answers = mapOf("1001/A-REMOVED" to QuizAnswer(setOf("A"))),
                checked = setOf("1001/A-001"), packSha256 = pinnedMissing,
            )),
            completed = setOf("1001/A-001"),
        )
        val core = newCore(source, QuizMemoryStorage(QuizStateCodec.encode(legacy)))
        core.initialize()
        val snapshot = core.sessionSnapshot("old-session")!!
        assertEquals(listOf("1001/A-001"), snapshot.session.questionIds)
        assertEquals(0, snapshot.session.position)
        assertEquals(shaV2, snapshot.session.packSha256)
        assertEquals(1, snapshot.total)
        assertEquals("新版保留题", snapshot.question.stem)
        // 迁移结果已持久化，旧题输入被清理且不再尝试加载缺失版本
        val saved = core.current().session("old-session")!!
        assertEquals(shaV2, saved.packSha256)
        assertTrue(saved.answers.isEmpty())
    }

    @Test
    fun legacyStateWithoutPackFieldResumesAndAdoptsCurrentVersion() = runTest {
        val source = VersionedSource()
        source.install(QuizFixtures.COURSE_A, "release-v1", shaV1, courseA(
            QuizFixtures.single("A-001", "一题", "A"),
        ))
        val legacyJson = """
            {"v":1,"sessions":[{"id":"1001/Sequence/Single","course":"1001","mode":"Sequence",
             "types":["Single"],"ids":["1001/A-001"],"position":0,
             "answers":{"1001/A-001":{"c":["A"],"b":[]}},"checked":[],"submitted":false,"createdAt":5}],
             "completed":[],"wrong":{},"favorites":[],"results":{}}
        """.trimIndent()
        val core = newCore(source, QuizMemoryStorage(legacyJson))
        core.initialize()
        assertEquals("", core.latestResumable(QuizFixtures.COURSE_A)!!.packSha256)
        val snapshot = core.sessionSnapshot("1001/Sequence/Single")!!
        assertEquals(shaV1, snapshot.session.packSha256)
        assertEquals(setOf("A"), snapshot.session.answers["1001/A-001"]!!.choices)
    }

    @Test
    fun examWithMissingPinnedPackIsNeverGradedByCurrentPack() = runTest {
        // 服务端当前为第二版（答案已与第一版不同）；旧试卷固定的第一版题包本地已不存在
        val source = VersionedSource()
        source.install(QuizFixtures.COURSE_A, "release-v2", shaV2, courseA(
            QuizFixtures.single("A-001", "新版一题", "A"),
            QuizFixtures.single("A-002", "新版二题", "B"),
        ))
        val examId = "exam-missing-pin"
        val legacyExam = QuizState(sessions = listOf(QuizSessionState(
            id = examId, courseId = QuizFixtures.COURSE_A, mode = QuizMode.Exam,
            types = setOf(QuizType.Single), questionIds = listOf("1001/A-001", "1001/A-002"),
            position = 0,
            answers = mapOf(
                // 按第一版作答：A-001 选 B（对）、A-002 选 C（错）
                "1001/A-001" to QuizAnswer(setOf("B")), "1001/A-002" to QuizAnswer(setOf("C")),
            ),
            packSha256 = shaV1,
        )))
        val storage = QuizMemoryStorage(QuizStateCodec.encode(legacyExam))
        val core = newCore(source, storage)
        core.initialize()

        // 不能把旧试卷挂到当前版本：快照不可用、不改写会话版本/题目/答案、不允许继续作答
        assertNull(core.sessionSnapshot(examId))
        assertFalse(core.choose(examId, "A"))
        assertFalse(core.fillBlank(examId, 0, "x"))
        // 交卷被拒绝：不判分、不写成绩、不记错题/进度、不标记已提交
        assertNull(core.submitExam(examId))
        val after = core.current()
        assertTrue(after.results.isEmpty())
        assertTrue(after.wrong.isEmpty())
        assertTrue(after.completed.isEmpty())
        val session = after.session(examId)!!
        assertFalse(session.submitted)
        assertEquals(shaV1, session.packSha256)
        assertEquals(listOf("1001/A-001", "1001/A-002"), session.questionIds)
        assertEquals(setOf("B"), session.answers["1001/A-001"]!!.choices)

        // 退出重进（重新解码）仍保持原样；若当前目录版本恰好回到同一固定版本才允许判分
        source.install(QuizFixtures.COURSE_A, "release-v1", shaV1, courseA(
            QuizFixtures.single("A-001", "旧版一题", "B"),
            QuizFixtures.single("A-002", "旧版二题", "A"),
        ))
        val restarted = newCore(source, storage)
        restarted.initialize()
        val outcome = restarted.submitExam(examId)!!
        assertEquals(2, outcome.summary.total)
        assertEquals(1, outcome.summary.correct)
        assertEquals(1, outcome.summary.wrong)
        assertEquals(50, outcome.summary.score)
        assertEquals(shaV1, restarted.current().session(examId)!!.packSha256)
    }

    @Test
    fun examPinnedToV2IsNeverGradedWithFallbackV1WhenV2DownloadFails() = runTest {
        val v1Questions = courseA(QuizFixtures.single("A-001", "第一版题", "A"))
        val v2Questions = courseA(QuizFixtures.single("A-001", "第二版题", "B"))
        fun pack(sha: String, questions: List<QuizQuestion>): QuizCoursePack {
            val counts = QuizType.entries.associateWith { type -> questions.count { it.type == type } }
            return QuizCoursePack(
                QuizCourseInfo(QuizFixtures.COURSE_A, "思想道德与法治", "思修", 1, counts, sha, 100),
                questions,
            )
        }
        val oldV1 = pack(shaV1, v1Questions)
        val currentV2 = pack(shaV2, v2Questions)
        val source = object : QuizQuestionSource {
            var failCurrent = true
            override suspend fun manifest(): QuizManifest =
                QuizManifest("release-v2", listOf(currentV2.info))
            override suspend fun loadCourse(courseId: String): List<QuizQuestion> =
                throw QuizPackFormatException("legacy load must not be used for versioned packs")
            override suspend fun loadCourseVersion(courseId: String, packSha256: String): QuizCoursePack? {
                if (packSha256 == shaV1) return oldV1
                if (packSha256 == shaV2) {
                    if (failCurrent) throw java.io.IOException("503 quiz_book_unavailable")
                    return currentV2
                }
                return null
            }
            override suspend fun fallbackCourse(courseId: String): QuizCoursePack? =
                if (courseId == QuizFixtures.COURSE_A) oldV1 else null
        }
        val pinnedExam = QuizState(sessions = listOf(QuizSessionState(
            id = "exam-v2", courseId = QuizFixtures.COURSE_A, mode = QuizMode.Exam,
            types = setOf(QuizType.Single), questionIds = listOf("1001/A-001"), position = 0,
            answers = mapOf("1001/A-001" to QuizAnswer(setOf("B"))),
            packSha256 = shaV2,
        )))
        val storage = QuizMemoryStorage(QuizStateCodec.encode(pinnedExam))
        val core = newCore(source, storage)
        core.initialize()

        // 目录 v2、v2 下载失败、本地只有 v1：展示可回退到实际 v1，但 v2 槽位必须保持缺失
        val shown = core.course(QuizFixtures.COURSE_A)
        assertEquals(shaV1, shown.info.packSha256)
        assertEquals("第一版题", shown.questions.single().stem)
        assertNull(core.courseVersion(QuizFixtures.COURSE_A, shaV2))
        assertEquals(shaV1, core.courseVersion(QuizFixtures.COURSE_A, shaV1)!!.info.packSha256)

        // 固定 v2 的旧试卷：恢复/作答/交卷全部拒绝，不改 pin、不写成绩/错题/进度
        assertNull(core.sessionSnapshot("exam-v2"))
        assertFalse(core.choose("exam-v2", "A"))
        assertFalse(core.fillBlank("exam-v2", 0, "x"))
        assertNull(core.submitExam("exam-v2"))
        val blocked = core.current()
        assertTrue(blocked.results.isEmpty())
        assertTrue(blocked.wrong.isEmpty())
        assertTrue(blocked.completed.isEmpty())
        val untouched = blocked.session("exam-v2")!!
        assertEquals(shaV2, untouched.packSha256)
        assertFalse(untouched.submitted)
        assertEquals(listOf("1001/A-001"), untouched.questionIds)
        assertEquals(setOf("B"), untouched.answers["1001/A-001"]!!.choices)

        // 同进程恢复 v2 下载：按 v2 答案判 100 分，重复交卷幂等不重复记账
        source.failCurrent = false
        val outcome = core.submitExam("exam-v2")!!
        assertEquals(1, outcome.summary.total)
        assertEquals(1, outcome.summary.correct)
        assertEquals(0, outcome.summary.wrong)
        assertEquals(100, outcome.summary.score)
        val done = core.current()
        assertEquals(shaV2, done.session("exam-v2")!!.packSha256)
        assertEquals(1, done.results.size)
        assertTrue(done.wrong.isEmpty())
        assertEquals(setOf("1001/A-001"), done.completed)
        assertEquals(shaV2, core.course(QuizFixtures.COURSE_A).info.packSha256)
        val again = core.submitExam("exam-v2")!!
        assertTrue(again.alreadySubmitted)
        assertEquals(100, again.summary.score)
        assertEquals(1, core.current().results.size)
        assertTrue(core.current().wrong.isEmpty())
        assertEquals(setOf("1001/A-001"), core.current().completed)
    }

    @Test
    fun stateCodecRoundTripsPackVersionAndDefaultsMissingField() = runTest {
        val state = QuizState(sessions = listOf(
            QuizSessionState("s1", "1001", QuizMode.Exam, setOf(QuizType.Single), listOf("1001/A-001"),
                packSha256 = shaV1),
            QuizSessionState("s2", "1001", QuizMode.Sequence, setOf(QuizType.Single), listOf("1001/A-001")),
        ))
        val decoded = QuizStateCodec.decode(QuizStateCodec.encode(state))
        assertEquals(shaV1, decoded.session("s1")!!.packSha256)
        assertEquals("", decoded.session("s2")!!.packSha256)
    }

    @Test
    fun failedManifestRefreshKeepsPreviousCatalogAndResumeLabelNeedsNoPack() = runTest {
        val source = VersionedSource()
        source.install(QuizFixtures.COURSE_A, "release-v1", shaV1, courseA(
            QuizFixtures.single("A-001", "一题", "A"),
        ))
        val storage = QuizMemoryStorage()
        val core = newCore(source, storage)
        core.initialize()
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)!!
        assertNotNull(id)
        source.failManifest = true
        assertEquals("release-v1", core.manifest(force = true).version)
        // latestResumable 只读状态，不再触发题包加载
        val loadsBefore = source.loadCalls
        val resume = core.latestResumable(QuizFixtures.COURSE_A)
        assertEquals(id, resume?.id)
        assertEquals(loadsBefore, source.loadCalls)
        assertNull(core.latestResumable("unknown-course"))
    }
}
