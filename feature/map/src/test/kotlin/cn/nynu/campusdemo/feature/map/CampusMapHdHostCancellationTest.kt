package cn.nynu.campusdemo.feature.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val HOST_CHUNK = 37
private const val HOST_TIMEOUT_MS = 5_000L

private fun hostHex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
private fun hostSha256(bytes: ByteArray) = hostHex(MessageDigest.getInstance("SHA-256").digest(bytes))

private fun awaitIgnoringInterrupts(latch: CountDownLatch) {
    while (true) {
        try {
            latch.await()
            return
        } catch (_: InterruptedException) {
            // 模拟不可被中断的阻塞 IO：收到 shutdownNow 后仍等测试释放同步点再返回分片。
        }
    }
}

/**
 * 宿主级取消回归：使用合成 ZIP、临时目录、假传输与可控同步点阻塞第二片；
 * 分别触发暂停、退出登录、切号、基础版本变化与销毁，确认放行后不会发出第三片。
 * 另覆盖授权登记延迟返回、面板重开后的真实进度投影与安装记录持久化格式。
 */
class CampusMapHdHostCancellationTest {
    private fun hdZip(seed: Int = 0): ByteArray {
        val random = Random(1030L + seed)
        val a = ByteArray(600)
        val b = ByteArray(520)
        random.nextBytes(a)
        random.nextBytes(b)
        val manifest = JSONObject()
            .put("schema", 1).put("tileCount", 2).put("bytes", a.size + b.size)
            .put("zooms", JSONObject().put("20", JSONObject()
                .put("tiles", 2).put("xmin", 1).put("xmax", 1).put("ymin", 1).put("ymax", 2)
                .put("webpBytes", a.size + b.size).put("sha256", hostSha256(a + b))))
            .toString().toByteArray()
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            zos.putNextEntry(ZipEntry("oblique-hd/manifest.json")); zos.write(manifest); zos.closeEntry()
            zos.putNextEntry(ZipEntry("oblique-hd/20/1/1.webp")); zos.write(a); zos.closeEntry()
            zos.putNextEntry(ZipEntry("oblique-hd/20/1/2.webp")); zos.write(b); zos.closeEntry()
        }
        return bos.toByteArray()
    }

    private fun metaJson(bytes: Long, sha: String): String = JSONObject()
        .put("schema", 1).put("kind", "nynu-45deg-hd-pack").put("version", "hd-2")
        .put("baseVersion", "base-1").put("minAppVersionCode", 100)
        .put("file", "oblique-hd-hd-2.zip").put("bytes", bytes).put("sha256", sha)
        .put("minZoom", 20).put("maxZoom", 20).put("tileCount", 2)
        .put("builtAt", "2026-12-20T10:00:00Z").put("publishedAt", "2026-12-20T11:00:00Z")
        .put("downloadUrl", "/v1/campus-map/oblique-hd/hd-2/oblique-hd-hd-2.zip")
        .put("distribution", "restricted").toString()

    private class FakeTransport(
        val latest: HdHttpResponse,
        val payload: ByteArray,
    ) : HdDownloadTransport {
        val latestCalls = AtomicInteger(0)
        val rangeCalls = AtomicInteger(0)
        val offsets = CopyOnWriteArrayList<Long>()
        val secondEntered = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        @Volatile var blockSecond = true
        @Volatile var authChallengeOnCall: Int? = null

        override fun fetchLatest(ifNoneMatch: String?): HdHttpResponse {
            latestCalls.incrementAndGet()
            return latest
        }

        override fun fetchRange(version: String, file: String, offset: Long, ifRange: String?, totalBytes: Long): HdHttpResponse {
            val call = rangeCalls.incrementAndGet()
            offsets.add(offset)
            if (authChallengeOnCall == call) {
                return HdHttpResponse(401, "{\"error\":\"device_token_required\"}".toByteArray(), "\"meta-1\"")
            }
            if (blockSecond && call == 2) {
                secondEntered.countDown()
                awaitIgnoringInterrupts(releaseSecond)
            }
            if (offset >= payload.size) return HdHttpResponse(416)
            val end = minOf(payload.size.toLong(), offset + HOST_CHUNK).toInt()
            return HdHttpResponse(
                206, payload.copyOfRange(offset.toInt(), end), "\"v2\"",
                contentRangeStart = offset, contentRangeTotal = payload.size.toLong(),
            )
        }
    }

    private class FakeAuth : HdHostAuth {
        val events = CopyOnWriteArrayList<String>()
        val ensureEntered = CountDownLatch(1)
        val releaseEnsure = CountDownLatch(1)
        val ensureCalls = AtomicInteger(0)
        @Volatile var blockEnsure = false
        @Volatile var ensureResult = true

        override fun ensureRegistered(force: Boolean): Boolean {
            events.add("ensure:$force")
            ensureCalls.incrementAndGet()
            if (blockEnsure) {
                ensureEntered.countDown()
                awaitIgnoringInterrupts(releaseEnsure)
            }
            return ensureResult
        }

        override fun invalidate() { events.add("invalidate") }
        override fun reauthorize() { events.add("reauthorize") }
    }

    private inner class Fixture(
        blockSecond: Boolean = true,
        authChallengeOnCall: Int? = null,
    ) {
        val zip: ByteArray = hdZip()
        val meta: String = metaJson(zip.size.toLong(), hostSha256(zip))
        val dir: File = Files.createTempDirectory("hd-host").toFile()
        val installedFile: File = File(dir, "old-installed.zip")
        var installCalls = 0
        val sink = DirectoryHdDownloadSink(
            dir = dir,
            availableProvider = { 1024L * 1024 * 1024 },
            install = { tmp, _, _ ->
                installCalls++
                tmp.copyTo(installedFile, overwrite = true)
                HdImportResult(true, "ok")
            },
            remove = { !installedFile.exists() || installedFile.delete() },
        )
        val transport = FakeTransport(HdHttpResponse(200, meta.toByteArray(), "\"meta-1\""), zip).also {
            it.blockSecond = blockSecond
            it.authChallengeOnCall = authChallengeOnCall
        }
        val controller = HdDownloadController("base-1", 100, true, sink, transport)
        val auth = FakeAuth()
        val published = CopyOnWriteArrayList<HdDownloadState>()
        val runner = HdHostDownloadRunner(controller, auth) { published.add(controller.state) }

        init {
            installedFile.writeBytes("OLD-PACK".toByteArray())
            controller.seedInstalled("hd-1", "base-1")
        }

        fun signIn(owner: String = "owner-a") {
            runner.syncAccount(HdLocalLogin.SignedIn, owner)
            assertTrue("sign-in worker idle", runner.awaitIdle(HOST_TIMEOUT_MS))
            assertEquals(HdLocalLogin.SignedIn, runner.login)
        }

        fun startDownload() {
            controller.checkForUpdate()
            assertTrue(controller.state.updateAvailable)
            runner.launchPump { controller.startDownload() }
        }

        fun awaitSecondChunk() {
            assertTrue("second chunk entered", transport.secondEntered.await(HOST_TIMEOUT_MS, TimeUnit.MILLISECONDS))
            // 第二片请求已进入传输层并阻塞，第一片已落盘；此时尚未收到第二片响应。
            assertEquals(2, transport.rangeCalls.get())
            assertEquals(HOST_CHUNK.toLong(), sink.tempLength())
        }

        fun releaseAndDrain() {
            transport.releaseSecond.countDown()
            assertTrue("host worker idle", runner.awaitIdle(HOST_TIMEOUT_MS))
        }

        fun cleanup() {
            transport.releaseSecond.countDown()
            auth.releaseEnsure.countDown()
            runner.dispose()
            runner.awaitIdle(2_000L)
            dir.deleteRecursively()
        }
    }

    @Test fun runnerCompletesDownloadAndPublishesRealProgress() {
        val f = Fixture(blockSecond = false)
        try {
            f.signIn()
            f.startDownload()
            assertTrue("normal download idle", f.runner.awaitIdle(HOST_TIMEOUT_MS))
            assertEquals(HdDownloadPhase.IDLE, f.controller.state.phase)
            assertEquals("hd-2", f.controller.state.installedVersion)
            assertEquals("base-1", f.controller.state.installedBaseVersion)
            assertTrue(f.zip.contentEquals(f.installedFile.readBytes()))
            assertTrue(f.transport.rangeCalls.get() > 2)
            assertEquals(1, f.transport.latestCalls.get())
            assertEquals(0L, f.sink.tempLength())
            assertFalse(File(f.dir, "oblique-hd.download.json").exists())
            assertTrue(f.published.any { it.phase == HdDownloadPhase.DOWNLOADING && it.downloadedBytes in 1 until f.zip.size.toLong() })
            assertEquals(HdDownloadPhase.IDLE, f.published.last().phase)
        } finally { f.cleanup() }
    }

    @Test fun pauseDuringSecondChunkStopsBeforeThirdChunk() {
        val f = Fixture()
        try {
            f.signIn()
            f.startDownload()
            f.awaitSecondChunk()
            f.runner.pause()
            f.releaseAndDrain()
            assertEquals(2, f.transport.rangeCalls.get())
            assertEquals(listOf(0L, HOST_CHUNK.toLong()), f.transport.offsets.toList())
            assertEquals(HdDownloadPhase.PAUSED, f.controller.state.phase)
            assertEquals((HOST_CHUNK * 2).toLong(), f.controller.state.downloadedBytes)
            assertEquals((HOST_CHUNK * 2).toLong(), f.sink.tempLength())
            assertTrue(File(f.dir, "oblique-hd.download.json").isFile)
            assertEquals("OLD-PACK", f.installedFile.readText())
            assertEquals(HdLocalLogin.SignedIn, f.runner.login)
            assertEquals(1, f.transport.latestCalls.get())
            assertTrue(f.published.last().let { it.phase == HdDownloadPhase.PAUSED && it.downloadedBytes == (HOST_CHUNK * 2).toLong() })
        } finally { f.cleanup() }
    }

    @Test fun logoutDuringSecondChunkStopsBeforeThirdChunkAndClearsPartials() {
        val f = Fixture()
        try {
            f.signIn("owner-a")
            f.startDownload()
            f.awaitSecondChunk()
            f.runner.syncAccount(HdLocalLogin.SignedOut, null)
            f.releaseAndDrain()
            assertEquals(2, f.transport.rangeCalls.get())
            assertEquals(listOf(0L, HOST_CHUNK.toLong()), f.transport.offsets.toList())
            assertEquals(HdLocalLogin.SignedOut, f.runner.login)
            assertEquals(HdDownloadPhase.IDLE, f.controller.state.phase)
            assertNull(f.controller.state.available)
            assertEquals(0L, f.controller.state.downloadedBytes)
            assertEquals(0L, f.sink.tempLength())
            assertFalse(File(f.dir, "oblique-hd.download.json").exists())
            assertEquals("hd-1", f.controller.state.installedVersion)
            assertEquals("OLD-PACK", f.installedFile.readText())
            assertEquals(listOf("reauthorize", "invalidate"), f.auth.events.toList())
        } finally { f.cleanup() }
    }

    @Test fun accountSwitchDuringSecondChunkStopsBeforeThirdChunkAndClearsPartials() {
        val f = Fixture()
        try {
            f.signIn("owner-a")
            f.startDownload()
            f.awaitSecondChunk()
            f.runner.syncAccount(HdLocalLogin.SignedIn, "owner-b")
            f.releaseAndDrain()
            assertEquals(2, f.transport.rangeCalls.get())
            assertEquals(listOf(0L, HOST_CHUNK.toLong()), f.transport.offsets.toList())
            assertEquals(HdLocalLogin.SignedIn, f.runner.login)
            assertEquals(HdDownloadPhase.IDLE, f.controller.state.phase)
            assertNull(f.controller.state.available)
            assertEquals(0L, f.controller.state.downloadedBytes)
            assertEquals(0L, f.sink.tempLength())
            assertFalse(File(f.dir, "oblique-hd.download.json").exists())
            assertEquals("OLD-PACK", f.installedFile.readText())
            assertEquals(listOf("reauthorize", "invalidate", "reauthorize"), f.auth.events.toList())
        } finally { f.cleanup() }
    }

    @Test fun baseVersionChangeDuringSecondChunkStopsBeforeThirdChunk() {
        val f = Fixture()
        try {
            f.signIn()
            f.startDownload()
            f.awaitSecondChunk()
            f.runner.onBaseVersionChanged("base-2")
            f.releaseAndDrain()
            assertEquals(2, f.transport.rangeCalls.get())
            assertEquals(listOf(0L, HOST_CHUNK.toLong()), f.transport.offsets.toList())
            assertEquals(HdDownloadPhase.IDLE, f.controller.state.phase)
            assertNull(f.controller.state.available)
            assertEquals(0L, f.controller.state.downloadedBytes)
            assertTrue(f.controller.state.message.orEmpty().contains("基础地图"))
            assertEquals(0L, f.sink.tempLength())
            assertFalse(File(f.dir, "oblique-hd.download.json").exists())
            assertNull(f.controller.state.installedVersion)
            assertEquals("OLD-PACK", f.installedFile.readText())
        } finally { f.cleanup() }
    }

    @Test fun disposeDuringSecondChunkStopsBeforeThirdChunkAndSuppressesPublish() {
        val f = Fixture()
        try {
            f.signIn()
            f.startDownload()
            f.awaitSecondChunk()
            f.runner.dispose()
            assertTrue(f.runner.isDisposed)
            // dispose 先同步暂停下载中的状态机，再关闭 worker/scope；在途分片仍写回本地进度。
            assertEquals(HdDownloadPhase.PAUSED, f.controller.state.phase)
            val publishedAtDispose = f.published.size
            f.transport.releaseSecond.countDown()
            assertTrue("disposed worker terminated", f.runner.awaitIdle(HOST_TIMEOUT_MS))
            assertEquals(2, f.transport.rangeCalls.get())
            assertEquals(listOf(0L, HOST_CHUNK.toLong()), f.transport.offsets.toList())
            assertEquals(publishedAtDispose, f.published.size)
            assertEquals(HdDownloadPhase.PAUSED, f.controller.state.phase)
            assertEquals((HOST_CHUNK * 2).toLong(), f.sink.tempLength())
            assertEquals((HOST_CHUNK * 2).toLong(), f.controller.state.downloadedBytes)
            assertEquals("OLD-PACK", f.installedFile.readText())
        } finally { f.cleanup() }
    }

    @Test fun delayedAuthRefreshAfterPauseCannotRestartOldTask() {
        val f = Fixture(blockSecond = false, authChallengeOnCall = 2)
        try {
            f.signIn()
            f.auth.blockEnsure = true
            f.startDownload()
            assertTrue("auth ensure entered", f.auth.ensureEntered.await(HOST_TIMEOUT_MS, TimeUnit.MILLISECONDS))
            assertEquals(2, f.transport.rangeCalls.get())
            assertEquals(HdDownloadPhase.FAILED, f.controller.state.phase)
            assertEquals(HdDeniedReason.DEVICE_TOKEN_REQUIRED, f.controller.state.denied)

            f.runner.pause()
            f.auth.releaseEnsure.countDown()
            assertTrue("auth worker idle", f.runner.awaitIdle(HOST_TIMEOUT_MS))

            assertEquals(2, f.transport.rangeCalls.get())
            assertEquals(1, f.auth.ensureCalls.get())
            assertEquals(HdDownloadPhase.FAILED, f.controller.state.phase)
            assertEquals(HdDeniedReason.DEVICE_TOKEN_REQUIRED, f.controller.state.denied)
            assertTrue(f.controller.state.message.orEmpty().contains("设备凭据"))
            assertEquals(HOST_CHUNK.toLong(), f.sink.tempLength())
            assertEquals(HdLocalLogin.SignedIn, f.runner.login)
            assertEquals(listOf("reauthorize", "ensure:true"), f.auth.events.toList())
            assertTrue(f.published.none { it.phase == HdDownloadPhase.PAUSED && it.denied == HdDeniedReason.NONE })
        } finally { f.cleanup() }
    }

    @Test fun delayedAuthRefreshAfterAccountSwitchCannotRestartOldTask() {
        val f = Fixture(blockSecond = false, authChallengeOnCall = 2)
        try {
            f.signIn("owner-a")
            f.auth.blockEnsure = true
            f.startDownload()
            assertTrue("auth ensure entered", f.auth.ensureEntered.await(HOST_TIMEOUT_MS, TimeUnit.MILLISECONDS))
            assertEquals(2, f.transport.rangeCalls.get())

            f.runner.syncAccount(HdLocalLogin.SignedIn, "owner-b")
            f.auth.releaseEnsure.countDown()
            assertTrue("auth worker idle", f.runner.awaitIdle(HOST_TIMEOUT_MS))

            assertEquals(2, f.transport.rangeCalls.get())
            assertEquals(1, f.auth.ensureCalls.get())
            assertEquals(HdDownloadPhase.IDLE, f.controller.state.phase)
            assertNull(f.controller.state.available)
            assertEquals(0L, f.sink.tempLength())
            assertEquals(1, f.transport.latestCalls.get())
            assertEquals(HdLocalLogin.SignedIn, f.runner.login)
            assertEquals(listOf("reauthorize", "ensure:true", "invalidate", "reauthorize"), f.auth.events.toList())
            assertTrue(f.published.none { it.phase == HdDownloadPhase.PAUSED && it.denied == HdDeniedReason.NONE })
        } finally { f.cleanup() }
    }

    @Test fun sheetStateProjectionShowsRealProgressAfterPanelReopen() {
        val f = Fixture()
        try {
            f.signIn()
            f.startDownload()
            f.awaitSecondChunk()
            val closed = hdSheetStateFor(
                state = f.controller.state,
                realAvailable = true,
                login = f.runner.login,
                installed = null,
                lastKnownBytes = null,
                appVersionCode = 100,
                checking = false,
            )
            assertTrue(closed.downloading)
            assertEquals(HOST_CHUNK.toLong(), closed.downloadedBytes)
            assertEquals(f.zip.size.toLong(), closed.metaBytes)
            assertEquals(f.zip.size.toLong(), closed.totalBytes)
            assertTrue(closed.percent in 1..99)

            f.runner.pause()
            f.releaseAndDrain()
            val reopened = hdSheetStateFor(
                state = f.controller.state,
                realAvailable = true,
                login = f.runner.login,
                installed = null,
                lastKnownBytes = null,
                appVersionCode = 100,
                checking = false,
            )
            assertTrue(reopened.paused)
            assertFalse(reopened.downloading)
            assertEquals((HOST_CHUNK * 2).toLong(), reopened.downloadedBytes)
            assertEquals(f.zip.size.toLong(), reopened.totalBytes)
            assertTrue(reopened.canResume)
            assertEquals(reopened.downloadedBytes, f.sink.tempLength())
            assertEquals(2, f.transport.rangeCalls.get())
            assertEquals(1, f.transport.latestCalls.get())
        } finally { f.cleanup() }
    }

    @Test fun installedRecordStoreKeepsLegacyFileFieldsAndSha() {
        val dir = Files.createTempDirectory("hd-record").toFile()
        try {
            val store = HdInstalledRecordStore(dir)
            val recordFile = File(dir, "oblique-hd.installed.json")
            assertNull(store.read())
            store.clear()
            assertNull(store.read())

            val meta = HdPackMetadata(
                version = "hd-2", baseVersion = "base-1", minAppVersionCode = 100,
                file = "oblique-hd-hd-2.zip", bytes = 123L, sha256 = "a".repeat(64),
                minZoom = 20, maxZoom = 20, tileCount = 2,
                builtAt = "2026-12-20T10:00:00Z", publishedAt = "2026-12-20T11:00:00Z",
                downloadUrl = "/v1/campus-map/oblique-hd/hd-2/oblique-hd-hd-2.zip",
                distribution = HdDistribution.RESTRICTED,
            )
            store.write(meta)
            assertTrue(recordFile.isFile)
            val json = JSONObject(recordFile.readText(Charsets.UTF_8))
            assertEquals(setOf("version", "baseVersion", "sha256"), json.keys().asSequence().toSet())
            assertEquals("hd-2", json.getString("version"))
            assertEquals("base-1", json.getString("baseVersion"))
            assertEquals(meta.sha256, json.getString("sha256"))
            val read = store.read()
            assertEquals(HdInstalledRecord("hd-2", "base-1", meta.sha256), read)

            recordFile.writeText(JSONObject().put("version", "hd-2").put("sha256", "abc").toString())
            assertEquals(HdInstalledRecord("hd-2", null, null), store.read())
            recordFile.writeText("{bad json")
            assertNull(store.read())
            recordFile.writeText(JSONObject().put("version", "hd-2").toString())
            store.clear()
            assertFalse(recordFile.exists())

            val zip = hdZip(1)
            val installed = File(dir, "oblique-hd.zip")
            installed.writeBytes(zip)
            assertEquals(hostSha256(zip), store.installedSha256(installed))
            assertNull(store.installedSha256(File(dir, "missing.zip")))
        } finally { dir.deleteRecursively() }
    }
}
