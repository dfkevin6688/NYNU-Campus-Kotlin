package cn.nynu.campusdemo.feature.quiz

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.zip.GZIPOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** 本地模拟题库分发服务（真实 HTTP：目录/单课题包、gzip、ETag/304、固定版本与故障注入）。 */
internal class MockQuizServer : AutoCloseable {
    data class Recorded(val method: String, val path: String, val query: String?, val headers: Map<String, String>) {
        val courseId: String? get() = if (path.startsWith("/v1/quiz/books/")) path.removePrefix("/v1/quiz/books/") else null
        val versionParam: String? get() = query?.split("&")?.firstOrNull { it.startsWith("version=") }?.substringAfter("=")
    }

    data class Response(val code: Int, val body: ByteArray = ByteArray(0), val allowGzip: Boolean = true, val etag: String? = null)

    @Volatile var onCatalog: ((Recorded) -> Response?)? = null
    @Volatile var onBook: ((String, Recorded) -> Response?)? = null
    val requests = CopyOnWriteArrayList<Recorded>()

    // 模拟服务端发布状态：release -> (courseId -> pack)
    @Volatile var currentRelease: String = "release-v1"
    val releases = HashMap<String, MutableMap<String, MockPack>>()
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    val origin: String get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.executor = Executors.newFixedThreadPool(4)
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    fun publish(release: String, packs: List<MockPack>, activate: Boolean = true) {
        synchronized(releases) {
            releases[release] = packs.associateBy { it.id }.toMutableMap()
            if (activate) currentRelease = release
        }
    }

    fun manifestBody(release: String): ByteArray {
        val packs = synchronized(releases) { releases[release]?.values?.sortedBy { it.order }.orEmpty() }
        val courses = JSONArray()
        packs.forEach { pack ->
            courses.put(JSONObject()
                .put("id", pack.id).put("title", pack.title).put("shortName", pack.shortName)
                .put("order", pack.order).put("counts", pack.counts())
                .put("questions", pack.questionCount).put("file", "${pack.id}.json")
                .put("sha256", pack.sha).put("bytes", pack.body.size.toLong()))
        }
        val total = packs.sumOf { it.questionCount }
        val byType = listOf("single", "multiple", "judgment", "fill").associateWith { type ->
            packs.sumOf { pack -> pack.counts().optInt(type, 0) }
        }
        val totals = JSONObject().put("total", total)
        byType.forEach { (key, value) -> totals.put(key, value) }
        return JSONObject()
            .put("schemaVersion", 1).put("version", release)
            .put("totals", totals).put("courses", courses)
            .toString().toByteArray(Charsets.UTF_8)
    }

    fun failure(code: Int, error: String): Response {
        val body = JSONObject().put("error", error).toString().toByteArray(Charsets.UTF_8)
        return Response(code, body, allowGzip = false)
    }

    private fun handle(exchange: HttpExchange) {
        val uri = exchange.requestURI
        val headers = exchange.requestHeaders.entries.associate { (key, value) -> key.lowercase() to value.joinToString(",") }
        val recorded = Recorded(exchange.requestMethod, uri.path, uri.rawQuery, headers)
        requests.add(recorded)
        val response = when {
            uri.path == "/v1/quiz/catalog" -> {
                onCatalog?.invoke(recorded) ?: run {
                    val body = manifestBody(currentRelease)
                    val etag = etagFor(body, acceptsGzip(recorded))
                    if (recorded.headers["if-none-match"] == etag) Response(304, etag = etag)
                    else Response(200, body, etag = etag)
                }
            }
            uri.path.startsWith("/v1/quiz/books/") -> {
                val courseId = recorded.courseId.orEmpty()
                onBook?.invoke(courseId, recorded) ?: run {
                    val release = recorded.versionParam ?: currentRelease
                    val packs = synchronized(releases) { releases[release] }
                    if (packs == null) {
                        failure(404, "quiz_release_not_found")
                    } else {
                        val pack = packs[courseId]
                        if (pack == null) failure(404, "quiz_course_not_found")
                        else {
                            val etag = etagFor(pack.body, acceptsGzip(recorded))
                            if (recorded.headers["if-none-match"] == etag) Response(304, etag = etag)
                            else Response(200, pack.body, etag = etag)
                        }
                    }
                }
            }
            else -> failure(404, "not_found")
        }
        write(exchange, response, recorded)
    }

    private fun write(exchange: HttpExchange, response: Response, recorded: Recorded) {
        val wantGzip = response.allowGzip && acceptsGzip(recorded) && response.body.isNotEmpty()
        val body = if (wantGzip) gzip(response.body) else response.body
        exchange.responseHeaders.apply {
            add("Content-Type", "application/json; charset=utf-8")
            add("Cache-Control", if (response.code == 200) "no-cache" else "no-store")
            add("Vary", "Accept-Encoding")
            if (wantGzip) add("Content-Encoding", "gzip")
            response.etag?.let { add("ETag", it) }
        }
        if (response.code == 304 || response.code == 204) {
            exchange.sendResponseHeaders(response.code, -1)
        } else {
            exchange.sendResponseHeaders(response.code, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        exchange.close()
    }

    private fun etagFor(body: ByteArray, gzipAccepted: Boolean): String =
        "\"${sha256Hex(body)}${if (gzipAccepted) "-gzip" else ""}\""

    override fun close() {
        server.stop(0)
    }
}

internal fun acceptsGzip(recorded: MockQuizServer.Recorded): Boolean =
    recorded.headers["accept-encoding"]?.split(",")?.any { it.trim().startsWith("gzip") } == true

internal fun gzip(bytes: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(bytes) }
    return out.toByteArray()
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** 一个可发布的合成课程题包。 */
internal data class MockPack(
    val id: String,
    val title: String,
    val shortName: String,
    val order: Int,
    val body: ByteArray,
) {
    val sha: String get() = sha256Hex(body)
    val questionCount: Int get() = JSONObject(String(body, Charsets.UTF_8)).getJSONArray("questions").length()
    fun counts(): JSONObject {
        val counts = JSONObject().put("single", 0).put("multiple", 0).put("judgment", 0).put("fill", 0)
        val questions = JSONObject(String(body, Charsets.UTF_8)).getJSONArray("questions")
        for (i in 0 until questions.length()) {
            val type = questions.getJSONObject(i).getString("type")
            counts.put(type, counts.optInt(type, 0) + 1)
        }
        return counts
    }
}

internal object MockQuizData {
    fun single(id: String, stem: String, answer: String = "A", options: List<Pair<String, String>> = listOf(
        "A" to "选项甲", "B" to "选项乙", "C" to "选项丙", "D" to "选项丁",
    )): JSONObject = JSONObject()
        .put("id", id).put("type", "single").put("chapter", "第一章").put("no", 1)
        .put("stem", stem).put("explanation", "").put("note", "")
        .put("options", JSONArray(options.map { JSONArray(listOf(it.first, it.second)) }))
        .put("answer", answer).put("blanks", JSONObject.NULL)

    fun multiple(id: String, stem: String, answer: String): JSONObject =
        single(id, stem, answer).put("type", "multiple")

    fun judgment(id: String, stem: String, answer: String): JSONObject = JSONObject()
        .put("id", id).put("type", "judgment").put("chapter", "第一章").put("no", 1)
        .put("stem", stem).put("explanation", "").put("note", "")
        .put("options", JSONArray(listOf(JSONArray(listOf("A", "正确")), JSONArray(listOf("B", "错误")))))
        .put("answer", answer).put("blanks", JSONObject.NULL)

    fun fill(id: String, stem: String, vararg accepted: String): JSONObject = JSONObject()
        .put("id", id).put("type", "fill").put("chapter", "第一章").put("no", 1)
        .put("stem", stem).put("explanation", "").put("note", "")
        .put("options", JSONObject.NULL).put("answer", accepted.joinToString(" / "))
        .put("blanks", JSONArray(listOf(JSONArray(accepted.toList()))))

    fun pack(
        id: String,
        title: String = "课程$id",
        shortName: String = id,
        order: Int = 1,
        questions: List<JSONObject>,
    ): MockPack {
        val body = JSONObject()
            .put("schemaVersion", 1).put("courseId", id).put("course", title)
            .put("questions", JSONArray(questions))
            .toString().toByteArray(Charsets.UTF_8)
        return MockPack(id, title, shortName, order, body)
    }

    /** 两门合成课程：1001 四题型各一，1002 单选一。 */
    fun defaultPacks(stemSuffix: String = ""): List<MockPack> = listOf(
        pack(
            "1001", "思想道德与法治", "思修", 1,
            listOf(
                single("A-001", "单选题干$stemSuffix", "B"),
                multiple("A-002", "多选题干$stemSuffix", "AB"),
                judgment("A-003", "判断题干$stemSuffix", "对"),
                fill("A-004", "填空题干（）$stemSuffix", "甲", "乙"),
            ),
        ),
        pack(
            "1002", "中国近现代史纲要", "近代史", 2,
            listOf(single("B-001", "第二门课单选题干$stemSuffix", "A")),
        ),
    )
}
