package cn.nynu.campusdemo.feature.quiz

import cn.nynu.campusdemo.core.network.Http
import cn.nynu.campusdemo.feature.quiz.core.QuizBankCodec
import cn.nynu.campusdemo.feature.quiz.core.QuizCourseInfo
import cn.nynu.campusdemo.feature.quiz.core.QuizCoursePack
import cn.nynu.campusdemo.feature.quiz.core.QuizManifest
import cn.nynu.campusdemo.feature.quiz.core.QuizPackFormatException
import cn.nynu.campusdemo.feature.quiz.core.QuizQuestion
import cn.nynu.campusdemo.feature.quiz.core.QuizQuestionSource
import cn.nynu.campusdemo.feature.quiz.core.QuizType
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** HTTP 题包来源的失败类别，供宿主区分提示与重试策略。 */
internal enum class QuizFetchFailure {
    CatalogUnavailable,
    BookUnavailable,
    CourseNotFound,
    ReleaseNotFound,
    InvalidContent,
}

internal class QuizFetchException(
    val failure: QuizFetchFailure,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * 思政题库 HTTP 数据源（接口契约见 docs/思政刷题-题库分发与客户端接入.md）。
 *
 * - 目录：GET /v1/quiz/catalog，带 gzip 与 If-None-Match 重验证，200/304 后缓存到本地目录文件；
 *   网络或服务失败时回退本地目录（离线可用），本地也没有才抛 [QuizFetchException]。
 * - 课题包：仅对目录当前版本按需下载 GET /v1/quiz/books/{courseId}?version=<release>；
 *   校验 SHA-256 / 字节数 / 题量并完整解析成功后，临时文件原子替换 packs/<courseId>/<sha256>.json，
 *   元数据记录该版本目录条目；已有同 sha256 缓存直接读本地，不再下载。
 * - 历史版本（进行中的会话固定版本）只读本地缓存；旧题包不会被更新删除。
 * - [loadCourseVersion] 严格精确匹配 (courseId, sha256)，下载失败直接抛出，不用其它摘要缓存顶替；
 *   当前版本下载失败时的离线展示回退由 [fallbackCourse] 显式提供，核心层只按实际版本入库。
 */
internal class QuizHttpSource(
    baseUrl: String,
    private val root: File,
) : QuizQuestionSource {
    private val base = baseUrl.trimEnd('/')
    private val catalogFile = File(root, "catalog.json")
    private val catalogMetaFile = File(root, "catalog.meta.json")
    private val packsDir = File(root, "packs")

    private val mutex = Mutex()
    private var cachedManifest: QuizManifest? = null
    private var cachedEtag: String? = null
    private var diskLoaded = false

    override suspend fun manifest(): QuizManifest = withContext(Dispatchers.IO) {
        mutex.withLock { fetchCatalogLocked() }
    }

    override suspend fun loadCourse(courseId: String): List<QuizQuestion> {
        val sha = withContext(Dispatchers.IO) {
            mutex.withLock {
                loadDiskLocked()
                cachedManifest?.courses?.firstOrNull { it.id == courseId }?.packSha256
            }
        }
        if (sha.isNullOrBlank()) throw QuizPackFormatException("course pack unavailable: $courseId")
        val pack = loadCourseVersion(courseId, sha) ?: throw QuizPackFormatException("course pack unavailable: $courseId")
        return pack.questions
    }

    /**
     * 精确读取指定题包版本：只返回与 (courseId, packSha256) 完全一致且校验通过的题包。
     * 下载失败或无缓存时抛出 [QuizFetchException]，绝不返回其它摘要的旧缓存（离线展示回退走 [fallbackCourse]）。
     */
    override suspend fun loadCourseVersion(courseId: String, packSha256: String): QuizCoursePack? =
        withContext(Dispatchers.IO) {
            if (!COURSE_ID.matches(courseId) || !SHA256.matches(packSha256)) return@withContext null
            mutex.withLock {
                loadDiskLocked()
                readCachedPackLocked(courseId, packSha256)?.let { return@withLock it }
                val manifest = ensureManifestLocked()
                val entry = manifest.courses.firstOrNull { it.id == courseId } ?: return@withLock null
                if (entry.packSha256.isBlank() || entry.packSha256 != packSha256) return@withLock null
                try {
                    downloadPackLocked(courseId, entry, manifest.version)
                } catch (e: QuizFetchException) {
                    throw e
                } catch (e: IOException) {
                    throw QuizFetchException(QuizFetchFailure.BookUnavailable, "book download failed", e)
                }
            }
        }

    /** 当前版本下载失败时的离线展示/续做回退：返回本地最新一个校验通过的旧版题包（按实际身份）。 */
    override suspend fun fallbackCourse(courseId: String): QuizCoursePack? =
        withContext(Dispatchers.IO) {
            if (!COURSE_ID.matches(courseId)) return@withContext null
            mutex.withLock {
                loadDiskLocked()
                latestCachedPackLocked(courseId)
            }
        }

    /** 供测试/诊断：本地已缓存的课程版本摘要素列表（最新在前）。 */
    internal fun cachedCourseVersions(courseId: String): List<String> = runCatching {
        File(packsDir, courseId).listFiles { f -> f.isFile && f.name.endsWith(".meta.json") }
            ?.sortedByDescending { it.lastModified() }
            ?.mapNotNull { it.name.removeSuffix(".meta.json").takeIf(SHA256::matches) }
            .orEmpty()
    }.getOrDefault(emptyList())

    private fun loadDiskLocked() {
        if (diskLoaded) return
        diskLoaded = true
        runCatching {
            if (catalogFile.isFile && catalogFile.length() <= MAX_CATALOG_BYTES) {
                cachedManifest = QuizBankCodec.parseManifest(catalogFile.readBytes().toString(Charsets.UTF_8))
                cachedEtag = catalogMetaFile.takeIf { it.isFile }?.let { meta ->
                    JSONObject(meta.readText(Charsets.UTF_8)).optString("etag").takeIf(String::isNotBlank)
                }
            }
        }.onFailure {
            cachedManifest = null
            cachedEtag = null
        }
    }

    /** 目录必须在内存里（正常流程由核心先调 manifest()）；缺失时尝试拉取一次。 */
    private fun ensureManifestLocked(): QuizManifest = cachedManifest ?: fetchCatalogLocked()

    private fun fetchCatalogLocked(): QuizManifest {
        loadDiskLocked()
        val cached = cachedManifest
        val headers = linkedMapOf("Accept" to "application/json", "Accept-Encoding" to "gzip")
        cachedEtag?.takeIf(String::isNotBlank)?.let { headers["If-None-Match"] = it }
        val response = try {
            request("$base/v1/quiz/catalog", headers)
        } catch (e: IOException) {
            return cached ?: throw QuizFetchException(QuizFetchFailure.CatalogUnavailable, "catalog network error", e)
        }
        return when (response.code) {
            HTTP_NOT_MODIFIED -> cached
                ?: throw QuizFetchException(QuizFetchFailure.CatalogUnavailable, "catalog 304 without local cache")
            HTTP_OK -> {
                val parsed = try {
                    QuizBankCodec.parseManifest(String(response.body, Charsets.UTF_8))
                } catch (e: Exception) {
                    return cached ?: throw QuizFetchException(QuizFetchFailure.InvalidContent, "catalog is invalid", e)
                }
                runCatching {
                    writeAtomic(catalogFile, response.body)
                    val meta = JSONObject().put("etag", response.etag.orEmpty()).put("version", parsed.version)
                    writeAtomic(catalogMetaFile, meta.toString().toByteArray(Charsets.UTF_8))
                }
                cachedManifest = parsed
                cachedEtag = response.etag
                parsed
            }
            else -> cached ?: throw QuizFetchException(
                QuizFetchFailure.CatalogUnavailable, "catalog http ${response.code} ${errorCode(response.body)}",
            )
        }
    }

    /**
     * 下载目录当前版本的课题包。请求固定 `?version=<release>`；若返回 404 quiz_release_not_found
     * （期间发生了发布/回滚/清理），重新取一次目录，仅当同 sha256 仍在新版本中时用新 release 重试一次。
     */
    private fun downloadPackLocked(courseId: String, entry: QuizCourseInfo, release: String): QuizCoursePack {
        var entryNow = entry
        var releaseNow = release
        var attempt = 0
        while (true) {
            val url = "$base/v1/quiz/books/$courseId?version=${URLEncoder.encode(releaseNow, "UTF-8")}"
            val response = request(url, mapOf("Accept" to "application/json", "Accept-Encoding" to "gzip"))
            when (response.code) {
                HTTP_OK -> return acceptDownloadedPack(courseId, entryNow, releaseNow, response.body)
                HTTP_NOT_FOUND -> {
                    val code = errorCode(response.body)
                    if (code == "quiz_course_not_found") {
                        throw QuizFetchException(QuizFetchFailure.CourseNotFound, "course $courseId not found")
                    }
                    if (code == "quiz_release_not_found" && attempt == 0) {
                        attempt++
                        val refreshed = fetchCatalogLocked()
                        val next = refreshed.courses.firstOrNull { it.id == courseId }
                            ?: throw QuizFetchException(QuizFetchFailure.CourseNotFound, "course $courseId left catalog")
                        if (next.packSha256 != entryNow.packSha256) {
                            throw QuizFetchException(QuizFetchFailure.ReleaseNotFound, "catalog changed during download")
                        }
                        if (refreshed.version == releaseNow) {
                            throw QuizFetchException(QuizFetchFailure.ReleaseNotFound, "release $releaseNow not found")
                        }
                        entryNow = next
                        releaseNow = refreshed.version
                        continue
                    }
                    throw QuizFetchException(QuizFetchFailure.ReleaseNotFound, "release $releaseNow unavailable: $code")
                }
                else -> {
                    val code = errorCode(response.body)
                    val failure = if (code == "quiz_catalog_unavailable") QuizFetchFailure.CatalogUnavailable
                    else QuizFetchFailure.BookUnavailable
                    throw QuizFetchException(failure, "book http ${response.code} $code")
                }
            }
        }
    }

    private fun acceptDownloadedPack(
        courseId: String, entry: QuizCourseInfo, release: String, body: ByteArray,
    ): QuizCoursePack {
        if (entry.bytes > 0 && body.size.toLong() != entry.bytes) {
            throw QuizFetchException(QuizFetchFailure.InvalidContent, "book size mismatch")
        }
        if (!sha256Hex(body).equals(entry.packSha256, ignoreCase = true)) {
            throw QuizFetchException(QuizFetchFailure.InvalidContent, "book sha256 mismatch")
        }
        val questions = try {
            QuizBankCodec.parseCourse(String(body, Charsets.UTF_8), courseId)
        } catch (e: QuizPackFormatException) {
            throw QuizFetchException(QuizFetchFailure.InvalidContent, "book is invalid", e)
        }
        if (entry.total > 0 && questions.size != entry.total) {
            throw QuizFetchException(QuizFetchFailure.InvalidContent, "book question count mismatch")
        }
        // 完整校验并解析成功后才落盘（临时文件 + 原子替换），失败时旧缓存原样保留。
        val dir = File(packsDir, courseId)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw QuizFetchException(QuizFetchFailure.BookUnavailable, "cannot create pack cache dir")
        }
        writeAtomic(File(dir, "${entry.packSha256}.json"), body)
        writeAtomic(File(dir, "${entry.packSha256}.meta.json"), encodeMeta(entry, release))
        return QuizCoursePack(entry, questions)
    }

    private fun readCachedPackLocked(courseId: String, sha256: String): QuizCoursePack? {
        val dir = File(packsDir, courseId)
        val bodyFile = File(dir, "$sha256.json")
        val metaFile = File(dir, "$sha256.meta.json")
        if (!bodyFile.isFile || !metaFile.isFile || bodyFile.length() > MAX_PACK_BYTES) return null
        return runCatching {
            val body = bodyFile.readBytes()
            if (!sha256Hex(body).equals(sha256, ignoreCase = true)) return null
            val info = decodeMeta(metaFile.readBytes()) ?: return null
            if (info.id != courseId || info.packSha256 != sha256) return null
            val questions = QuizBankCodec.parseCourse(String(body, Charsets.UTF_8), courseId)
            if (info.total > 0 && questions.size != info.total) return null
            QuizCoursePack(info, questions)
        }.getOrNull()
    }

    private fun latestCachedPackLocked(courseId: String): QuizCoursePack? {
        val metas = File(packsDir, courseId)
            .listFiles { file -> file.isFile && file.name.endsWith(".meta.json") }
            ?.sortedByDescending { it.lastModified() }
            ?: return null
        for (meta in metas) {
            val sha = meta.name.removeSuffix(".meta.json")
            if (!SHA256.matches(sha)) continue
            readCachedPackLocked(courseId, sha)?.let { return it }
        }
        return null
    }

    private fun encodeMeta(info: QuizCourseInfo, release: String): ByteArray {
        val counts = JSONObject()
        QuizType.entries.forEach { type -> counts.put(QuizBankCodec.typeKey(type), info.counts[type] ?: 0) }
        return JSONObject()
            .put("schema", 1)
            .put("release", release)
            .put("id", info.id)
            .put("title", info.title)
            .put("shortName", info.shortName)
            .put("order", info.order)
            .put("counts", counts)
            .put("questions", info.total)
            .put("sha256", info.packSha256)
            .put("bytes", info.bytes)
            .toString().toByteArray(Charsets.UTF_8)
    }

    private fun decodeMeta(bytes: ByteArray): QuizCourseInfo? = runCatching {
        val raw = JSONObject(String(bytes, Charsets.UTF_8))
        val id = raw.optString("id")
        val sha = raw.optString("sha256").lowercase()
        if (!COURSE_ID.matches(id) || !SHA256.matches(sha)) return null
        val countsRaw = raw.optJSONObject("counts") ?: JSONObject()
        val counts = QuizType.entries.associateWith { type -> countsRaw.optInt(QuizBankCodec.typeKey(type), 0) }
        QuizCourseInfo(
            id = id,
            title = raw.optString("title").ifBlank { id },
            shortName = raw.optString("shortName").ifBlank { raw.optString("title") },
            order = raw.optInt("order", 0),
            counts = counts,
            packSha256 = sha,
            bytes = raw.optLong("bytes", 0L),
        )
    }.getOrNull()

    private class Response(val code: Int, val etag: String?, val body: ByteArray)

    private fun request(url: String, headers: Map<String, String>): Response {
        var connection: HttpURLConnection? = null
        try {
            connection = Http.openPlain("GET", url, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, headers)
            val code = connection.responseCode
            val etag = connection.getHeaderField("ETag")
            val encoding = connection.getHeaderField("Content-Encoding")
            if (code == HTTP_NOT_MODIFIED) return Response(code, etag, ByteArray(0))
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.use { readLimited(it, MAX_RESPONSE_BYTES) } ?: ByteArray(0)
            val body = if (encoding != null && encoding.equals("gzip", ignoreCase = true)) gunzip(raw) else raw
            return Response(code, etag, body)
        } finally {
            connection?.disconnect()
        }
    }

    private fun readLimited(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (out.size() + count > limit) throw IOException("response too large")
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun gunzip(raw: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(raw)).use { readLimited(it, MAX_RESPONSE_BYTES) }

    private fun errorCode(body: ByteArray): String =
        runCatching { JSONObject(String(body, Charsets.UTF_8)).optString("error") }.getOrDefault("")

    /** 先写同目录临时文件并 fsync，再原子替换目标文件；任何异常都不影响原文件。 */
    private fun writeAtomic(target: File, bytes: ByteArray) {
        val dir = target.parentFile ?: throw IOException("no parent dir for $target")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create $dir")
        val temp = File.createTempFile(".${target.name}.", ".tmp", dir)
        try {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: IOException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val CONNECT_TIMEOUT_MS = 8000
        const val READ_TIMEOUT_MS = 15000
        private const val HTTP_OK = 200
        private const val HTTP_NOT_MODIFIED = 304
        private const val HTTP_NOT_FOUND = 404
        private const val MAX_CATALOG_BYTES = 1L * 1024 * 1024
        private const val MAX_PACK_BYTES = 16L * 1024 * 1024
        private const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024
        private val COURSE_ID = Regex("[A-Za-z0-9_-]{1,64}")
        private val SHA256 = Regex("[0-9a-f]{64}")
    }
}
