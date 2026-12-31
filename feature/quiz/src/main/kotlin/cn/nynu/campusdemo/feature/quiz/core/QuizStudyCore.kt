package cn.nynu.campusdemo.feature.quiz.core

import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 只读题包来源（生产由 HTTP 分发或调试资产提供，测试用内存假实现）。 */
interface QuizQuestionSource {
    suspend fun manifest(): QuizManifest
    suspend fun loadCourse(courseId: String): List<QuizQuestion>

    /**
     * 按题包版本（目录里的 sha256）精确读取课程题包。返回值必须与请求的 courseId 与 packSha256 完全一致；
     * 不可用（下载失败、无缓存、版本不符等）返回 null 或抛出异常，**不得**用其它版本的旧缓存替代。
     * 返回 null 表示来源不支持版本化读取（兼容旧来源/测试假实现）。
     */
    suspend fun loadCourseVersion(courseId: String, packSha256: String): QuizCoursePack? = null

    /**
     * 当前版本下载失败时可用于离线展示/续做的本地旧版题包（按实际版本身份返回）。
     * 只由展示/练习回退路径调用；精确版本读取与考试判分不得使用。
     */
    suspend fun fallbackCourse(courseId: String): QuizCoursePack? = null
}

/** 状态持久化边界。按账号作用域由宿主实现；返回 false 表示拒绝写入（如正在退出登录）。 */
interface QuizStorage {
    suspend fun read(): String?
    suspend fun write(payload: String): Boolean
}

/** 便于测试的进程内存储；生产使用宿主提供的文件存储。 */
class QuizMemoryStorage(initial: String? = null) : QuizStorage {
    var payload: String? = initial
        private set
    var rejectWrites: Boolean = false

    override suspend fun read(): String? = payload
    override suspend fun write(payload: String): Boolean {
        if (rejectWrites) return false
        this.payload = payload
        return true
    }
}

/** 便于测试的内存题包来源。 */
class QuizMemorySource(
    private val manifest: QuizManifest,
    private val courses: Map<String, List<QuizQuestion>>,
) : QuizQuestionSource {
    override suspend fun manifest(): QuizManifest = manifest
    override suspend fun loadCourse(courseId: String): List<QuizQuestion> =
        courses[courseId] ?: throw QuizPackFormatException("unknown course $courseId")
}

/**
 * 思政刷题的会话/进度/错题/收藏核心。所有状态变更串行执行：先写入存储成功再发布到 [state]，
 * 因此交卷等组合写入是原子的，崩溃或写失败不会留下半更新状态。题包按 (课程, 题包版本) 懒加载并缓存；
 * 会话记录开题时的题包版本，版本更新后旧会话继续使用原题包。
 */
class QuizStudyCore(
    private val source: QuizQuestionSource,
    private val storage: QuizStorage,
    private val random: Random = Random.Default,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { java.util.UUID.randomUUID().toString() },
) {
    private val mutateMutex = Mutex()
    private val packMutex = Mutex()
    private val _state = MutableStateFlow<QuizState?>(null)
    private val packs = HashMap<String, QuizCourseData>() // key: courseId#packSha256
    private val indexes = HashMap<String, QuizSearchIndex>()
    @Volatile private var manifestCache: QuizManifest? = null

    val state: StateFlow<QuizState?> = _state.asStateFlow()

    val drawRandom: Random get() = random
    fun now(): Long = clock()
    fun newSessionId(): String = idGenerator()

    suspend fun initialize() {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { QuizStateCodec.decode(storage.read()) }.getOrDefault(QuizState())
        }
        _state.value = loaded
    }

    fun current(): QuizState = _state.value ?: QuizState()

    /**
     * 读取课程目录。[force] 为 true 时重新向来源确认（HTTP 来源会带 ETag 重验证，离线时回退本地目录）；
     * 刷新失败但已有内存目录时继续使用旧目录。
     */
    suspend fun manifest(force: Boolean = false): QuizManifest {
        if (!force) manifestCache?.let { return it }
        val loaded = try {
            withContext(Dispatchers.IO) { source.manifest() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            manifestCache?.let { return it }
            throw e
        }
        manifestCache = loaded
        return loaded
    }

    /** 目录里的课程条目（不触发题包下载）。 */
    suspend fun courseInfo(courseId: String): QuizCourseInfo? =
        manifest().courses.firstOrNull { it.id == courseId }

    /**
     * 当前目录版本的课程题包（必要时按需下载）。当前版本不可用但来源提供本地旧版时，返回该旧版用于
     * 离线展示/续做；旧版只按自身 (courseId, sha) 入库，绝不占用当前版本缓存槽位，因此同进程恢复网络后
     * 再次调用仍会重试下载当前版本。考试判分不走本方法的回退结果，见 [sessionPack]。
     */
    suspend fun course(courseId: String): QuizCourseData {
        val info = courseInfo(courseId) ?: throw QuizPackFormatException("unknown course $courseId")
        val sha = info.packSha256
        val key = packKey(courseId, sha)
        packs[key]?.takeIf { it.info.id == courseId && it.info.packSha256 == sha }?.let { return it }
        return packMutex.withLock {
            packs[key]?.takeIf { it.info.id == courseId && it.info.packSha256 == sha }?.let { return@withLock it }
            loadCurrent(courseId, info)
        }
    }

    /**
     * 按固定题包版本精确读取课程数据（进行中的会话使用）。仅返回与 (courseId, packSha256) 完全一致
     * 的题包（本地缓存或来源精确提供）；不可用时返回 null，不回退其它版本。
     */
    suspend fun courseVersion(courseId: String, packSha256: String): QuizCourseData? {
        if (packSha256.isBlank()) return null
        val key = packKey(courseId, packSha256)
        packs[key]?.let { cached ->
            if (cached.info.id == courseId && cached.info.packSha256 == packSha256) return cached
        }
        return packMutex.withLock {
            packs[key]?.let { cached ->
                if (cached.info.id == courseId && cached.info.packSha256 == packSha256) return@withLock cached
            }
            val pack = try {
                withContext(Dispatchers.IO) { source.loadCourseVersion(courseId, packSha256) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@withLock null
            } ?: return@withLock null
            if (pack.info.id != courseId || pack.info.packSha256 != packSha256) return@withLock null
            val data = try {
                packData(courseId, pack)
            } catch (_: QuizPackFormatException) {
                return@withLock null
            }
            packs[key] = data
            data
        }
    }

    /**
     * 在已缓存的题包中查找题目（当前版本优先，其次历史版本），用于旧会话题目仍可收藏/看详情。
     */
    suspend fun findQuestion(questionKey: String): QuizQuestion? {
        val courseId = questionKey.substringBefore('/')
        runCatching { course(courseId) }.getOrNull()?.byKey?.get(questionKey)?.let { return it }
        return packMutex.withLock {
            packs.values.firstOrNull { it.info.id == courseId && questionKey in it.byKey }?.byKey?.get(questionKey)
        }
    }

    private suspend fun loadCurrent(courseId: String, info: QuizCourseInfo): QuizCourseData {
        val sha = info.packSha256
        if (sha.isBlank()) {
            val loaded = withContext(Dispatchers.IO) { source.loadCourse(courseId) }
            val data = QuizCourseData(info, validateQuestions(courseId, loaded))
            packs[packKey(courseId, sha)] = data
            return data
        }
        var failure: Throwable? = null
        val exact = try {
            withContext(Dispatchers.IO) { source.loadCourseVersion(courseId, sha) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
            null
        }
        if (exact != null) {
            if (exact.info.id == courseId && exact.info.packSha256 == sha) {
                val data = packData(courseId, exact)
                packs[packKey(courseId, sha)] = data
                return data
            }
            failure = QuizPackFormatException("course $courseId pack identity mismatch")
        }
        // 当前版本不可用：允许来源按实际身份返回本地旧版（只用于离线展示/续做，绝不写入当前版本槽位）
        val fallback = try {
            withContext(Dispatchers.IO) { source.fallbackCourse(courseId) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (fallback != null && fallback.info.id == courseId && fallback.info.packSha256.isNotBlank()) {
            val data = runCatching { packData(courseId, fallback) }.getOrNull()
            if (data != null) {
                packs[packKey(courseId, data.info.packSha256)] = data
                return data
            }
        }
        throw failure ?: QuizPackFormatException("course $courseId pack $sha unavailable")
    }

    private fun packData(courseId: String, pack: QuizCoursePack): QuizCourseData {
        if (pack.info.id != courseId) {
            throw QuizPackFormatException("course pack mismatch: expected $courseId but was ${pack.info.id}")
        }
        val questions = validateQuestions(courseId, pack.questions)
        if (pack.info.total > 0 && questions.size != pack.info.total) {
            throw QuizPackFormatException("course $courseId pack has ${questions.size} questions, catalog declares ${pack.info.total}")
        }
        return QuizCourseData(pack.info, questions)
    }

    private fun validateQuestions(courseId: String, loaded: List<QuizQuestion>): List<QuizQuestion> {
        if (loaded.isEmpty()) throw QuizPackFormatException("course $courseId has no questions")
        if (loaded.any { it.courseId != courseId }) throw QuizPackFormatException("course pack has foreign questions")
        return loaded
    }

    fun searchIndex(courseId: String, data: QuizCourseData): QuizSearchIndex {
        val key = packKey(courseId, data.info.packSha256)
        return indexes[key] ?: QuizSearchIndex(data.questions).also { indexes[key] = it }
    }

    suspend fun mutate(transform: (QuizState) -> QuizState): Boolean {
        val (ok, _) = mutateReturning { state -> transform(state) to Unit }
        return ok
    }

    /** 在串行区内计算新状态与返回值；只有新状态与旧状态不同且写入成功时才发布。 */
    suspend fun <T> mutateReturning(block: (QuizState) -> Pair<QuizState, T>): Pair<Boolean, T> =
        mutateMutex.withLock {
            val current = current()
            val (next, result) = block(current)
            if (next == current) return@withLock true to result
            val written = runCatching {
                withContext(Dispatchers.IO) { storage.write(QuizStateCodec.encode(next)) }
            }.getOrDefault(false)
            if (written) _state.value = next
            written to result
        }

    suspend fun updateSession(sessionId: String, transform: (QuizSessionState) -> QuizSessionState): Boolean =
        mutate { state ->
            val session = state.session(sessionId) ?: return@mutate state
            state.replaceSession(transform(session))
        }

    private fun packKey(courseId: String, packSha256: String): String = "$courseId#$packSha256"
}
