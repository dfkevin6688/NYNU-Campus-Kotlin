package cn.nynu.campusdemo.feature.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * MAP-002 回归：同一资源目录的旧下载宿主在销毁/接管后，迟到回包不得写共享临时分片、
 * 不得安装或切换指针；最终切换指针与归属核对在租约串行区内完成。
 * 只使用合成 ZIP、临时目录、假传输与人为阻塞点，不联网、不启动 Android。
 */
class CampusMapOwnershipTest {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun sha256(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun baseZip(version: String): ByteArray {
        val outdoor = """{"bounds":[0,0,100,100],"version":"$version"}""".toByteArray()
        val filler = """{"ok":true}""".toByteArray()
        val payload = mapOf(
            "outdoor.json" to outdoor,
            "points.json" to filler,
            "building-extras.json" to filler,
            "roof-anchors.json" to filler,
            "roof-corrections.json" to filler,
            "panorama.json" to filler,
            "navigation-v2.json" to filler,
            "entrances-v1.json" to filler,
        )
        val oblique = JSONObject()
            .put("schema", 1).put("kind", "nynu-45deg").put("tileCount", 1)
            .put("zooms", JSONObject().put("14", JSONObject()
                .put("xmin", 0).put("xmax", 0).put("ymin", 0).put("ymax", 0).put("tiles", 1)))
            .toString().toByteArray()
        val checksums = JSONObject()
        for ((name, bytes) in payload) checksums.put(name, sha256(bytes))
        val manifest = JSONObject()
            .put("schema", 1).put("version", version).put("demo", false)
            .put("builtAt", "2026-12-22T00:00:00Z").put("source", "合成测试数据")
            .put("buildings", org.json.JSONArray())
            .put("checksums", checksums)
            .toString().toByteArray()
        val entries = payload + mapOf(
            "manifest.json" to manifest,
            "oblique/manifest.json" to oblique,
            "oblique/14/0/0.webp" to ByteArray(40) { (it + 1).toByte() },
        )
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry("campus-map/$name"))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun metadata(version: String, payload: ByteArray): HdPackMetadata = HdPackMetadata(
        version = version, baseVersion = "base", minAppVersionCode = 1,
        file = "base-$version.zip", bytes = payload.size.toLong(), sha256 = sha256(payload),
        minZoom = 1, maxZoom = 1, tileCount = 1,
        builtAt = "2026-12-22T00:00:00Z", publishedAt = "2026-12-22T01:00:00Z",
        downloadUrl = "/v1/campus-map/base/$version/base-$version.zip",
        distribution = HdDistribution.PUBLIC,
    )

    @Suppress("DEPRECATION")
    private fun awaitUninterruptibly(latch: CountDownLatch) {
        while (true) {
            try {
                latch.await()
                return
            } catch (_: InterruptedException) {
                // 模拟不可被中断的阻塞网络读取。
            }
        }
    }

    private inner class BlockingTransport(
        private val payload: ByteArray,
        private val etag: String,
    ) : HdDownloadTransport {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        override fun fetchLatest(ifNoneMatch: String?) = HdHttpResponse(200, byteArrayOf(1))
        override fun fetchRange(version: String, file: String, offset: Long, ifRange: String?, totalBytes: Long): HdHttpResponse {
            entered.countDown()
            awaitUninterruptibly(release)
            return HdHttpResponse(200, payload, etag)
        }
    }

    private inner class ChunkBlockingTransport(
        private val payload: ByteArray,
        private val chunk: Int,
        private val etag: String,
    ) : HdDownloadTransport {
        @Volatile var calls = 0
        val secondEntered = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        override fun fetchLatest(ifNoneMatch: String?) = HdHttpResponse(200, byteArrayOf(1))
        override fun fetchRange(version: String, file: String, offset: Long, ifRange: String?, totalBytes: Long): HdHttpResponse {
            calls++
            if (calls >= 2) {
                secondEntered.countDown()
                awaitUninterruptibly(releaseSecond)
            }
            val end = minOf(payload.size.toLong(), offset + chunk).toInt()
            return HdHttpResponse(
                206, payload.copyOfRange(offset.toInt(), end), etag,
                contentRangeStart = offset, contentRangeTotal = payload.size.toLong(),
            )
        }
    }

    private inner class PlainTransport(private val payload: ByteArray, private val etag: String) : HdDownloadTransport {
        override fun fetchLatest(ifNoneMatch: String?) = HdHttpResponse(200, byteArrayOf(1))
        override fun fetchRange(version: String, file: String, offset: Long, ifRange: String?, totalBytes: Long): HdHttpResponse =
            HdHttpResponse(200, payload, etag)
    }

    private inner class Fixture {
        val filesDir: File = Files.createTempDirectory("map-ownership").toFile()
        val baseDir: File = File(filesDir, "campus-map/base")
        val store = BaseMapStore(filesDir)
        val gate = MapResourceCoordinator.forDirectory(baseDir)
        val installs = CopyOnWriteArrayList<String>()
        val executor = Executors.newFixedThreadPool(3)

        fun sinkFor(lease: MapResourceLease, wrapper: (DirectoryHdDownloadSink) -> HdDownloadSink = { it }): HdDownloadSink {
            val base = DirectoryHdDownloadSink(
                dir = baseDir,
                availableProvider = { 1024L * 1024 * 1024 },
                validate = { validateBasePackZip(it) },
                install = { tmp, meta, _ ->
                    val result = store.installValidated(tmp, meta.version, meta.bytes, meta.sha256, lease)
                    if (result.ok) installs.add(meta.version)
                    HdImportResult(result.ok, result.message)
                },
                remove = { store.removeInstalled() },
                tempName = "base.download.tmp",
                bindingName = "base.download.json",
            )
            return wrapper(base)
        }

        fun controller(
            meta: HdPackMetadata,
            transport: HdDownloadTransport,
            lease: MapResourceLease,
            wrapper: (DirectoryHdDownloadSink) -> HdDownloadSink = { it },
        ): HdDownloadController = HdDownloadController(
            baseVersion = "base",
            appVersionCode = 9,
            permissionGranted = true,
            sink = sinkFor(lease, wrapper),
            transport = transport,
            parseMeta = { HdMetaResult.Valid(meta) },
        ).also { it.checkForUpdate() }

        fun cleanup() {
            executor.shutdownNow()
            filesDir.deleteRecursively()
        }
    }

    private fun tempFile(f: Fixture) = File(f.baseDir, "base.download.tmp")
    private fun bindingFile(f: Fixture) = File(f.baseDir, "base.download.json")

    @Test fun late200ResponseFromDisposedHostCannotWriteOrInstallOverNewVersion() {
        val f = Fixture()
        try {
            val payload1 = baseZip("map-v1")
            val payload2 = baseZip("map-v2")
            val lease1 = f.gate.acquire()
            val transport1 = BlockingTransport(payload1, "\"v1\"")
            val old = f.controller(metadata("2026.12.22", payload1), transport1, lease1)
            val work = f.executor.submit<HdDownloadState> { old.startDownload(lease = lease1) }
            assertTrue(transport1.entered.await(4, TimeUnit.SECONDS))

            // 旧页面销毁：撤销旧租约；新页面接管同一资源目录。
            f.gate.revoke(lease1)
            val lease2 = f.gate.acquire()
            val fresh = f.controller(metadata("2026.12.30", payload2), PlainTransport(payload2, "\"v2\""), lease2)
            val result = fresh.startDownload(lease = lease2)
            assertEquals(HdDownloadPhase.IDLE, result.phase)
            assertEquals("2026.12.30", f.store.installed()?.version)
            assertEquals(listOf("2026.12.30"), f.installs.toList())

            transport1.release.countDown()
            val oldResult = work.get(4, TimeUnit.SECONDS)
            assertTrue(oldResult.installedVersion != "2026.12.22")
            assertEquals("2026.12.30", f.store.installed()?.version)
            assertEquals("2026.12.30", BaseMapStore(f.filesDir).installed()?.version)
            assertEquals(listOf("2026.12.30"), f.installs.toList())
            assertTrue(File(f.store.installed()!!.mapDir, "outdoor.json").readText().contains("map-v2"))
            assertFalse(tempFile(f).exists())
            assertFalse(bindingFile(f).exists())
        } finally {
            f.cleanup()
        }
    }

    @Test fun late206ChunkFromDisposedHostCannotAppendAfterNewVersionInstalled() {
        val f = Fixture()
        try {
            val payload1 = baseZip("map-v1")
            val payload2 = baseZip("map-v2")
            val lease1 = f.gate.acquire()
            val transport1 = ChunkBlockingTransport(payload1, 100, "\"v1\"")
            val old = f.controller(metadata("2026.12.22", payload1), transport1, lease1)
            val first = old.startDownload(lease = lease1)
            assertEquals(HdDownloadPhase.DOWNLOADING, first.phase)
            assertTrue(tempFile(f).length() in 1 until payload1.size.toLong())
            val work = f.executor.submit<HdDownloadState> { old.pump() }
            assertTrue(transport1.secondEntered.await(4, TimeUnit.SECONDS))

            f.gate.revoke(lease1)
            val lease2 = f.gate.acquire()
            val fresh = f.controller(metadata("2026.12.30", payload2), PlainTransport(payload2, "\"v2\""), lease2)
            assertEquals(HdDownloadPhase.IDLE, fresh.startDownload(lease = lease2).phase)
            assertEquals("2026.12.30", f.store.installed()?.version)

            transport1.releaseSecond.countDown()
            work.get(4, TimeUnit.SECONDS)
            assertEquals(listOf("2026.12.30"), f.installs.toList())
            assertEquals("2026.12.30", BaseMapStore(f.filesDir).installed()?.version)
            assertEquals("2026.12.30", f.store.installed()?.version)
            assertTrue(File(f.store.installed()!!.mapDir, "outdoor.json").readText().contains("map-v2"))
            assertFalse("迟到分片不得重建或改写临时文件", tempFile(f).exists())
        } finally {
            f.cleanup()
        }
    }

    private inner class BlockingVerifySink(private val base: DirectoryHdDownloadSink) :
        HdDownloadSink by base, HdBindingStore by base {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        override fun tempSha256(): String {
            entered.countDown()
            awaitUninterruptibly(release)
            return base.tempSha256()
        }
    }

    @Test fun handoverAndRevokeDoNotWaitForVerificationAndOldWriterCannotPublish() {
        val f = Fixture()
        try {
            val payload1 = baseZip("map-v1")
            val payload2 = baseZip("map-v2")
            val lease1 = f.gate.acquire()
            lateinit var verifySink: BlockingVerifySink
            val old = f.controller(metadata("2026.12.22", payload1), PlainTransport(payload1, "\"v1\""), lease1) {
                BlockingVerifySink(it).also { sink -> verifySink = sink }
            }
            val work = f.executor.submit<HdDownloadState> { old.startDownload(lease = lease1) }
            assertTrue(verifySink.entered.await(4, TimeUnit.SECONDS))

            val acquired = CountDownLatch(1)
            var lease2: MapResourceLease? = null
            val handover = f.executor.submit {
                f.gate.revoke(lease1)
                lease2 = f.gate.acquire()
                acquired.countDown()
            }
            // Neither operation may wait for the slow validator. Directory writes still serialize.
            assertTrue(acquired.await(2, TimeUnit.SECONDS))
            assertFalse(lease1.isActive())
            verifySink.release.countDown()
            work.get(4, TimeUnit.SECONDS)
            assertTrue(f.installs.isEmpty())
            assertTrue(f.store.installed() == null)

            val fresh = f.controller(metadata("2026.12.30", payload2), PlainTransport(payload2, "\"v2\""), lease2!!)
            assertEquals(HdDownloadPhase.IDLE, fresh.startDownload(lease = lease2!!).phase)
            handover.get(4, TimeUnit.SECONDS)
            assertEquals(listOf("2026.12.30"), f.installs.toList())
            assertEquals("2026.12.30", f.store.installed()?.version)
            assertTrue(File(f.store.installed()!!.mapDir, "outdoor.json").readText().contains("map-v2"))
        } finally {
            f.cleanup()
        }
    }

    private class FailOnceWriteSink(private val base: DirectoryHdDownloadSink) :
        HdDownloadSink by base, HdBindingStore by base {
        var failOnce = true
        override fun writeTemp(offset: Long, data: ByteArray, append: Boolean) {
            if (failOnce) {
                failOnce = false
                throw FileNotFoundException("synthetic leased write failure")
            }
            base.writeTemp(offset, data, append)
        }
    }

    @Test fun invalidatedLeaseCannotSwitchPointerEvenAfterEnteringDirectory() {
        val f = Fixture()
        try {
            val old = f.gate.acquire()
            var published = false
            old.runIfActive {
                val next = f.gate.acquire()
                assertFalse(old.publishIfActive { published = true })
                f.gate.revoke(old)
                assertTrue(next.isActive())
            }
            assertFalse(published)
        } finally {
            f.cleanup()
        }
    }

    @Test fun leasedWriteFailureKeepsOldPackAndRetriesUnderSameOwnership() {
        val f = Fixture()
        try {
            val payload1 = baseZip("map-v1")
            val payload2 = baseZip("map-v2")
            val lease1 = f.gate.acquire()
            val first = f.controller(metadata("2026.12.22", payload1), PlainTransport(payload1, "\"v1\""), lease1)
            assertEquals(HdDownloadPhase.IDLE, first.startDownload(lease = lease1).phase)
            assertEquals("2026.12.22", f.store.installed()?.version)

            val lease2 = f.gate.acquire()
            val failing = f.controller(metadata("2026.12.30", payload2), PlainTransport(payload2, "\"v2\""), lease2) {
                FailOnceWriteSink(it)
            }
            val failed = failing.startDownload(lease = lease2)
            assertEquals(HdDownloadPhase.FAILED, failed.phase)
            assertEquals("2026.12.22", f.store.installed()?.version)
            assertTrue(File(f.store.installed()!!.mapDir, "outdoor.json").readText().contains("map-v1"))

            val retried = failing.retry(lease = lease2)
            assertEquals(HdDownloadPhase.IDLE, retried.phase)
            assertEquals("2026.12.30", f.store.installed()?.version)
            assertEquals(listOf("2026.12.22", "2026.12.30"), f.installs.toList())
            assertTrue(File(f.store.installed()!!.mapDir, "outdoor.json").readText().contains("map-v2"))
        } finally {
            f.cleanup()
        }
    }
}
