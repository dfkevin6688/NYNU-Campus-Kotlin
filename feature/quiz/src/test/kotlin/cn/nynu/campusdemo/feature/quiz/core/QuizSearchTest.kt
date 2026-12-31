package cn.nynu.campusdemo.feature.quiz.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuizSearchTest {
    private val questions = listOf(
        QuizFixtures.single("Q-1", "中国特色社会主义进入新时代，新时代坚持和发展中国特色社会主义。"),
        QuizFixtures.single("Q-2", "中国特色社会主义最本质的特征是中国共产党领导。"),
        QuizFixtures.single("Q-3", "新时代的青年要担当民族复兴大任。"),
        QuizFixtures.fill("Q-4", "中国特色社会主义进入（ ）新时代阶段。"),
        QuizFixtures.single("Q-5", "人民是历史的创造者。"),
        QuizFixtures.single("Q-6", "（新时代中国特色社会主义思想）是行动指南。"),
    )
    private val index = QuizSearchIndex(questions)

    @Test
    fun chineseFragmentMatchesAndHighlightsOriginalOffsets() {
        val result = index.search("新时代")
        assertEquals(setOf("Q-1", "Q-3", "Q-4", "Q-6"), result.hits.map { it.question.sourceId }.toSet())
        assertEquals(4, result.total)
        val first = result.hits.first { it.question.sourceId == "Q-1" }
        val stem = first.question.stem
        assertTrue(first.ranges.isNotEmpty())
        for (range in first.ranges) {
            assertEquals("新时代", stem.substring(range.first, range.last + 1))
        }
        assertEquals(2, first.ranges.size)
    }

    @Test
    fun fullWidthAndPunctuationNormalizationMapsBackToOriginalStem() {
        val stem = "（新时代中国特色社会主义思想）是行动指南。"
        val result = index.search("新时代中国特色")
        val hit = result.hits.first { it.question.sourceId == "Q-6" }
        assertEquals("新时代中国特色", stem.substring(hit.ranges.first().first, hit.ranges.first().last + 1))
        val paren = index.search("（新时代").hits.first { it.question.sourceId == "Q-6" }
        assertEquals("新时代", stem.substring(paren.ranges.first().first, paren.ranges.first().last + 1))
    }

    @Test
    fun multipleKeywordsIntersectAndContiguousPhraseRanksFirst() {
        val result = index.search("新时代 中国特色社会主义")
        val ids = result.hits.map { it.question.sourceId }
        assertTrue(ids.isNotEmpty())
        assertEquals(listOf("Q-6", "Q-1", "Q-4"), ids)
        assertTrue(result.hits.first().leading)
        val separate = result.hits.first { it.question.sourceId == "Q-4" }
        assertEquals(false, separate.leading)
        assertEquals(2, separate.ranges.size)
        assertEquals(listOf("中国特色社会主义", "新时代"),
            separate.ranges.map { separate.question.stem.substring(it.first, it.last + 1) })
    }

    @Test
    fun wordsMustAllMatchAndMissingWordReturnsEmpty() {
        assertEquals(0, index.search("新时代 不存在的词").total)
        assertTrue(index.search("   ").isEmptyResult())
        assertTrue(index.search("").isEmptyResult())
    }

    @Test
    fun duplicateStemsRemainSeparateHits() {
        val dupes = QuizSearchIndex(listOf(
            QuizFixtures.single("X-1", "相同题干内容"),
            QuizFixtures.multiple("X-2", "相同题干内容"),
        ))
        val result = dupes.search("相同题干")
        assertEquals(2, result.total)
        assertEquals(setOf("X-1", "X-2"), result.hits.map { it.question.sourceId }.toSet())
    }

    @Test
    fun unicodeSpacesSeparateKeywords() {
        val result = index.search("新时代\u3000中国特色社会主义")
        assertEquals(setOf("Q-1", "Q-4", "Q-6"), result.hits.map { it.question.sourceId }.toSet())
    }

    @Test
    fun limitTruncatesHitsButKeepsTotal() {
        val result = index.search("中国特色社会主义", limit = 1)
        assertEquals(1, result.hits.size)
        assertEquals(4, result.total)
    }

    @Test
    fun optionTextMatchesEvenWhenIncorrectAndKeepsStemMatchesFirst() {
        val optionOnly = QuizFixtures.single("O-1", "请选择合适的表述").copy(
            options = listOf(QuizOption("A", "依法保障权利"), QuizOption("B", "紧急避险")),
        )
        val stemFirst = QuizFixtures.single("O-2", "关于紧急避险的说法，哪一项正确")
        val index = QuizSearchIndex(listOf(optionOnly, stemFirst))

        val matches = index.search("紧急避险").hits
        assertEquals(listOf("O-2", "O-1"), matches.map { it.question.sourceId })
        assertEquals(setOf("B"), matches.last().matchingOptionKeys)
        assertTrue(matches.last().ranges.isEmpty())

        val mixed = index.search("表述 依法保障").hits.single()
        assertEquals("O-1", mixed.question.sourceId)
        assertEquals(setOf("A"), mixed.matchingOptionKeys)
        val range = mixed.ranges.single()
        assertEquals("表述", mixed.question.stem.substring(range.first, range.last + 1))
        assertEquals(0, index.search("权利紧急").total)
    }

    private fun QuizSearchResult.isEmptyResult() = total == 0 && hits.isEmpty()
}
