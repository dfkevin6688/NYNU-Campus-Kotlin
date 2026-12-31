package cn.nynu.campusdemo.feature.quiz

import cn.nynu.campusdemo.feature.quiz.core.QuizBankCodec
import cn.nynu.campusdemo.feature.quiz.core.QuizPackFormatException
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** HTTP 数据源契约：gzip/ETag/304、固定版本、SHA-256 校验、原子缓存、离线与升级/回滚。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuizHttpSourceTest {
    private lateinit var server: MockQuizServer
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        server = MockQuizServer()
        cacheDir = Files.createTempDirectory("quiz-http-cache").toFile()
    }

    @After
    fun tearDown() {
        runCatching { server.close() }
        cacheDir.deleteRecursively()
    }

    private fun source() = QuizHttpSource(server.origin, File(cacheDir, "packs-cache"))

    private fun packsV1(): List<MockPack> = MockQuizData.defaultPacks("·一")

    @Test
    fun catalogUsesGzipEtagAnd304ThenServesFromDiskAndMemory() = runBlocking {
        val packs = packsV1()
        server.publish("release-v1", packs)
        val s = source()

        val first = s.manifest()
        assertEquals("release-v1", first.version)
        assertEquals(listOf("1001", "1002"), first.courses.map { it.id })
        assertEquals(packs[0].sha, first.courses[0].packSha256)
        assertEquals(packs[0].body.size.toLong(), first.courses[0].bytes)
        assertEquals(4, first.courses[0].total)
        assertEquals(1, server.requests.size)
        val catalogRequest = server.requests.single()
        assertEquals("/v1/quiz/catalog", catalogRequest.path)
        assertEquals("gzip", catalogRequest.headers["accept-encoding"])
        assertNull(catalogRequest.headers["if-none-match"])
        // 只请求目录，不下载任何课题包
        assertTrue(server.requests.none { it.path.startsWith("/v1/quiz/books/") })

        // 第二次带 If-None-Match 重验证，服务端返回 304
        val second = s.manifest()
        assertEquals(first, second)
        assertEquals(2, server.requests.size)
        val etag = "\"${sha256Hex(server.manifestBody("release-v1"))}-gzip\""
        assertEquals(etag, server.requests[1].headers["if-none-match"])

        // 新实例（模拟重进应用）从磁盘读目录、ETag 继续 304
        val restarted = source()
        val third = restarted.manifest()
        assertEquals("release-v1", third.version)
        assertEquals(etag, server.requests[2].headers["if-none-match"])
        assertEquals(3, server.requests.size)
    }

    @Test
    fun bookDownloadPinsReleaseVersionValidatesAndCaches() = runBlocking {
        val packs = packsV1()
        server.publish("release-v1", packs)
        val s = source()
        s.manifest()

        val pack = s.loadCourseVersion("1001", packs[0].sha)
        assertNotNull(pack)
        assertEquals(packs[0].sha, pack!!.info.packSha256)
        assertEquals(4, pack.questions.size)
        assertEquals("B", pack.questions.first().rawAnswer)
        // 只请求所选课程，且固定 ?version=
        val bookRequests = server.requests.filter { it.path.startsWith("/v1/quiz/books/") }
        assertEquals(1, bookRequests.size)
        assertEquals("/v1/quiz/books/1001", bookRequests.single().path)
        assertEquals("version=release-v1", bookRequests.single().query)
        assertTrue(server.requests.none { it.path == "/v1/quiz/books/1002" })
        assertTrue(File(cacheDir, "packs-cache/packs/1001/${packs[0].sha}.json").isFile)

        // 已有同 sha256 缓存：再次读取不发请求
        val before = server.requests.size
        val again = s.loadCourseVersion("1001", packs[0].sha)!!
        assertEquals(4, again.questions.size)
        assertEquals(before, server.requests.size)

        // 未知课程/非法参数返回 null
        assertNull(s.loadCourseVersion("9999", "a".repeat(64)))
        assertNull(s.loadCourseVersion("../1001", packs[0].sha))
        assertNull(s.loadCourseVersion("1001", "not-a-sha"))
    }

    @Test
    fun cachedCatalogAndPacksWorkOfflineAfterRestart() = runBlocking {
        val packs = packsV1()
        server.publish("release-v1", packs)
        val online = source()
        online.manifest()
        online.loadCourseVersion("1001", packs[0].sha)
        server.close()

        val offline = source()
        val manifest = offline.manifest()
        assertEquals("release-v1", manifest.version)
        val cached = offline.loadCourseVersion("1001", packs[0].sha)
        assertNotNull(cached)
        assertEquals(4, cached!!.questions.size)
        // 未下载过的课程离线不可用，也不能回退成其它课程的数据
        try {
            offline.loadCourseVersion("1002", packs[1].sha)
            fail("uncached course must fail offline")
        } catch (e: QuizFetchException) {
            assertTrue(e.failure == QuizFetchFailure.BookUnavailable || e.failure == QuizFetchFailure.CatalogUnavailable)
        }
        assertNull(offline.loadCourseVersion("1002", "f".repeat(64)))
        // 通过核心接口 loadCourse 读取已缓存课程也可用
        assertEquals(4, offline.loadCourse("1001").size)
    }

    @Test
    fun tamperedOrMalformedBookIsRejectedAndOldCacheKept() = runBlocking {
        val v1 = packsV1()
        server.publish("release-v1", v1)
        val s = source()
        s.manifest()
        s.loadCourseVersion("1001", v1[0].sha)

        // 发布 v2：1001 题包变化
        val changed = MockQuizData.pack(
            "1001", "思想道德与法治", "思修", 1,
            listOf(MockQuizData.single("A-001", "新版题干", "C")),
        )
        val v2Packs = listOf(changed, v1[1])
        server.publish("release-v2", v2Packs)
        s.manifest()

        // 篡改下载内容（旧字节冒充新版本）：精确版本读取必须拒绝且不落盘，绝不返回其它摘要旧缓存；
        // 离线展示回退走 fallbackCourse，返回旧缓存本身（按实际 sha），旧缓存保持可读。
        server.onBook = { _, _ -> MockQuizServer.Response(200, v1[0].body.copyOf()) }
        try {
            s.loadCourseVersion("1001", changed.sha)
            fail("exact version lookup must reject mismatched download")
        } catch (e: QuizFetchException) {
            assertEquals(QuizFetchFailure.InvalidContent, e.failure)
        }
        assertFalse(File(cacheDir, "packs-cache/packs/1001/${changed.sha}.json").exists())
        val fallback = s.fallbackCourse("1001")
        assertNotNull(fallback)
        assertEquals(v1[0].sha, fallback!!.info.packSha256)
        assertEquals(v1[0].sha, s.loadCourseVersion("1001", v1[0].sha)!!.info.packSha256)

        // 无旧缓存的课程下载被篡改内容：精确读取拒绝（InvalidContent），不写缓存，也没有可回退的旧版
        try {
            s.loadCourseVersion("1002", v1[1].sha)
            fail("tampered download without old cache must be rejected")
        } catch (e: QuizFetchException) {
            assertEquals(QuizFetchFailure.InvalidContent, e.failure)
        }
        assertNull(s.fallbackCourse("1002"))
        assertFalse(File(cacheDir, "packs-cache/packs/1002/${v1[1].sha}.json").exists())

        // 即使摘要与目录一致，题包格式非法（未知题型）同样拒绝，不写缓存
        val badBody = """{"schemaVersion":1,"courseId":"1003","questions":[{"id":"X-1","type":"essay","stem":"x","answer":"A"}]}"""
            .toByteArray(Charsets.UTF_8)
        val bad = MockPack("1003", "坏题包课程", "坏题包", 3, badBody)
        server.onBook = null
        server.publish("release-v3", listOf(changed, v1[1], bad))
        s.manifest()
        try {
            s.loadCourseVersion("1003", bad.sha)
            fail("malformed pack must be rejected")
        } catch (e: QuizFetchException) {
            assertEquals(QuizFetchFailure.InvalidContent, e.failure)
        }
        assertFalse(File(cacheDir, "packs-cache/packs/1003/${bad.sha}.json").exists())
        assertEquals(v1[0].sha, s.loadCourseVersion("1001", v1[0].sha)!!.info.packSha256)
    }

    @Test
    fun upgradeDownloadsOnlyChangedCourseAndKeepsPinnedOldVersion() = runBlocking {
        val v1 = packsV1()
        server.publish("release-v1", v1)
        val s = source()
        s.manifest()
        s.loadCourseVersion("1001", v1[0].sha)
        s.loadCourseVersion("1002", v1[1].sha)

        // 升级：1001 变更，1002 题包字节不变（sha 相同）
        val changed1001 = MockQuizData.pack(
            "1001", "思想道德与法治", "思修", 1,
            listOf(MockQuizData.single("A-001", "新版单选题", "C"), MockQuizData.judgment("A-003", "新版判断题", "错")),
        )
        server.publish("release-v2", listOf(changed1001, v1[1]))
        val upgraded = s.manifest()
        assertEquals("release-v2", upgraded.version)
        assertEquals(changed1001.sha, upgraded.courses.first { it.id == "1001" }.packSha256)
        assertEquals(v1[1].sha, upgraded.courses.first { it.id == "1002" }.packSha256)

        server.requests.clear()
        // 1002 未变化：直接命中缓存，不发题包请求
        assertEquals(1, s.loadCourseVersion("1002", v1[1].sha)!!.questions.size)
        // 旧版 1001（进行中的会话固定版本）：仍读本地缓存，不下载
        assertEquals(4, s.loadCourseVersion("1001", v1[0].sha)!!.questions.size)
        assertTrue(server.requests.isEmpty())
        // 新版 1001：只下载这一门，固定新 release 版本
        val fresh = s.loadCourseVersion("1001", changed1001.sha)!!
        assertEquals(2, fresh.questions.size)
        assertEquals("新版单选题", fresh.questions.first().stem)
        assertEquals(1, server.requests.size)
        assertEquals("version=release-v2", server.requests.single().query)
        assertEquals("/v1/quiz/books/1001", server.requests.single().path)
        // 三个版本文件并存
        assertEquals(setOf(v1[0].sha, changed1001.sha), s.cachedCourseVersions("1001").toSet())
    }

    @Test
    fun rollbackToPreviousReleaseReusesCachedPackWithoutDownload() = runBlocking {
        val v1 = packsV1()
        server.publish("release-v1", v1)
        val s = source()
        s.manifest()
        s.loadCourseVersion("1001", v1[0].sha)
        val changed = MockQuizData.pack("1001", "思想道德与法治", "思修", 1, listOf(MockQuizData.single("A-001", "v2", "D")))
        server.publish("release-v2", listOf(changed, v1[1]))
        s.manifest()
        s.loadCourseVersion("1001", changed.sha)

        // 服务端回滚到 release-v1
        server.currentRelease = "release-v1"
        val rolledBack = s.manifest()
        assertEquals("release-v1", rolledBack.version)
        assertEquals(v1[0].sha, rolledBack.courses.first { it.id == "1001" }.packSha256)

        server.requests.clear()
        val pack = s.loadCourseVersion("1001", v1[0].sha)!!
        assertEquals(4, pack.questions.size)
        assertTrue("rollback to cached version must not download", server.requests.none { it.path.startsWith("/v1/quiz/books/") })
    }

    @Test
    fun releaseNotFoundRefreshesCatalogAndRetriesSameShaWithNewRelease() = runBlocking {
        val v1 = packsV1()
        server.publish("release-old", v1)
        val s = source()
        assertEquals("release-old", s.manifest().version)

        // 服务端切到 release-new（同一题包 sha），并清理了旧 release 目录
        server.publish("release-new", v1)
        server.releases.remove("release-old")

        server.requests.clear()
        val pack = s.loadCourseVersion("1001", v1[0].sha)
        assertNotNull(pack)
        assertEquals(4, pack!!.questions.size)
        val bookVersions = server.requests.filter { it.path.startsWith("/v1/quiz/books/") }.map { it.versionParam }
        assertEquals(listOf("release-old", "release-new"), bookVersions)
        // 目录重取一次后版本更新（requests 已在发起下载前清空）
        assertEquals(1, server.requests.count { it.path == "/v1/quiz/catalog" })
        assertEquals("release-new", s.manifest().version)
    }

    @Test
    fun releaseChangedToDifferentShaStopsWithReleaseNotFound() = runBlocking {
        val v1 = packsV1()
        server.publish("release-old", v1)
        val s = source()
        s.manifest()
        val other = MockQuizData.pack("1001", "思想道德与法治", "思修", 1, listOf(MockQuizData.single("A-001", "另一版", "A")))
        server.publish("release-new", listOf(other, v1[1]))
        server.releases.remove("release-old")
        try {
            s.loadCourseVersion("1001", v1[0].sha)
            fail("release changed to different sha must not silently return another version")
        } catch (e: QuizFetchException) {
            assertEquals(QuizFetchFailure.ReleaseNotFound, e.failure)
        }
        assertFalse(File(cacheDir, "packs-cache/packs/1001/${v1[0].sha}.json").exists())
    }

    @Test
    fun downloadFailureNeverSubstitutesOlderCacheForExactVersionAndRecoversInSameInstance() = runBlocking {
        val v1 = packsV1()
        server.publish("release-v1", v1)
        val s = source()
        s.manifest()
        s.loadCourseVersion("1001", v1[0].sha)

        val changed = MockQuizData.pack("1001", "思想道德与法治", "思修", 1, listOf(MockQuizData.single("A-001", "v2", "D")))
        server.publish("release-v2", listOf(changed, v2PackFor1002()))
        s.manifest()
        server.onBook = { _, _ -> server.failure(503, "quiz_book_unavailable") }

        // 精确请求 v2 摘要且下载 503：必须抛出 BookUnavailable，绝不能返回 v1 旧缓存冒充 v2
        try {
            s.loadCourseVersion("1001", changed.sha)
            fail("exact lookup must not return a pack with a different sha")
        } catch (e: QuizFetchException) {
            assertEquals(QuizFetchFailure.BookUnavailable, e.failure)
        }
        assertFalse(File(cacheDir, "packs-cache/packs/1001/${changed.sha}.json").exists())

        // 离线展示回退显式走 fallbackCourse：按实际身份返回 v1，且不影响精确读取
        val fallback = s.fallbackCourse("1001")
        assertNotNull(fallback)
        assertEquals(v1[0].sha, fallback!!.info.packSha256)
        assertEquals(4, fallback.questions.size)

        // 无任何旧缓存的课程精确读取仍抛 BookUnavailable，无半成品缓存，也没有回退
        try {
            s.loadCourseVersion("1002", v2PackFor1002().sha)
            fail("no cache and failed download must throw")
        } catch (e: QuizFetchException) {
            assertEquals(QuizFetchFailure.BookUnavailable, e.failure)
        }
        assertNull(s.fallbackCourse("1002"))
        assertFalse(File(cacheDir, "packs-cache/packs/1002/${v2PackFor1002().sha}.json").exists())
        assertTrue(File(cacheDir, "packs-cache/packs/1001/${v1[0].sha}.json").isFile)

        // 下载恢复后同一实例重试精确版本必须成功并落盘（降级结果不得被缓存成该版本）
        server.onBook = null
        val fresh = s.loadCourseVersion("1001", changed.sha)
        assertNotNull(fresh)
        assertEquals(changed.sha, fresh!!.info.packSha256)
        assertEquals(1, fresh.questions.size)
        assertTrue(File(cacheDir, "packs-cache/packs/1001/${changed.sha}.json").isFile)
        assertEquals(changed.sha, s.loadCourseVersion("1001", changed.sha)!!.info.packSha256)
    }

    private fun v2PackFor1002(): MockPack = MockQuizData.pack(
        "1002", "中国近现代史纲要", "近代史", 2, listOf(MockQuizData.single("B-001", "第二门课新版", "B")),
    )

    @Test
    fun catalogFailureFallsBackToCacheOrReportsUnavailable() = runBlocking {
        // 无缓存：503 → CatalogUnavailable
        server.onCatalog = { server.failure(503, "quiz_catalog_unavailable") }
        val cold = source()
        try {
            cold.manifest()
            fail("no cached catalog must throw")
        } catch (e: QuizFetchException) {
            assertEquals(QuizFetchFailure.CatalogUnavailable, e.failure)
        }

        // 先成功缓存一次
        server.onCatalog = null
        val packs = packsV1()
        server.publish("release-v1", packs)
        val warm = source()
        warm.manifest()
        val catalogFile = File(cacheDir, "packs-cache/catalog.json")
        val cachedBytes = catalogFile.readBytes()

        // 服务异常/目录损坏：回退本地目录且不覆盖缓存
        server.onCatalog = { server.failure(503, "quiz_catalog_unavailable") }
        val offlineFallback = source()
        assertEquals("release-v1", offlineFallback.manifest().version)
        server.onCatalog = { MockQuizServer.Response(200, "{broken".toByteArray(Charsets.UTF_8)) }
        assertEquals("release-v1", source().manifest().version)
        assertTrue(cachedBytes.contentEquals(catalogFile.readBytes()))
    }

    @Test
    fun loadCourseUnknownThrowsFormatException() = runBlocking {
        server.publish("release-v1", packsV1())
        val s = source()
        s.manifest()
        try {
            s.loadCourse("9999")
            fail("unknown course must throw")
        } catch (e: QuizPackFormatException) {
            assertTrue(e.message.orEmpty().isNotEmpty())
        }
        assertEquals(2, QuizBankCodec.parseManifest(String(server.manifestBody("release-v1"), Charsets.UTF_8)).courses.size)
    }
}
