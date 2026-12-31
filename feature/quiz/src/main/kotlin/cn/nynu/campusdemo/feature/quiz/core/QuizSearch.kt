package cn.nynu.campusdemo.feature.quiz.core

import java.text.Normalizer

data class QuizSearchHit(
    val question: QuizQuestion,
    val ranges: List<IntRange>,
    val leading: Boolean,
    val matchingOptionKeys: Set<String> = emptySet(),
)

data class QuizSearchResult(val total: Int, val hits: List<QuizSearchHit>)

/**
 * 单课程搜索索引：题干按 NFKC + 小写 + 只保留字母数字归一化，并保留每个归一化字符到原文
 * 题干的字符偏移，用于把命中区间映射回原题干（绝不直接把归一化偏移交给 UI 渲染）。
 * 空格分隔的关键词可以分布在题干和选项里。全部命中题干优先，其次是混合命中、仅选项命中。
 */
class QuizSearchIndex(questions: List<QuizQuestion>) {
    private class Entry(
        val question: QuizQuestion,
        val norm: String,
        val origin: IntArray,
        val optionTexts: Map<String, String>,
        val order: Int,
    )

    private class Ranked(val first: Int, val rank: Int, val order: Int, val hit: QuizSearchHit)

    private val entries: List<Entry> = questions.mapIndexed { index, question -> entry(question, index) }

    fun search(
        query: String,
        limit: Int = 200,
        types: Set<QuizType> = QuizType.entries.toSet(),
    ): QuizSearchResult {
        val tokens = tokenize(query)
        if (tokens.isEmpty() || limit <= 0) return QuizSearchResult(0, emptyList())
        val phrase = tokens.joinToString("")
        val ranked = ArrayList<Ranked>()
        for (entry in entries) {
            if (entry.question.type !in types) continue
            val ranges = ArrayList<IntRange>()
            val optionKeys = linkedSetOf<String>()
            var stemMatches = 0
            var matchedAll = true
            for (token in tokens) {
                val hits = occurrences(entry, token)
                if (hits.isNotEmpty()) stemMatches++
                val matchingOptions = entry.optionTexts.filterValues { token in it }.keys
                if (hits.isEmpty() && matchingOptions.isEmpty()) {
                    matchedAll = false
                    break
                }
                ranges.addAll(hits)
                optionKeys.addAll(matchingOptions)
            }
            if (!matchedAll) continue
            val merged = merge(ranges)
            val leading = tokens.size > 1 && entry.norm.contains(phrase)
            val rank = when {
                leading -> 0
                stemMatches == tokens.size -> 1
                stemMatches > 0 -> 2
                else -> 3
            }
            ranked += Ranked(merged.firstOrNull()?.first ?: Int.MAX_VALUE, rank, entry.order,
                QuizSearchHit(entry.question, merged, leading, optionKeys))
        }
        ranked.sortWith(compareBy<Ranked>({ it.rank }, { it.first }, { it.order }))
        return QuizSearchResult(ranked.size, ranked.take(limit).map(Ranked::hit))
    }

    private fun occurrences(entry: Entry, token: String): List<IntRange> {
        val result = ArrayList<IntRange>()
        var from = 0
        while (result.size < MAX_HITS_PER_TOKEN) {
            val start = entry.norm.indexOf(token, from)
            if (start < 0) break
            val end = start + token.length - 1
            result += entry.origin[start]..entry.origin[end]
            from = start + token.length.coerceAtLeast(1)
        }
        return result
    }

    private fun merge(ranges: List<IntRange>): List<IntRange> {
        val sorted = ranges.sortedWith(compareBy({ it.first }, { it.last }))
        val merged = ArrayList<IntRange>()
        for (range in sorted) {
            val last = merged.lastOrNull()
            if (last != null && range.first <= last.last + 1) {
                merged[merged.lastIndex] = last.first..maxOf(last.last, range.last)
            } else {
                merged += range
            }
        }
        return merged
    }

    private fun entry(question: QuizQuestion, order: Int): Entry {
        val text = StringBuilder()
        val origin = ArrayList<Int>()
        question.stem.forEachIndexed { index, char ->
            normalizeChar(char).forEach { normalized ->
                text.append(normalized)
                origin += index
            }
        }
        val options = question.options.associate { it.key to normalizeText(it.text) }
        return Entry(question, text.toString(), origin.toIntArray(), options, order)
    }

    private fun tokenize(query: String): List<String> {
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.isNotEmpty()) {
                normalizeText(current.toString()).takeIf(String::isNotEmpty)?.let(tokens::add)
                current.setLength(0)
            }
        }
        for (char in query) {
            if (char.isWhitespace() || char == '\u3000' || char == '\u00A0') flush() else current.append(char)
        }
        flush()
        return tokens.distinct()
    }

    companion object {
        private const val MAX_HITS_PER_TOKEN = 12

        fun normalizeText(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().filter(Char::isLetterOrDigit)

        private fun normalizeChar(char: Char): String =
            Normalizer.normalize(char.toString(), Normalizer.Form.NFKC).lowercase().filter(Char::isLetterOrDigit)
    }
}
