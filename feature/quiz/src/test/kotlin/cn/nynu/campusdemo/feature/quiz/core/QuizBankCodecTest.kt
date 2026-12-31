package cn.nynu.campusdemo.feature.quiz.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuizBankCodecTest {
    @Test
    fun parsesManifestCoursesInOrder() {
        val manifest = QuizBankCodec.parseManifest("""
            {"schemaVersion":1,"version":"v1","courses":[
              {"id":"1002","title":"近代史","shortName":"近代史","order":2,"counts":{"single":1,"judgment":1}},
              {"id":"1001","title":"思想道德与法治","shortName":"思修","order":1,
               "counts":{"single":2,"multiple":1,"judgment":1,"fill":2}}
            ]}
        """.trimIndent())
        assertEquals("v1", manifest.version)
        assertEquals(listOf("1001", "1002"), manifest.courses.map { it.id })
        assertEquals(2, manifest.courses[0].counts[QuizType.Single])
        assertEquals(6, manifest.courses[0].total)
        assertEquals(0, manifest.courses[1].counts[QuizType.Fill])
    }

    @Test
    fun parsesPackVersionAndBytesFromManifest() {
        val manifest = QuizBankCodec.parseManifest("""
            {"schemaVersion":1,"version":"2026.12.31-test","courses":[
              {"id":"1001","title":"思想道德与法治","shortName":"思修","order":1,
               "counts":{"single":2},"questions":2,
               "sha256":"ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789","bytes":596079},
              {"id":"1002","title":"旧格式无摘要","shortName":"旧","order":2,"counts":{"single":1}}
            ]}
        """.trimIndent())
        assertEquals("2026.12.31-test", manifest.version)
        assertEquals("abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789",
            manifest.courses[0].packSha256)
        assertEquals(596079L, manifest.courses[0].bytes)
        assertEquals("", manifest.courses[1].packSha256)
        assertEquals(0L, manifest.courses[1].bytes)
    }

    @Test
    fun parsesCoursePackWithAllQuestionTypes() {
        val questions = QuizBankCodec.parseCourse(QuizFixtures.packJson(), QuizFixtures.COURSE_A)
        assertEquals(5, questions.size)
        val single = questions[0]
        assertEquals("1001/A-001", single.key)
        assertEquals(setOf("B"), single.answerKeys)
        assertEquals(4, single.options.size)
        val singleLetterMultiple = questions[1]
        assertEquals(QuizType.Multiple, singleLetterMultiple.type)
        assertEquals(setOf("A"), singleLetterMultiple.answerKeys)
        val twoOptionSingle = questions[2]
        assertEquals(2, twoOptionSingle.options.size)
        val judgment = questions[3]
        assertEquals(setOf("B"), judgment.answerKeys)
        assertEquals("错", judgment.rawAnswer)
        val fill = questions[4]
        assertEquals(listOf(listOf("一国两制", "一个国家，两种制度")), fill.blanks)
        assertEquals("一国两制 / 一个国家，两种制度", fill.rawAnswer)
        assertEquals(1, fill.blankCount)
        assertNull(questions[0].blanks.firstOrNull())
    }

    @Test(expected = QuizPackFormatException::class)
    fun rejectsCourseMismatch() {
        QuizBankCodec.parseCourse(QuizFixtures.packJson("1001"), "9999")
    }

    @Test(expected = QuizPackFormatException::class)
    fun rejectsUnknownType() {
        QuizBankCodec.parseCourse("""{"schemaVersion":1,"courseId":"1","questions":[
            {"id":"X-1","type":"essay","stem":"x","answer":"A"}
        ]}""")
    }

    @Test(expected = QuizPackFormatException::class)
    fun rejectsAnswerKeyOutsideOptions() {
        QuizBankCodec.parseCourse("""{"schemaVersion":1,"courseId":"1","questions":[
            {"id":"X-1","type":"single","stem":"x","options":[["A","甲"],["B","乙"]],"answer":"C"}
        ]}""")
    }

    @Test(expected = QuizPackFormatException::class)
    fun rejectsDuplicateSourceId() {
        val one = """{"id":"X-1","type":"judgment","stem":"x","options":[["A","正确"],["B","错误"]],"answer":"对"}"""
        QuizBankCodec.parseCourse("""{"schemaVersion":1,"courseId":"1","questions":[$one,$one]}""")
    }

    @Test
    fun graderUsesSetEqualityForMultipleChoice() {
        val multi = QuizFixtures.multiple("M", "题干", "ABD")
        assertTrue(QuizGrader.isCorrect(multi, QuizAnswer(choices = setOf("D", "A", "B"))))
        assertFalse(QuizGrader.isCorrect(multi, QuizAnswer(choices = setOf("A", "B"))))
        assertFalse(QuizGrader.isCorrect(multi, QuizAnswer(choices = setOf("A", "B", "D", "C"))))
        val single = QuizFixtures.single("S", "题干", "C")
        assertTrue(QuizGrader.isCorrect(single, QuizAnswer(choices = setOf("C"))))
        assertFalse(QuizGrader.isCorrect(single, QuizAnswer(choices = setOf("A", "C"))))
        assertFalse(QuizGrader.isCorrect(single, QuizAnswer()))
    }

    @Test
    fun graderMapsJudgmentAndNormalizesFillAnswers() {
        val judgment = QuizFixtures.judgment("J", "题干", "错")
        assertTrue(QuizGrader.isCorrect(judgment, QuizAnswer(choices = setOf("B"))))
        assertFalse(QuizGrader.isCorrect(judgment, QuizAnswer(choices = setOf("A"))))

        val fill = QuizFixtures.fill("F", "（ ）是生命线", "公正", "公平正义")
        assertTrue(QuizGrader.isCorrect(fill, QuizAnswer(blanks = listOf(" 公平正义 "))))
        assertTrue(QuizGrader.isCorrect(fill, QuizAnswer(blanks = listOf("公正"))))
        assertTrue(QuizGrader.isCorrect(fill, QuizAnswer(blanks = listOf("公 平 正 义"))))
        assertFalse(QuizGrader.isCorrect(fill, QuizAnswer(blanks = listOf("公平"))))
        assertFalse(QuizGrader.isCorrect(fill, QuizAnswer(blanks = listOf("   "))))
        assertFalse(QuizGrader.isCorrect(fill, QuizAnswer()))

        val width = QuizFixtures.fill("W", "答案是 A1", "Ａ１")
        assertTrue(QuizGrader.isCorrect(width, QuizAnswer(blanks = listOf("a1"))))
    }

    @Test
    fun graderBuildsAnswerTextAndScore() {
        val single = QuizFixtures.single("S", "题干", "B")
        assertEquals("B. 选项乙", QuizGrader.answerText(single))
        val multi = QuizFixtures.multiple("M", "题干", "AB")
        assertEquals("A. 甲、B. 乙", QuizGrader.answerText(multi))
        val fill = QuizFixtures.fill("F", "题干", "公正", "公平正义")
        assertEquals("公正 / 公平正义", QuizGrader.answerText(fill))
        assertEquals(50, QuizGrader.score(1, 2))
        assertEquals(67, QuizGrader.score(2, 3))
        assertEquals(100, QuizGrader.score(3, 3))
        assertEquals(0, QuizGrader.score(0, 3))
        assertEquals(0, QuizGrader.score(0, 0))
        assertTrue(QuizGrader.normalizeFill("　Ａ b ") == "ab")
    }
}
