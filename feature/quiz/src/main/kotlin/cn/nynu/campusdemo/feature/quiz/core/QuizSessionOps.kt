package cn.nynu.campusdemo.feature.quiz.core

/** 课程级题型范围（只依赖目录条目，不触发题包下载）。 */
suspend fun QuizStudyCore.selectedTypes(courseId: String): Set<QuizType> {
    val info = courseInfo(courseId) ?: throw QuizPackFormatException("unknown course $courseId")
    return current().selectedTypes(info)
}

suspend fun QuizStudyCore.availableCount(courseId: String): Int {
    val data = course(courseId)
    val types = current().selectedTypes(data.info)
    return data.questions.count { it.type in types }
}

/** 保存课程题型设置；空集合或全部为 0 题题型时拒绝保存。 */
suspend fun QuizStudyCore.saveFilters(courseId: String, types: Set<QuizType>): Boolean {
    val info = courseInfo(courseId) ?: return false
    val valid = types.filterTo(java.util.EnumSet.noneOf(QuizType::class.java)) { (info.counts[it] ?: 0) > 0 }
    if (valid.isEmpty()) return false
    return mutate { state -> state.copy(filters = state.filters + (courseId to valid)) }
}

private fun filterKey(types: Set<QuizType>): String =
    types.sortedBy { it.ordinal }.joinToString("+", transform = QuizType::name)

/**
 * 会话作答/判分使用的题包：
 * - 记录固定题包版本的会话，先精确读取该版本（本地缓存，绝不接受其它版本）；
 * - 练习会话固定版本不可用时退回当前题包（或来源提供的本地旧版），随后按稳定 ID 迁移并把 pin
 *   更新为实际使用的题包版本（与对外说明一致）；
 * - 考试会话固定版本不可用时，仅当取到的题包版本仍等于该固定版本才可用，否则返回 null：
 *   禁止用新版本/旧版题包或答案给旧试卷作答或判分。
 */
suspend fun QuizStudyCore.sessionPack(session: QuizSessionState): QuizCourseData? {
    val pin = session.packSha256
    if (pin.isNotBlank()) {
        courseVersion(session.courseId, pin)?.let { exact ->
            if (exact.info.id == session.courseId && exact.info.packSha256 == pin) return exact
        }
        val current = runCatching { course(session.courseId) }.getOrNull() ?: return null
        if (session.mode == QuizMode.Exam) {
            return if (current.info.id == session.courseId && current.info.packSha256 == pin) current else null
        }
        return current
    }
    return runCatching { course(session.courseId) }.getOrNull()
}

/**
 * 新建或恢复会话。顺序练习按课程+模式+题型组合复用同一会话（续做）；随机与考试每次创建新会话，
 * 不覆盖其它已有会话。考试题量必须落在 1..当前题池数；非法输入返回 null。
 */
suspend fun QuizStudyCore.startSession(courseId: String, mode: QuizMode, count: Int? = null): String? {
    val data = course(courseId)
    val types = current().selectedTypes(data.info)
    val pool = data.questions.filter { it.type in types }
    if (pool.isEmpty()) return null
    if (mode == QuizMode.Sequence) {
        val id = "$courseId/Sequence/${filterKey(types)}"
        if (current().sessions.any { it.id == id && !it.submitted }) return id
        val session = QuizSessionState(id, courseId, mode, types, pool.map(QuizQuestion::key),
            createdAt = now(), packSha256 = data.info.packSha256)
        return if (mutate { it.copy(sessions = it.sessions + session) }) id else null
    }
    val ordered = pool.map(QuizQuestion::key).shuffled(drawRandom)
    val ids = when (mode) {
        QuizMode.Random -> ordered
        QuizMode.Exam -> {
            val size = count ?: return null
            if (size !in 1..ordered.size) return null
            ordered.take(size)
        }
        QuizMode.Sequence -> return null
    }
    val id = newSessionId()
    val session = QuizSessionState(id, courseId, mode, types, ids, createdAt = now(), packSha256 = data.info.packSha256)
    return if (mutate { it.copy(sessions = it.sessions + session) }) id else null
}

/** 最近创建的可续做练习会话（顺序/随机，未交卷且有题目）；只读持久化状态，不加载题包。考试不自动续做。 */
suspend fun QuizStudyCore.latestResumable(courseId: String): QuizSessionState? =
    current().sessions.lastOrNull { session ->
        session.courseId == courseId && session.mode != QuizMode.Exam && !session.submitted &&
            session.questionIds.isNotEmpty()
    }

/** 生成当前题目的会话视图；固定版本题包可用时完全按原题序恢复，仅版本不可用时按稳定 ID 迁移。 */
suspend fun QuizStudyCore.sessionSnapshot(sessionId: String): QuizSessionSnapshot? {
    val state0 = current()
    val original = state0.session(sessionId) ?: return null
    if (original.submitted) return null
    val data = sessionPack(original) ?: return null
    val valid = original.questionIds.filter { it in data.byKey }
    if (valid.isEmpty()) return null
    val targetPin = data.info.packSha256
    val needsPin = targetPin.isNotBlank() && original.packSha256 != targetPin
    val needsTrim = valid.size != original.questionIds.size
    val migrated = if (!needsPin && !needsTrim) original else {
        val validSet = valid.toSet()
        original.copy(
            questionIds = valid,
            position = original.position.coerceIn(valid.indices),
            answers = if (needsTrim) original.answers.filterKeys { it in validSet } else original.answers,
            checked = if (needsTrim) original.checked.filterTo(HashSet()) { it in validSet } else original.checked,
            packSha256 = if (targetPin.isNotBlank()) targetPin else original.packSha256,
        )
    }
    if (migrated != original) mutate { s -> s.replaceSession(migrated) }
    val answered = if (migrated.mode == QuizMode.Exam) {
        migrated.questionIds.indices.filterTo(HashSet()) { migrated.answers[migrated.questionIds[it]]?.filled == true }
    } else {
        migrated.questionIds.indices.filterTo(HashSet()) { migrated.questionIds[it] in migrated.checked }
    }
    return QuizSessionSnapshot(migrated, data, answered, current().favorites)
}

/**
 * 练习中的单选和判断在点选时一并判题、保存进度和错题。
 * 多选保留确认步骤，考试的所有选择都只更新输入。
 */
suspend fun QuizStudyCore.choose(
    sessionId: String,
    optionKey: String,
    expectedQuestionKey: String? = null,
): Boolean {
    val session0 = current().session(sessionId) ?: return false
    val questions = sessionPack(session0)?.byKey ?: return false
    val (saved, accepted) = mutateReturning { state ->
        val session = state.session(sessionId) ?: return@mutateReturning state to false
        val key = session.questionIds.getOrNull(session.position) ?: return@mutateReturning state to false
        if (session.submitted || (expectedQuestionKey != null && expectedQuestionKey != key)) {
            return@mutateReturning state to false
        }
        val question = questions[key] ?: return@mutateReturning state to false
        if (question.type == QuizType.Fill || question.options.none { it.key == optionKey }) {
            return@mutateReturning state to false
        }
        val practice = session.mode != QuizMode.Exam
        if (practice && key in session.checked) return@mutateReturning state to false
        val previous = session.answers[key] ?: QuizAnswer()
        val choices = if (question.type == QuizType.Multiple) {
            if (optionKey in previous.choices) previous.choices - optionKey else previous.choices + optionKey
        } else setOf(optionKey)
        val answer = previous.copy(choices = choices)
        val updated = session.copy(answers = session.answers + (key to answer))
        val next = if (practice && question.type != QuizType.Multiple) {
            state.recordPracticeAnswer(updated, key, QuizGrader.isCorrect(question, answer))
        } else state.replaceSession(updated)
        next to true
    }
    return saved && accepted
}

/** 填空题输入第 [index] 空；单空上限 [MAX_FILL_INPUT] 字符。 */
suspend fun QuizStudyCore.fillBlank(sessionId: String, index: Int, text: String): Boolean {
    val session = current().session(sessionId) ?: return false
    if (session.submitted || index < 0) return false
    val question = sessionPack(session)?.byKey?.get(session.questionIds.getOrNull(session.position) ?: return false)
        ?: return false
    if (question.type != QuizType.Fill || index >= question.blankCount) return false
    val key = question.key
    if (session.mode != QuizMode.Exam && key in session.checked) return false
    val previous = session.answers[key] ?: QuizAnswer()
    val blanks = List(question.blankCount) { slot ->
        if (slot == index) text.take(MAX_FILL_INPUT) else previous.blanks.getOrElse(slot) { "" }
    }
    val next = session.copy(answers = session.answers + (key to previous.copy(blanks = blanks)))
    return mutate { it.replaceSession(next) }
}

suspend fun QuizStudyCore.jump(sessionId: String, position: Int): Boolean {
    val session = current().session(sessionId) ?: return false
    if (session.submitted || position !in session.questionIds.indices) return false
    if (session.position == position) return true
    return updateSession(sessionId) { it.copy(position = position) }
}

/**
 * 练习提交当前题：写入已提交题、（不同题 ID 去重）进度与错题计数。重复调用或未作答时不产生写入。
 */
suspend fun QuizStudyCore.confirm(sessionId: String): Boolean {
    val session0 = current().session(sessionId) ?: return false
    val questions = sessionPack(session0)?.byKey ?: return false
    val (saved, accepted) = mutateReturning { state ->
        val session = state.session(sessionId) ?: return@mutateReturning state to false
        if (session.submitted || session.mode == QuizMode.Exam) return@mutateReturning state to false
        val key = session.questionIds.getOrNull(session.position) ?: return@mutateReturning state to false
        if (key in session.checked) return@mutateReturning state to true
        val question = questions[key] ?: return@mutateReturning state to false
        val answer = session.answers[key] ?: return@mutateReturning state to false
        if (!answer.filled) return@mutateReturning state to false
        state.recordPracticeAnswer(session, key, QuizGrader.isCorrect(question, answer)) to true
    }
    return saved && accepted
}

private fun QuizState.recordPracticeAnswer(session: QuizSessionState, key: String, correct: Boolean): QuizState {
    val next = replaceSession(session.copy(checked = session.checked + key)).copy(completed = completed + key)
    return if (correct) next else next.copy(wrong = wrong + (key to ((wrong[key] ?: 0) + 1)))
}

/** 结束练习会话：全部题目都已提交时移除会话，否则保留进度以便续做。 */
suspend fun QuizStudyCore.finishPractice(sessionId: String): Boolean {
    val session = current().session(sessionId) ?: return false
    if (session.submitted || session.mode == QuizMode.Exam) return false
    if (!session.questionIds.all { it in session.checked }) return true
    return mutate { state -> state.copy(sessions = state.sessions.filterNot { it.id == sessionId }) }
}

const val MAX_FILL_INPUT = 120
