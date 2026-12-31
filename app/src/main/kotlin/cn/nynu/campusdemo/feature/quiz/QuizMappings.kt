package cn.nynu.campusdemo.feature.quiz

import android.content.res.AssetManager
import androidx.compose.ui.graphics.Color
import cn.nynu.campusdemo.feature.quiz.core.QuizAnswer
import cn.nynu.campusdemo.feature.quiz.core.QuizBankCodec
import cn.nynu.campusdemo.feature.quiz.core.QuizCourseInfo
import cn.nynu.campusdemo.feature.quiz.core.QuizCoursePack
import cn.nynu.campusdemo.feature.quiz.core.QuizFeedbackData
import cn.nynu.campusdemo.feature.quiz.core.QuizGrader
import cn.nynu.campusdemo.feature.quiz.core.QuizManifest
import cn.nynu.campusdemo.feature.quiz.core.QuizMode as CoreMode
import cn.nynu.campusdemo.feature.quiz.core.QuizPackFormatException
import cn.nynu.campusdemo.feature.quiz.core.QuizQuestion
import cn.nynu.campusdemo.feature.quiz.core.QuizQuestionSource
import cn.nynu.campusdemo.feature.quiz.core.QuizReviewItem
import cn.nynu.campusdemo.feature.quiz.core.QuizSearchHit
import cn.nynu.campusdemo.feature.quiz.core.QuizSessionSnapshot
import cn.nynu.campusdemo.feature.quiz.core.QuizType as CoreType
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 生产题包来源：读取构建时注入的 assets/quiz-bank（真实题库不随公开源码分发）。 */
internal class QuizAssetSource(private val assets: AssetManager) : QuizQuestionSource {
    override suspend fun manifest(): QuizManifest = withContext(Dispatchers.IO) {
        QuizBankCodec.parseManifest(readText("$DIR/manifest.json"))
    }

    override suspend fun loadCourse(courseId: String): List<QuizQuestion> = withContext(Dispatchers.IO) {
        QuizBankCodec.parseCourse(readText("$DIR/$courseId.json"), courseId)
    }

    override suspend fun loadCourseVersion(courseId: String, packSha256: String): QuizCoursePack? =
        withContext(Dispatchers.IO) {
            val info = QuizBankCodec.parseManifest(readText("$DIR/manifest.json"))
                .courses.firstOrNull { it.id == courseId } ?: return@withContext null
            if (info.packSha256.isBlank() || !info.packSha256.equals(packSha256, ignoreCase = true)) {
                return@withContext null
            }
            val bytes = runCatching {
                assets.open("$DIR/$courseId.json").use { it.readBytes() }
            }.getOrNull() ?: return@withContext null
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            if (!digest.equals(info.packSha256, ignoreCase = true)) return@withContext null
            val questions = runCatching {
                QuizBankCodec.parseCourse(String(bytes, Charsets.UTF_8), courseId)
            }.getOrNull() ?: return@withContext null
            if (info.total > 0 && questions.size != info.total) return@withContext null
            QuizCoursePack(info, questions)
        }

    private fun readText(path: String): String {
        val text = runCatching { assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() } }.getOrNull()
            ?: throw QuizPackFormatException("quiz pack asset missing: $path")
        return text
    }

    companion object {
        const val DIR = "quiz-bank"
    }
}

private val QUIZ_TONES = listOf(0xFF35617E, 0xFF82573E, 0xFF50547F, 0xFF6C4760, 0xFF3E685F, 0xFF8A6136, 0xFF47617B)

internal fun coreQuizType(type: CoreType): QuizType = when (type) {
    CoreType.Single -> QuizType.Single
    CoreType.Multiple -> QuizType.Multiple
    CoreType.Judgment -> QuizType.Judgment
    CoreType.Fill -> QuizType.Fill
}

internal fun coreQuizMode(mode: CoreMode): QuizMode = when (mode) {
    CoreMode.Sequence -> QuizMode.Sequence
    CoreMode.Random -> QuizMode.Random
    CoreMode.Exam -> QuizMode.Exam
}

internal fun quizTone(order: Int): Color = Color(QUIZ_TONES[((order - 1).coerceAtLeast(0)) % QUIZ_TONES.size])

internal fun toCoreTypes(types: Set<QuizType>): Set<CoreType> =
    types.mapTo(java.util.EnumSet.noneOf(CoreType::class.java)) { type -> CoreType.entries.first { coreQuizType(it) == type } }

internal fun toUiTypes(types: Set<CoreType>): Set<QuizType> =
    types.mapTo(java.util.EnumSet.noneOf(QuizType::class.java)) { coreQuizType(it) }

internal fun QuizCourseInfo.toCourse(completed: Int, wrong: Int, favorites: Int, resumeLabel: String?): QuizCourse =
    QuizCourse(
        id = id,
        title = title,
        shortName = shortName,
        counts = QuizType.entries.associateWith { type -> counts.entries.firstOrNull { coreQuizType(it.key) == type }?.value ?: 0 },
        tone = quizTone(order),
        completed = completed,
        wrongCount = wrong,
        favoriteCount = favorites,
        resumeLabel = resumeLabel,
    )

internal fun QuizQuestion.toPrompt(): QuizPrompt = QuizPrompt(
    id = key,
    type = coreQuizType(type),
    chapter = chapter,
    stem = stem,
    options = options.map { QuizOption(it.key, it.text) },
    blankCount = if (type == CoreType.Fill) blankCount.coerceAtLeast(1) else 0,
)

internal fun QuizFeedbackData.toUi(): QuizFeedback = QuizFeedback(correct, answer, explanation)

internal fun QuizReviewItem.toListItem(): QuizListItem = QuizListItem(question.toPrompt(), emptyList(), wrongAttempts)

internal fun QuizSearchHit.toListItem(): QuizListItem = QuizListItem(
    prompt = question.toPrompt(),
    match = ranges,
    answerPreview = QuizGrader.answerText(question),
    matchedOptions = question.options.filter { it.key in matchingOptionKeys }
        .sortedByDescending { it.key in question.answerKeys }.map { QuizOption(it.key, it.text) },
)

internal fun QuizSessionSnapshot.toView(): QuizSessionView {
    val answer = session.answers[question.key] ?: QuizAnswer()
    return QuizSessionView(
        mode = coreQuizMode(session.mode),
        prompt = question.toPrompt(),
        position = session.position,
        total = total,
        answeredPositions = answeredPositions,
        choiceKeys = answer.choices,
        blanks = answer.blanks,
        favorite = favorite,
        canConfirmAnswer = canConfirm,
        feedback = feedback?.toUi()?.copy(correctKeys = question.answerKeys),
        pageAt = { at(it).toView() },
    )
}
