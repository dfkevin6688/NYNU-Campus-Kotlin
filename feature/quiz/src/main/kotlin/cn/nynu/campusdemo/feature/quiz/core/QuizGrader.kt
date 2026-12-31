package cn.nynu.campusdemo.feature.quiz.core

import java.text.Normalizer

/**
 * 判分与答案文本。当前合同：每题等权、百分制四舍五入；多选题必须与答案集合完全相等；
 * 判断题按「对/错」映射到 A/B；填空题逐空比较，接受全半角/大小写/空白归一化后的任一可接受表述。
 */
object QuizGrader {
    private val WHITESPACE = Regex("\\s+")

    fun normalizeFill(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().replace(WHITESPACE, "")

    fun isCorrect(question: QuizQuestion, answer: QuizAnswer?): Boolean {
        if (answer == null || !answer.filled) return false
        if (question.type != QuizType.Fill) return answer.choices == question.answerKeys
        if (question.blanks.isEmpty() || answer.blanks.size != question.blanks.size) return false
        return question.blanks.indices.all { index -> blankMatches(question.blanks[index], answer.blanks[index]) }
    }

    private fun blankMatches(accepted: List<String>, given: String): Boolean {
        val normalized = normalizeFill(given)
        if (normalized.isEmpty()) return false
        return accepted.any { normalizeFill(it) == normalized }
    }

    fun answerText(question: QuizQuestion): String =
        if (question.type == QuizType.Fill) question.blanks.joinToString("；") { it.joinToString(" / ") }
        else question.answerKeys.sorted().joinToString("、") { key ->
            val option = question.options.firstOrNull { it.key == key }
            if (option == null) key else "$key. ${option.text}"
        }

    fun score(correct: Int, total: Int): Int =
        if (total <= 0) 0 else Math.round(correct * 100.0 / total).toInt()
}
