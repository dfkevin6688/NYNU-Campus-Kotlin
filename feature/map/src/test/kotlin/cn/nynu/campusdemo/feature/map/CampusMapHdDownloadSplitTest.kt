package cn.nynu.campusdemo.feature.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 拆分回归：只使用临时目录、合成 ZIP 与假传输，覆盖正常分片、断点续传、版本/ETag 变化、
 * 服务端忽略 Range 反复返回部分 200、空间不足、校验/安装失败，并确认旧地图始终可用。
 */
class CampusMapHdDownloadSplitTest {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun sha256(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun hdZip(seed: Int = 0): ByteArray {
        val a = ByteArray(180) { ((it * 7 + 3 + seed) and 0xff).toByte() }
        val b = ByteArray(150) { ((it * 11 + 5 + seed) and 0xff).toByte() }
        val manifest = JSONObject()
            .put("schema", 1).put("tileCount", 2).put("bytes", a.size + b.size)
            .put("zooms", JSONObject().put("20", JSONObject()
                .put("tiles", 2).put("xmin", 1).put("xmax", 1).put("ymin", 1).put("ymax", 2)
                .put("webpBytes", a.size + b.size).put("sha256", sha256(a + b))))
            .toString().toByteArray()
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            zos.putNextEntry(ZipEntry("oblique-hd/manifest.json")); zos.write(manifest); zos.closeEntry()
            zos.putNextEntry(ZipEntry("oblique-hd/20/1/1.webp")); zos.write(a); zos.closeEntry()
            zos.putNextEntry(ZipEntry("oblique-hd/20/1/2.webp")); zos.write(b); zos.closeEntry()
        }
        return bos.toByteArray()
    }

    private fun metaJson(
        version: String = "hd-2",
        bytes: Long,
        sha: String,
        etag: String = "\"v2\"",
    ): String = JSONObject()
        .put("schema", 1).put("kind", "nynu-45deg-hd-pack").put("version", version)
        .put("baseVersion", "base-1").put("minAppVersionCode", 100)
        .put("file", "oblique-hd-$version.zip").put("bytes", bytes).put("sha256", sha)
        .put("minZoom", 20).put("maxZoom", 20).put("tileCount", 2)
        .put("builtAt", "2026-12-20T10:00:00Z").put("publishedAt", "2026-12-20T11:00:00Z")
        .put("downloadUrl", "/v1/campus-map/oblique-hd/$version/oblique-hd-$version.zip")
        .put("distribution", "restricted").toString()

    private class FakeTransport(
        var latest: HdHttpResponse,
        var payload: ByteArray,
        var chunkSize: Int,
        var etag: String = "\"v2\"",
    ) : HdDownloadTransport {
        var latestCalls = 0
        var rangeCalls = 0
        val offsets = ArrayList<Long>()
        val ifRanges = ArrayList<String?>()
        val versions = ArrayList<String>()
        val scripted = ArrayDeque<HdHttpResponse>()

        override fun fetchLatest(ifNoneMatch: String?): HdHttpResponse {
            latestCalls++
            return latest
        }

        override fun fetchRange(version: String, file: String, offset: Long, ifRange: String?, totalBytes: Long): HdHttpResponse {
            rangeCalls++
            offsets.add(offset)
            ifRanges.add(ifRange)
            versions.add(version)
            if (scripted.isNotEmpty()) return scripted.removeFirst()
            if (offset >= payload.size) return HdHttpResponse(416)
            val end = minOf(payload.size.toLong(), offset + chunkSize).toInt()
            return HdHttpResponse(
                206, payload.copyOfRange(offset.toInt(), end), etag,
                contentRangeStart = offset, contentRangeTotal = payload.size.toLong(),
            )
        }
    }

    private class Harness(var available: Long = 1024L * 1024 * 1024) {
        val dir: File = Files.createTempDirectory("hd-split").toFile()
        val installedFile = File(dir, "installed.zip")
        var installCalls = 0
        var failInstallOnce = false
        val sink = DirectoryHdDownloadSink(
            dir = dir,
            availableProvider = { available },
            install = { tmp, _, _ ->
                installCalls++
                if (failInstallOnce) {
                    failInstallOnce = false
                    HdImportResult(false, "模拟安装失败，已保留旧包")
                } else {
                    tmp.copyTo(installedFile, overwrite = true)
                    HdImportResult(true, "ok")
                }
            },
            remove = { !installedFile.exists() || installedFile.delete() },
        )
        init {
            installedFile.writeBytes("OLD-PACK".toByteArray())
        }
        fun cleanup() = dir.deleteRecursively()
    }

    private fun metaResponse(metaJson: String, etag: String? = "\"meta-1\"") =
        HdHttpResponse(200, metaJson.toByteArray(), etag)

    private fun drive(start: HdDownloadState, limit: Int = 500, pump: () -> HdDownloadState): HdDownloadState {
        var s = start
        var guard = 0
        while (s.phase == HdDownloadPhase.DOWNLOADING && guard++ < limit) s = pump()
        return s
    }

    @Test fun normalChunksInstallInOrderAndClearTempAndBinding() {
        val zip = hdZip()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val h = Harness()
        try {
            val t = FakeTransport(metaResponse(meta), zip, chunkSize = 37)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.seedInstalled("hd-1", "base-1")
            c.checkForUpdate()
            assertTrue(c.state.updateAvailable)
            var st = c.startDownload()
            assertEquals(HdDownloadPhase.DOWNLOADING, st.phase)
            // 安装前旧包一直保持可读、文件未被替换。
            assertEquals("OLD-PACK", h.installedFile.readText())
            while (st.phase == HdDownloadPhase.DOWNLOADING) {
                assertTrue(h.sink.tempLength() <= zip.size)
                assertEquals("OLD-PACK", h.installedFile.readText())
                st = c.pump()
            }
            assertEquals(HdDownloadPhase.IDLE, st.phase)
            assertEquals("hd-2", st.installedVersion)
            assertEquals("base-1", st.installedBaseVersion)
            assertFalse(st.updateAvailable)
            assertTrue(zip.contentEquals(h.installedFile.readBytes()))
            assertEquals(((zip.size - 1) / 37 * 37).toLong(), t.offsets.last())
            // 首个请求无 If-Range，后续 206 续传带绑定的强 ETag，偏移逐片推进。
            assertNull(t.ifRanges.first())
            assertTrue(t.offsets.zipWithNext().all { (a, b) -> b == a + 37 })
            assertTrue(t.ifRanges.drop(1).all { it == "\"v2\"" })
            assertEquals(0L, h.sink.tempLength())
            assertFalse(File(h.dir, "oblique-hd.download.tmp").exists())
            assertFalse(File(h.dir, "oblique-hd.download.json").exists())
        } finally { h.cleanup() }
    }

    @Test fun pausedDownloadRestoresBindingAcrossRestartAndResumesFromOffset() {
        val zip = hdZip()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val h = Harness()
        try {
            val t1 = FakeTransport(metaResponse(meta), zip, chunkSize = 64)
            val c1 = HdDownloadController("base-1", 100, true, h.sink, t1)
            c1.seedInstalled("hd-1", "base-1")
            c1.checkForUpdate()
            c1.startDownload()
            assertEquals(HdDownloadPhase.DOWNLOADING, c1.state.phase)
            c1.pause()
            assertEquals(HdDownloadPhase.PAUSED, c1.state.phase)
            val progress = h.sink.tempLength()
            assertTrue(progress in 1 until zip.size.toLong())
            val bindingText = File(h.dir, "oblique-hd.download.json").readText()
            assertEquals("hd-2", JSONObject(bindingText).getString("version"))
            assertEquals(sha256(zip), JSONObject(bindingText).getString("sha256"))
            assertEquals("\"v2\"", JSONObject(bindingText).getString("etag"))
            assertEquals("OLD-PACK", h.installedFile.readText())

            // 模拟进程重启：新控制器 + 新 sink 指向同一目录，从绑定恢复续传资格。
            val t2 = FakeTransport(metaResponse(meta), zip, chunkSize = 64)
            val c2 = HdDownloadController("base-1", 100, true, h.sink, t2)
            c2.seedInstalled("hd-1", "base-1")
            val restarted = c2.checkForUpdate()
            assertEquals(progress, restarted.downloadedBytes)
            assertTrue(restarted.canResume)
            val st = drive(c2.startDownload()) { c2.pump() }
            assertEquals(HdDownloadPhase.IDLE, st.phase)
            assertEquals("hd-2", st.installedVersion)
            assertEquals(progress, t2.offsets.first())
            assertEquals("\"v2\"", t2.ifRanges.first())
            assertTrue(zip.contentEquals(h.installedFile.readBytes()))
            assertEquals(0L, h.sink.tempLength())
        } finally { h.cleanup() }
    }

    @Test fun cancelAndAccountChangeDropBindingAndKeepInstalledPack() {
        val zip = hdZip()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val h = Harness()
        try {
            val t = FakeTransport(metaResponse(meta), zip, chunkSize = 64)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.seedInstalled("hd-1", "base-1")
            c.checkForUpdate(); c.startDownload()
            assertTrue(h.sink.tempLength() > 0L)
            assertTrue(File(h.dir, "oblique-hd.download.json").exists())
            val canceled = c.cancel()
            assertEquals(HdDownloadPhase.IDLE, canceled.phase)
            assertEquals(0L, canceled.downloadedBytes)
            assertEquals(0L, h.sink.tempLength())
            assertFalse(File(h.dir, "oblique-hd.download.json").exists())
            assertEquals("hd-1", canceled.installedVersion)
            assertEquals("OLD-PACK", h.installedFile.readText())

            // 重新开始一部分后切号：临时分片、绑定与可用元数据全部丢弃，旧包保留。
            c.startDownload()
            assertTrue(h.sink.tempLength() > 0L)
            val changed = c.onAccountChanged()
            assertEquals(HdDownloadPhase.IDLE, changed.phase)
            assertNull(changed.available)
            assertEquals(HdDownloadPhase.IDLE, changed.phase)
            assertEquals(0L, h.sink.tempLength())
            assertFalse(File(h.dir, "oblique-hd.download.json").exists())
            assertEquals("OLD-PACK", h.installedFile.readText())
            assertEquals("hd-1", c.state.installedVersion)
        } finally { h.cleanup() }
    }

    @Test fun versionChangeResetsOldTempAndInstallsNewVersionOnlyAfterFullValidation() {
        val zip2 = hdZip(0)
        val meta2 = metaJson("hd-2", zip2.size.toLong(), sha256(zip2))
        val zip3 = hdZip(1)
        val meta3 = metaJson("hd-3", zip3.size.toLong(), sha256(zip3), "\"v3\"")
        assertFalse(zip2.contentEquals(zip3))
        val h = Harness()
        try {
            val t = FakeTransport(metaResponse(meta2), zip2, chunkSize = 100)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.seedInstalled("hd-1", "base-1")
            c.checkForUpdate(); c.startDownload()
            assertEquals(100L, h.sink.tempLength())
            // 远端发布新版本后进程重启：旧临时分片与绑定不能复用，重新从 0 下载新包。
            t.latest = metaResponse(meta3)
            t.payload = zip3
            t.etag = "\"v3\""
            val c2 = HdDownloadController("base-1", 100, true, h.sink, t)
            c2.seedInstalled("hd-1", "base-1")
            val checked = c2.checkForUpdate()
            assertEquals("hd-3", checked.available?.version)
            assertEquals(0L, checked.downloadedBytes)
            assertFalse(checked.canResume)
            val first = c2.startDownload()
            assertEquals(HdDownloadPhase.DOWNLOADING, first.phase)
            assertEquals(0L, t.offsets.last())
            assertEquals("hd-3", t.versions.last())
            assertEquals("OLD-PACK", h.installedFile.readText())
            var st = first
            while (st.phase == HdDownloadPhase.DOWNLOADING) {
                assertEquals("OLD-PACK", h.installedFile.readText())
                st = c2.pump()
            }
            assertEquals(HdDownloadPhase.IDLE, st.phase)
            assertEquals("hd-3", st.installedVersion)
            assertTrue(zip3.contentEquals(h.installedFile.readBytes()))
            assertFalse(h.installedFile.readBytes().contentEquals(zip2))
        } finally { h.cleanup() }
    }

    @Test fun staleEtag412ClearsTempAndRestartsWithoutIfRangeKeepingOldPack() {
        val zip = hdZip()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val h = Harness()
        try {
            val t = FakeTransport(metaResponse(meta), zip, chunkSize = 80)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.seedInstalled("hd-1", "base-1")
            c.checkForUpdate(); c.startDownload()
            assertTrue(h.sink.tempLength() > 0L)
            t.scripted.add(HdHttpResponse(412))
            val failed = c.pump()
            assertEquals(HdDownloadPhase.FAILED, failed.phase)
            assertTrue(failed.message!!.contains("412"))
            assertEquals(0L, h.sink.tempLength())
            assertFalse(File(h.dir, "oblique-hd.download.json").exists())
            assertEquals("OLD-PACK", h.installedFile.readText())
            assertEquals("hd-1", failed.installedVersion)

            val retried = c.retry()
            assertEquals(HdDownloadPhase.DOWNLOADING, retried.phase)
            assertEquals(0L, t.offsets.last())
            assertNull(t.ifRanges.last())
            val st = drive(c.state) { c.pump() }
            assertEquals(HdDownloadPhase.IDLE, st.phase)
            assertEquals("hd-2", st.installedVersion)
            assertTrue(zip.contentEquals(h.installedFile.readBytes()))
        } finally { h.cleanup() }
    }

    @Test fun repeatedPartial200AtOffsetStopsOnceAndKeepsOldPackUsable() {
        val zip = hdZip()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val h = Harness()
        try {
            val t = FakeTransport(metaResponse(meta), zip, chunkSize = 100)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.seedInstalled("hd-1", "base-1")
            c.checkForUpdate(); c.startDownload()
            assertEquals(100L, h.sink.tempLength())
            val callsBefore = t.rangeCalls
            // 服务端忽略 Range 并连续返回部分 200：必须立即停止，不能反复覆盖首段。
            t.scripted.add(HdHttpResponse(200, zip.copyOfRange(0, 100), "\"v2\""))
            t.scripted.add(HdHttpResponse(200, zip.copyOfRange(0, 100), "\"v2\""))
            val failed = c.pump()
            assertEquals(HdDownloadPhase.FAILED, failed.phase)
            assertTrue(failed.message!!.contains("范围"))
            assertEquals(callsBefore + 1, t.rangeCalls)
            assertEquals(0L, h.sink.tempLength())
            assertFalse(failed.canResume)
            // 已失败后再次 pump 不发起额外分片请求。
            c.pump()
            assertEquals(callsBefore + 1, t.rangeCalls)
            assertEquals("OLD-PACK", h.installedFile.readText())
            assertEquals("hd-1", c.state.installedVersion)
        } finally { h.cleanup() }
    }

    @Test fun storageShortageBlocksBeforeRangeAndResumesAfterSpaceFreed() {
        val zip = hdZip()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val required = zip.size.toLong() * 2 + 16L * 1024 * 1024
        val h = Harness(available = required - 1)
        try {
            val t = FakeTransport(metaResponse(meta), zip, chunkSize = 120)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.seedInstalled("hd-1", "base-1")
            c.checkForUpdate()
            val failed = c.startDownload()
            assertEquals(HdDownloadPhase.FAILED, failed.phase)
            assertTrue(failed.message!!.contains("存储空间不足"))
            assertEquals(0, t.rangeCalls)
            assertEquals(0L, h.sink.tempLength())
            assertEquals("OLD-PACK", h.installedFile.readText())
            assertEquals("hd-1", failed.installedVersion)

            h.available = required
            c.retry()
            var st = c.state
            var guard = 0
            while (st.phase == HdDownloadPhase.DOWNLOADING && guard++ < 50) st = c.pump()
            assertEquals(HdDownloadPhase.IDLE, st.phase)
            assertEquals("hd-2", st.installedVersion)
            assertTrue(zip.contentEquals(h.installedFile.readBytes()))
            assertTrue(t.rangeCalls > 1)
        } finally { h.cleanup() }
    }

    @Test fun checksumAndZipValidationFailuresDiscardTempAndKeepOldPack() {
        val zip = hdZip()
        val h = Harness()
        try {
            // 1) SHA 不符
            val badSha = "0".repeat(64)
            val t1 = FakeTransport(metaResponse(metaJson(bytes = zip.size.toLong(), sha = badSha)), zip, chunkSize = 120)
            val c1 = HdDownloadController("base-1", 100, true, h.sink, t1)
            c1.seedInstalled("hd-1", "base-1")
            c1.checkForUpdate()
            val failed1 = drive(c1.startDownload()) { c1.pump() }
            assertEquals(HdDownloadPhase.FAILED, failed1.phase)
            assertTrue(failed1.message!!.contains("SHA-256"))
            assertEquals(0L, h.sink.tempLength())
            assertFalse(File(h.dir, "oblique-hd.download.json").exists())
            assertEquals("OLD-PACK", h.installedFile.readText())
            assertEquals("hd-1", failed1.installedVersion)

            // 2) SHA 正确但 ZIP 结构损坏（真实 validateHdPackZip 拒绝）
            val corrupt = "not a zip".toByteArray()
            val t2 = FakeTransport(metaResponse(metaJson(bytes = corrupt.size.toLong(), sha = sha256(corrupt))), corrupt, chunkSize = 4)
            val c2 = HdDownloadController("base-1", 100, true, h.sink, t2)
            c2.seedInstalled("hd-1", "base-1")
            c2.checkForUpdate()
            val failed2 = drive(c2.startDownload()) { c2.pump() }
            assertEquals(HdDownloadPhase.FAILED, failed2.phase)
            assertTrue(failed2.message!!.contains("校验失败"))
            assertEquals(0L, h.sink.tempLength())
            assertEquals("OLD-PACK", h.installedFile.readText())
            assertEquals("hd-1", failed2.installedVersion)
        } finally { h.cleanup() }
    }

    @Test fun installFailureDiscardsTempKeepsOldPackAndRetrySucceeds() {
        val zip = hdZip()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val h = Harness()
        try {
            val t = FakeTransport(metaResponse(meta), zip, chunkSize = 120)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.seedInstalled("hd-1", "base-1")
            c.checkForUpdate()
            h.failInstallOnce = true
            val failed = drive(c.startDownload()) { c.pump() }
            assertEquals(HdDownloadPhase.FAILED, failed.phase)
            assertTrue(failed.message!!.contains("模拟安装失败"))
            assertEquals(1, h.installCalls)
            assertEquals(0L, h.sink.tempLength())
            assertFalse(File(h.dir, "oblique-hd.download.json").exists())
            assertEquals("OLD-PACK", h.installedFile.readText())
            assertEquals("hd-1", failed.installedVersion)

            val retried = drive(c.retry()) { c.pump() }
            assertEquals(HdDownloadPhase.IDLE, retried.phase)
            assertEquals(2, h.installCalls)
            assertEquals("hd-2", retried.installedVersion)
            assertTrue(zip.contentEquals(h.installedFile.readBytes()))
            assertNotNull(File(h.dir, "installed.zip"))
        } finally { h.cleanup() }
    }
}
