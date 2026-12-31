package cn.nynu.campusdemo.feature.quiz.core

import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuizStudyCoreTest {
    private var clockValue = 1_000L

    private fun newCore(storage: QuizStorage, source: QuizQuestionSource = QuizFixtures.source()): QuizStudyCore =
        QuizStudyCore(source, storage, Random(11), { clockValue++ }, { "session-${clockValue++}" })

    @Test
    fun sequenceFollowsSourceOrderAndResumesAcrossRestart() = runTest {
        val storage = QuizMemoryStorage()
        val core = newCore(storage)
        core.initialize()
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)
        assertNotNull(id)
        val first = core.sessionSnapshot(id!!)!!
        assertEquals(listOf("A-001", "A-002", "A-003", "A-004", "A-005", "A-006"),
            first.session.questionIds.map { it.substringAfter('/') })
        assertEquals("A-001", first.question.sourceId)
        assertEquals(6, first.total)
        assertNull(first.feedback)
        assertFalse(first.canConfirm)

        assertTrue(core.choose(id, "B"))
        assertFalse(core.fillBlank(id, 0, "不应写入选择题"))
        assertTrue(core.current().session(id)!!.answers["1001/A-001"]!!.blanks.isEmpty())
        assertTrue(core.jump(id, 2))
        assertTrue(core.choose(id, "A"))
        assertTrue(core.jump(id, 0))
        assertTrue(core.confirm(id))
        assertFalse(core.choose(id, "A")) // 已提交的练习题目不可改
        val checked = core.sessionSnapshot(id)!!
        assertEquals(setOf(0, 2), checked.answeredPositions)
        assertEquals(true, checked.feedback?.correct)
        assertEquals(setOf("B"), core.current().session(id)!!.answers["1001/A-001"]!!.choices)

        val restarted = newCore(storage)
        restarted.initialize()
        val resumed = restarted.latestResumable(QuizFixtures.COURSE_A)
        assertEquals(id, resumed?.id)
        assertEquals(0, resumed?.position)
        val again = restarted.sessionSnapshot(id)!!
        assertEquals(first.session.questionIds, again.session.questionIds)
        assertEquals(setOf("B"), again.session.answers["1001/A-001"]!!.choices)
        assertEquals(setOf("A"), again.session.answers["1001/A-003"]!!.choices)
        assertEquals(setOf("A-001", "A-003"), again.session.checked.map { it.substringAfter('/') }.toSet())
        assertEquals(0, restarted.latestResumable(QuizFixtures.COURSE_A)?.position)
    }

    @Test
    fun randomSessionShufflesOnceWithoutDuplicatesAndKeepsOtherSessions() = runTest {
        val storage = QuizMemoryStorage()
        val core = newCore(storage)
        core.initialize()
        val seq = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)!!
        val random1 = core.startSession(QuizFixtures.COURSE_A, QuizMode.Random)!!
        val random2 = core.startSession(QuizFixtures.COURSE_A, QuizMode.Random)!!
        assertNotEquals(seq, random1)
        assertNotEquals(random1, random2)
        val ids1 = core.current().session(random1)!!.questionIds
        val ids2 = core.current().session(random2)!!.questionIds
        assertEquals(6, ids1.size)
        assertEquals(ids1.size, ids1.toSet().size)
        assertEquals(ids2.size, ids2.toSet().size)
        assertTrue(ids1.toSet() == ids2.toSet())
        assertNotEquals(ids1, ids2)
        // 原有顺序会话不被覆盖
        assertEquals(listOf("A-001", "A-002", "A-003", "A-004", "A-005", "A-006"),
            core.current().session(seq)!!.questionIds.map { it.substringAfter('/') })
        // 打乱只发生一次：恢复后题序不变
        val restarted = newCore(storage)
        restarted.initialize()
        assertEquals(ids1, restarted.current().session(random1)!!.questionIds)
        assertEquals(random2, restarted.latestResumable(QuizFixtures.COURSE_A)?.id)
    }

    @Test
    fun filtersArePerCourseAndTypeCombinationsKeepIndependentSessions() = runTest {
        val core = newCore(QuizMemoryStorage())
        core.initialize()
        assertEquals(setOf(QuizType.Single, QuizType.Multiple, QuizType.Judgment, QuizType.Fill),
            core.selectedTypes(QuizFixtures.COURSE_A))
        assertEquals(setOf(QuizType.Single, QuizType.Judgment), core.selectedTypes(QuizFixtures.COURSE_B))

        assertTrue(core.saveFilters(QuizFixtures.COURSE_A, setOf(QuizType.Single)))
        assertEquals(2, core.availableCount(QuizFixtures.COURSE_A))
        val onlySingle = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)!!
        assertEquals(listOf("A-001", "A-005"),
            core.current().session(onlySingle)!!.questionIds.map { it.substringAfter('/') })

        assertTrue(core.saveFilters(QuizFixtures.COURSE_A, setOf(QuizType.Multiple, QuizType.Fill)))
        assertEquals(3, core.availableCount(QuizFixtures.COURSE_A))
        val mixed = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)!!
        assertNotEquals(onlySingle, mixed)
        assertEquals(listOf("A-002", "A-004", "A-006"),
            core.current().session(mixed)!!.questionIds.map { it.substringAfter('/') })
        assertNotNull(core.current().session(onlySingle))

        assertFalse(core.saveFilters(QuizFixtures.COURSE_A, emptySet()))
        assertTrue(core.saveFilters(QuizFixtures.COURSE_A, setOf(QuizType.Fill, QuizType.Single)))
        // 另一门课保持默认题型，不被 A 课程的设置污染
        assertEquals(setOf(QuizType.Single, QuizType.Judgment), core.selectedTypes(QuizFixtures.COURSE_B))
        val courseB = core.startSession(QuizFixtures.COURSE_B, QuizMode.Sequence)!!
        assertEquals(listOf("B-001", "B-002"),
            core.current().session(courseB)!!.questionIds.map { it.substringAfter('/') })
        assertTrue(core.current().session(courseB)!!.questionIds.all { it.startsWith("1002/") })
    }

    @Test
    fun searchUsesCourseFiltersBeforeCountingOrLimitingMatches() = runTest {
        val core = newCore(QuizMemoryStorage())
        core.initialize()
        val query = "中国 特色"
        val unfiltered = core.search(QuizFixtures.COURSE_A, query)
        assertTrue(unfiltered.hits.any { it.question.type == QuizType.Judgment })

        assertTrue(core.saveFilters(QuizFixtures.COURSE_A, setOf(QuizType.Multiple)))
        val filtered = core.search(QuizFixtures.COURSE_A, query, limit = 1)
        assertEquals(1, filtered.total)
        assertEquals("A-002", filtered.hits.single().question.sourceId)
        assertEquals("A-002", core.search(QuizFixtures.COURSE_A, "甲").hits.single().question.sourceId)

        val otherCourse = core.search(QuizFixtures.COURSE_B, query)
        assertEquals(setOf(QuizType.Single, QuizType.Judgment), otherCourse.hits.map { it.question.type }.toSet())
    }

    @Test
    fun practiceConfirmGradesFourTypesAndAccumulatesWrongAttempts() = runTest {
        val core = newCore(QuizMemoryStorage())
        core.initialize()
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)!!
        // 单选答错
        assertTrue(core.choose(id, "A"))
        assertEquals(false, core.sessionSnapshot(id)!!.feedback?.correct)
        assertFalse(core.choose(id, "B"))
        assertEquals(1, core.current().wrong["1001/A-001"])
        // 重复确认不重复计数
        assertTrue(core.confirm(id))
        assertEquals(1, core.current().wrong["1001/A-001"])
        assertEquals(setOf("1001/A-001"), core.current().completed)

        // 多选必须集合完全匹配：先选两个（错），另一新会话再全选
        assertTrue(core.jump(id, 1))
        assertTrue(core.choose(id, "A"))
        assertTrue(core.choose(id, "B"))
        assertNull(core.sessionSnapshot(id)!!.feedback)
        assertTrue(core.confirm(id))
        assertEquals(false, core.sessionSnapshot(id)!!.feedback?.correct)
        assertEquals(1, core.current().wrong["1001/A-002"])

        val second = core.startSession(QuizFixtures.COURSE_A, QuizMode.Random)!!
        val posMulti = core.sessionSnapshot(second)!!.session.questionIds.indexOf("1001/A-002")
        assertTrue(posMulti >= 0)
        assertTrue(core.jump(second, posMulti))
        assertTrue(core.choose(second, "A"))
        assertTrue(core.choose(second, "B"))
        assertTrue(core.choose(second, "C"))
        assertTrue(core.confirm(second))
        assertEquals(true, core.sessionSnapshot(second)!!.feedback?.correct)
        // 同题再次答错累加次数
        val third = core.startSession(QuizFixtures.COURSE_A, QuizMode.Random)!!
        val posAgain = core.sessionSnapshot(third)!!.session.questionIds.indexOf("1001/A-002")
        assertTrue(core.jump(third, posAgain))
        assertTrue(core.choose(third, "A"))
        assertTrue(core.confirm(third))
        assertEquals(2, core.current().wrong["1001/A-002"])

        // 判断题与填空题
        val fourth = core.startSession(QuizFixtures.COURSE_A, QuizMode.Random)!!
        val order = core.sessionSnapshot(fourth)!!.session.questionIds
        assertTrue(core.jump(fourth, order.indexOf("1001/A-003")))
        assertFalse(core.confirm(fourth)) // 未作答不可提交
        assertTrue(core.choose(fourth, "A"))
        assertEquals(true, core.sessionSnapshot(fourth)!!.feedback?.correct)

        assertTrue(core.jump(fourth, order.indexOf("1001/A-006")))
        assertTrue(core.fillBlank(fourth, 0, "  公平正义 "))
        assertNull(core.sessionSnapshot(fourth)!!.feedback)
        assertTrue(core.confirm(fourth))
        val fillFeedback = core.sessionSnapshot(fourth)!!.feedback!!
        assertEquals(true, fillFeedback.correct)
        assertEquals("公正 / 公平正义", fillFeedback.answer)

        // 进度按已提交的不同题 ID 去重
        val unique = core.current().completed
        assertEquals(unique.size, unique.toSet().size)
        assertTrue(unique.containsAll(setOf("1001/A-001", "1001/A-002", "1001/A-003", "1001/A-006")))
        assertEquals(2, core.wrongItems(QuizFixtures.COURSE_A).size)
        assertEquals(2, core.wrongItems(QuizFixtures.COURSE_A).first { it.question.sourceId == "A-002" }.wrongAttempts)
    }

    @Test
    fun wrongCanBeRemovedWithoutRemovingProgressOrFavoriteAndCanReturn() = runTest {
        val storage = QuizMemoryStorage()
        val core = newCore(storage)
        core.initialize()
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)!!
        val key = core.sessionSnapshot(id)!!.question.key
        assertTrue(core.choose(id, "A", key))
        assertTrue(core.toggleFavorite(key))

        storage.rejectWrites = true
        assertFalse(core.removeWrong(key))
        assertEquals(1, core.current().wrong[key])
        storage.rejectWrites = false
        assertTrue(core.removeWrong(key))
        assertTrue(core.removeWrong(key))

        val reopened = newCore(storage)
        reopened.initialize()
        assertTrue(reopened.wrongItems(QuizFixtures.COURSE_A).isEmpty())
        assertEquals(setOf(key), reopened.current().favorites)
        assertEquals(setOf(key), reopened.current().completed)
        assertEquals(false, reopened.sessionSnapshot(id)!!.feedback?.correct)

        val next = reopened.startSession(QuizFixtures.COURSE_A, QuizMode.Random)!!
        val nextPosition = reopened.current().session(next)!!.questionIds.indexOf(key)
        assertTrue(reopened.jump(next, nextPosition))
        assertTrue(reopened.choose(next, "A", key))
        assertEquals(1, reopened.wrongItems(QuizFixtures.COURSE_A).single().wrongAttempts)
    }

    @Test
    fun staleChoiceCannotAnswerTheNextQuestion() = runTest {
        val core = newCore(QuizMemoryStorage())
        core.initialize()
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)!!
        val previous = core.sessionSnapshot(id)!!.question.key
        assertTrue(core.jump(id, 2))
        assertFalse(core.choose(id, "A", previous))
        assertTrue(core.current().session(id)!!.answers.isEmpty())
        assertTrue(core.current().completed.isEmpty())
    }

    @Test
    fun favoritesAndReviewAreScopedByCourse() = runTest {
        val core = newCore(QuizMemoryStorage())
        core.initialize()
        assertTrue(core.toggleFavorite("1001/A-002"))
        assertTrue(core.toggleFavorite("1002/B-002"))
        assertEquals(listOf("A-002"), core.favoriteItems(QuizFixtures.COURSE_A).map { it.question.sourceId })
        assertEquals(listOf("B-002"), core.favoriteItems(QuizFixtures.COURSE_B).map { it.question.sourceId })
        val explained = core.questionDetail("1001/A-001")!!
        assertEquals("出处：教材绪论", explained.feedback.explanation)
        assertNull(explained.feedback.correct)
        assertEquals("B. 选项乙", explained.feedback.answer)
        assertFalse(explained.favorite)
        val noExplanation = core.questionDetail("1001/A-005")!!
        assertNull(noExplanation.feedback.explanation)
        assertEquals("D. 选项丁", noExplanation.feedback.answer)
        assertTrue(core.questionDetail("9999/X") == null)
        assertFalse(core.toggleFavorite("1001/UNKNOWN"))
        assertTrue(core.toggleFavorite("1001/A-002"))
        assertTrue(core.favoriteItems(QuizFixtures.COURSE_A).isEmpty())
        assertNull(core.questionDetail("1001/A-003")!!.feedback.explanation)
    }

    @Test
    fun missingQuestionIsMigratedByStableIdOnResume() = runTest {
        val storage = QuizMemoryStorage()
        val core = newCore(storage)
        core.initialize()
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)!!
        assertTrue(core.choose(id, "B"))
        assertTrue(core.jump(id, 5))
        val shortened = QuizFixtures.source(QuizFixtures.courseAQuestions().filter { it.sourceId != "A-006" })
        val upgraded = newCore(storage, shortened)
        upgraded.initialize()
        val view = upgraded.sessionSnapshot(id)!!
        assertEquals(5, view.total)
        assertEquals("A-005", view.question.sourceId)
        assertEquals(setOf("B"), view.session.answers["1001/A-001"]!!.choices)
        // 迁移结果已落盘
        val reloaded = newCore(storage, shortened)
        reloaded.initialize()
        assertEquals(5, reloaded.current().session(id)!!.questionIds.size)

        val emptySource = QuizMemorySource(QuizFixtures.manifest(), emptyMap())
        val broken = newCore(storage, emptySource)
        broken.initialize()
        assertNull(broken.sessionSnapshot(id))
    }

    @Test
    fun rejectedWritesLeaveStateUnchanged() = runTest {
        val storage = QuizMemoryStorage()
        val core = newCore(storage)
        core.initialize()
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)!!
        storage.rejectWrites = true
        assertFalse(core.choose(id, "B"))
        assertFalse(core.jump(id, 3))
        assertNull(core.startSession(QuizFixtures.COURSE_A, QuizMode.Random))
        assertTrue(core.current().session(id)!!.answers.isEmpty())
        assertEquals(0, core.current().session(id)!!.position)
        storage.rejectWrites = false
        assertTrue(core.choose(id, "B"))
        assertEquals(setOf("B"), core.current().session(id)!!.answers["1001/A-001"]!!.choices)
    }

    @Test
    fun stateCodecRoundTripAndTolerantDecode() = runTest {
        val storage = QuizMemoryStorage()
        val core = newCore(storage)
        core.initialize()
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)!!
        assertTrue(core.choose(id, "B"))
        assertTrue(core.confirm(id))
        assertTrue(core.toggleFavorite("1001/A-005"))
        assertTrue(core.saveFilters(QuizFixtures.COURSE_A, setOf(QuizType.Single, QuizType.Judgment)))
        val encoded = QuizStateCodec.encode(core.current())
        assertEquals(core.current(), QuizStateCodec.decode(encoded))
        assertEquals(QuizState(), QuizStateCodec.decode("not json"))
        assertEquals(QuizState(), QuizStateCodec.decode(null))
        val partial = QuizStateCodec.decode("""{"v":1,"sessions":[{"id":"bad"}],"wrong":{"x":-1,"y":3}}""")
        assertTrue(partial.sessions.isEmpty())
        assertEquals(mapOf("y" to 3), partial.wrong)
    }
}
