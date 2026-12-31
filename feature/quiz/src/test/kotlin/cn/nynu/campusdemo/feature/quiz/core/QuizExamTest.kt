package cn.nynu.campusdemo.feature.quiz.core

import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuizExamTest {
    private var clockValue = 5_000L

    private fun newCore(storage: QuizStorage, source: QuizQuestionSource = QuizFixtures.source()): QuizStudyCore =
        QuizStudyCore(source, storage, Random(3), { clockValue++ }, { "exam-${clockValue++}" })

    @Test
    fun examCountValidationRejectsZeroOverflowAndMissing() = runTest {
        val core = newCore(QuizMemoryStorage())
        core.initialize()
        assertTrue(core.saveFilters(QuizFixtures.COURSE_A, setOf(QuizType.Single)))
        assertNull(core.startSession(QuizFixtures.COURSE_A, QuizMode.Exam, 0))
        assertNull(core.startSession(QuizFixtures.COURSE_A, QuizMode.Exam, -1))
        assertNull(core.startSession(QuizFixtures.COURSE_A, QuizMode.Exam, 3))
        assertNull(core.startSession(QuizFixtures.COURSE_A, QuizMode.Exam, null))
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Exam, 2)
        assertNotNull(id)
        val session = core.current().session(id!!)!!
        assertEquals(2, session.questionIds.size)
        assertEquals(2, session.questionIds.toSet().size)
        assertTrue(session.questionIds.all { it.startsWith("1001/") })
        // 考试不进入自动续做的练习列表
        assertNull(core.latestResumable(QuizFixtures.COURSE_A))
    }

    @Test
    fun examHidesAnswersBeforeSubmitAndKeepsChangesAcrossRestart() = runTest {
        val storage = QuizMemoryStorage()
        val core = newCore(storage)
        core.initialize()
        assertTrue(core.saveFilters(QuizFixtures.COURSE_A, setOf(QuizType.Single)))
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Exam, 2)!!
        var view = core.sessionSnapshot(id)!!
        assertNull(view.feedback)
        // 交卷前可改答案、跳题
        assertTrue(core.choose(id, "A"))
        assertTrue(core.choose(id, "B"))
        assertTrue(core.jump(id, 1))
        assertTrue(core.choose(id, "C"))
        view = core.sessionSnapshot(id)!!
        assertNull(view.feedback)
        assertEquals(1, view.session.position)
        assertTrue(view.answeredPositions.containsAll(setOf(0, 1)))
        // 重启恢复：顺序、位置、输入、已答集合都保留
        val restarted = newCore(storage)
        restarted.initialize()
        val restored = restarted.sessionSnapshot(id)!!
        assertEquals(view.session.questionIds, restored.session.questionIds)
        assertEquals(1, restored.session.position)
        assertEquals(setOf("B"), restored.session.answers[restored.session.questionIds[0]]?.choices)
        assertNull(restored.feedback)
        assertEquals(setOf("C"), restored.session.answers[restored.session.questionIds[1]]?.choices)
        // 交卷前改答案仍允许，且不产生成绩
        assertTrue(restarted.choose(id, "D"))
        assertTrue(restarted.current().results.isEmpty())
        assertNull(restarted.examRecord(id))
        assertFalse(restarted.confirm(id))
    }

    @Test
    fun examSubmitScoresTwoQuestionsAndIsIdempotent() = runTest {
        val storage = QuizMemoryStorage()
        val core = newCore(storage)
        core.initialize()
        assertTrue(core.saveFilters(QuizFixtures.COURSE_A, setOf(QuizType.Single)))
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Exam, 2)!!
        val order = core.current().session(id)!!.questionIds
        // A-001 正确答案 B；A-005 正确答案 D。第一题答对，第二题答错。
        assertTrue(core.jump(id, order.indexOf("1001/A-001")))
        assertTrue(core.choose(id, "B"))
        assertTrue(core.jump(id, order.indexOf("1001/A-005")))
        assertTrue(core.choose(id, "A"))

        val outcome = core.submitExam(id)!!
        assertFalse(outcome.alreadySubmitted)
        assertEquals(2, outcome.summary.total)
        assertEquals(1, outcome.summary.correct)
        assertEquals(1, outcome.summary.wrong)
        assertEquals(0, outcome.summary.unanswered)
        assertEquals(50, outcome.summary.score)
        assertEquals(listOf("A-005"), outcome.wrongItems.map { it.question.sourceId })
        assertEquals(1, core.current().wrong["1001/A-005"])
        assertNull(core.current().wrong["1001/A-001"])
        assertEquals(setOf("1001/A-001", "1001/A-005"), core.current().completed)

        // 重复交卷：返回同一成绩，不重复记错、不重复写库
        val payloadBefore = storage.payload
        val again = core.submitExam(id)!!
        assertTrue(again.alreadySubmitted)
        assertEquals(outcome.summary, again.summary)
        assertEquals(1, core.current().wrong["1001/A-005"])
        assertEquals(payloadBefore, storage.payload)
        assertNull(core.sessionSnapshot(id))
        assertNull(core.latestResumable(QuizFixtures.COURSE_A))

        // 重启后仍可读取同一成绩且不能再次作答
        val restarted = newCore(storage)
        restarted.initialize()
        val record = restarted.examRecord(id)!!
        assertEquals(50, record.score)
        assertEquals(listOf("A-005"), record.wrongQuestionIds.map { it.substringAfter('/') })
        assertFalse(restarted.choose(id, "B"))
        assertTrue(restarted.submitExam(id)!!.alreadySubmitted)
    }

    @Test
    fun examUnansweredScoresZeroAndStaysOutOfWrongBook() = runTest {
        val storage = QuizMemoryStorage()
        val core = newCore(storage)
        core.initialize()
        assertTrue(core.saveFilters(QuizFixtures.COURSE_A, setOf(QuizType.Single)))
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Exam, 2)!!
        val order = core.current().session(id)!!.questionIds
        assertTrue(core.jump(id, order.indexOf("1001/A-001")))
        assertTrue(core.choose(id, "B"))
        val outcome = core.submitExam(id)!!
        assertEquals(1, outcome.summary.correct)
        assertEquals(0, outcome.summary.wrong)
        assertEquals(1, outcome.summary.unanswered)
        assertEquals(50, outcome.summary.score)
        assertTrue(outcome.wrongItems.isEmpty())
        assertTrue(core.current().wrong.isEmpty())
        assertEquals(setOf("1001/A-001"), core.current().completed)
        val record = core.examRecord(id)!!
        assertEquals(1, record.unanswered)
    }

    @Test
    fun wrongCountAccumulatesAcrossExamsAndPractice() = runTest {
        val storage = QuizMemoryStorage()
        val core = newCore(storage)
        core.initialize()
        assertTrue(core.saveFilters(QuizFixtures.COURSE_A, setOf(QuizType.Single)))
        val examId = core.startSession(QuizFixtures.COURSE_A, QuizMode.Exam, 2)!!
        assertTrue(core.jump(examId, core.current().session(examId)!!.questionIds.indexOf("1001/A-005")))
        assertTrue(core.choose(examId, "A"))
        core.submitExam(examId)
        assertEquals(1, core.current().wrong["1001/A-005"])

        val practiceId = core.startSession(QuizFixtures.COURSE_A, QuizMode.Sequence)!!
        assertEquals(listOf("A-001", "A-005"),
            core.current().session(practiceId)!!.questionIds.map { it.substringAfter('/') })
        assertTrue(core.jump(practiceId, 1))
        assertTrue(core.choose(practiceId, "B"))
        assertTrue(core.confirm(practiceId))
        assertEquals(2, core.current().wrong["1001/A-005"])
        val item = core.wrongItems(QuizFixtures.COURSE_A).single()
        assertEquals("A-005", item.question.sourceId)
        assertEquals(2, item.wrongAttempts)
    }

    @Test
    fun failedSubmitWriteDoesNotMarkSessionSubmitted() = runTest {
        val storage = QuizMemoryStorage()
        val core = newCore(storage)
        core.initialize()
        assertTrue(core.saveFilters(QuizFixtures.COURSE_A, setOf(QuizType.Single)))
        val id = core.startSession(QuizFixtures.COURSE_A, QuizMode.Exam, 2)!!
        val order = core.current().session(id)!!.questionIds
        assertTrue(core.jump(id, order.indexOf("1001/A-001")))
        assertTrue(core.choose(id, "B"))
        storage.rejectWrites = true
        assertNull(core.submitExam(id))
        assertFalse(core.current().session(id)!!.submitted)
        assertTrue(core.current().results.isEmpty())
        assertTrue(core.current().wrong.isEmpty())
        storage.rejectWrites = false
        assertEquals(50, core.submitExam(id)!!.summary.score)
    }

    @Test
    fun searchStaysWithinSelectedCourse() = runTest {
        val core = newCore(QuizMemoryStorage())
        core.initialize()
        val a = core.search(QuizFixtures.COURSE_A, "中国特色社会主义")
        assertTrue(a.total >= 3)
        assertTrue(a.hits.all { it.question.courseId == QuizFixtures.COURSE_A })
        val b = core.search(QuizFixtures.COURSE_B, "中国特色社会主义")
        assertEquals(setOf("B-001", "B-002"), b.hits.map { it.question.sourceId }.toSet())
        assertTrue(b.hits.all { it.question.courseId == QuizFixtures.COURSE_B })
        assertEquals(1, core.search(QuizFixtures.COURSE_B, "党的领导").total)
        assertEquals(0, core.search(QuizFixtures.COURSE_A, "党的领导").total)
    }
}
