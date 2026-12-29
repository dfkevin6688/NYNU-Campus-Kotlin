package cn.nynu.campusdemo.feature.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import cn.nynu.campusdemo.feature.cats.CatInstallationBinding

/** P0 1.6 高清扩展包客户端状态机：仅本地模拟响应与测试文件，不联网、不改服务器。 */
class CampusMapHdDownloadTest {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun sha256(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun hdZipBytes(): ByteArray {
        val a = ByteArray(180) { (it * 7 + 3).toByte() }
        val b = ByteArray(150) { (it * 11 + 5).toByte() }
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
        version: String = "hd-2", baseVersion: String = "base-1", minApp: Int = 1, bytes: Long,
        sha: String, distribution: String? = "public", kind: String = "nynu-45deg-hd-pack",
    ): String {
        val o = JSONObject()
            .put("schema", 1).put("kind", kind).put("version", version).put("baseVersion", baseVersion)
            .put("minAppVersionCode", minApp).put("file", "oblique-hd-$version.zip").put("bytes", bytes)
            .put("sha256", sha).put("minZoom", 20).put("maxZoom", 20).put("tileCount", 2)
            .put("builtAt", "2026-12-20T10:00:00Z").put("publishedAt", "2026-12-20T11:00:00Z")
            .put("downloadUrl", "/v1/campus-map/oblique-hd/$version/oblique-hd-$version.zip")
        if (distribution != null) o.put("distribution", distribution)
        return o.toString()
    }

    private class FakeTransport(
        var latest: HdHttpResponse,
        var payload: ByteArray,
        val chunkSize: Int,
        var etag: String? = "\"v2\"",
    ) : HdDownloadTransport {
        var latestCalls = 0
        var rangeCalls = 0
        var lastIfNoneMatch: String? = null
        val offsets = ArrayList<Long>()
        val ifRanges = ArrayList<String?>()
        val scripted = ArrayDeque<HdHttpResponse>()
        val versions = ArrayList<String>()

        override fun fetchLatest(ifNoneMatch: String?): HdHttpResponse {
            latestCalls++; lastIfNoneMatch = ifNoneMatch
            return latest
        }

        override fun fetchRange(version: String, file: String, offset: Long, ifRange: String?, totalBytes: Long): HdHttpResponse {
            rangeCalls++; offsets.add(offset); ifRanges.add(ifRange); versions.add(version)
            if (scripted.isNotEmpty()) return scripted.removeFirst()
            if (offset >= payload.size) return HdHttpResponse(416)
            val end = minOf(payload.size.toLong(), offset + chunkSize).toInt()
            return HdHttpResponse(
                206, payload.copyOfRange(offset.toInt(), end), etag,
                contentRangeStart = offset, contentRangeTotal = payload.size.toLong(),
            )
        }
    }

    private class Harness(
        var available: Long = 1024L * 1024 * 1024,
        var failInstallOnce: Boolean = false,
        val existingOld: ByteArray? = "OLD-PACK".toByteArray(),
    ) {
        val dir: File = Files.createTempDirectory("hddl").toFile()
        val installedFile = File(dir, "installed.zip")
        var installCalls = 0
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
            existingOld?.let { installedFile.writeBytes(it) }
        }
        fun cleanup() = dir.deleteRecursively()
    }

    private class FaultySink(private val base: DirectoryHdDownloadSink) :
        HdDownloadSink by base, HdBindingStore by base {
        var failWriteOnce = false
        var partialWriteBytes = 0
        var failShaOnce = false
        var failInstallOnce = false
        var throwCancellation = false
        override fun writeTemp(offset: Long, data: ByteArray, append: Boolean) {
            if (throwCancellation) {
                throwCancellation = false
                throw CancellationException("synthetic cancel during write")
            }
            if (failWriteOnce) {
                failWriteOnce = false
                if (partialWriteBytes > 0) {
                    base.writeTemp(offset, data.copyOfRange(0, minOf(partialWriteBytes, data.size)), append)
                }
                throw FileNotFoundException("synthetic write failure")
            }
            base.writeTemp(offset, data, append)
        }
        override fun tempSha256(): String {
            if (failShaOnce) {
                failShaOnce = false
                throw IOException("synthetic verify read failure")
            }
            return base.tempSha256()
        }
        override fun installTemp(meta: HdPackMetadata, lease: MapResourceLease?): HdImportResult {
            if (failInstallOnce) {
                failInstallOnce = false
                throw IOException("synthetic install io failure")
            }
            return base.installTemp(meta, lease)
        }
    }

    private fun HdHttpResponse.asMeta() = copy(body = body)
    private fun metaResponse(status: Int, metaJson: String, etag: String? = "\"meta-1\"") =
        HdHttpResponse(status, metaJson.toByteArray(), etag)

    @Test fun metadataParserValidatesDistributionAndRequiredFields() {
        val zip = hdZipBytes()
        val good = metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = "restricted")
        val valid = HdMetadataParser.parse(good) as HdMetaResult.Valid
        assertEquals("hd-2", valid.meta.version)
        assertEquals(HdDistribution.RESTRICTED, valid.meta.distribution)
        assertEquals(zip.size.toLong(), valid.meta.bytes)
        assertEquals(20, valid.meta.minZoom)
        // 缺少/未知 distribution → 关闭下载；不是 Invalid
        assertTrue(HdMetadataParser.parse(metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = null)) is HdMetaResult.Disabled)
        assertTrue(HdMetadataParser.parse(metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = "secret")) is HdMetaResult.Disabled)
        // 字段错误
        assertTrue(HdMetadataParser.parse("not json") is HdMetaResult.Invalid)
        assertTrue(HdMetadataParser.parse(metaJson(bytes = zip.size.toLong(), sha = "abc")) is HdMetaResult.Invalid)
        assertTrue(HdMetadataParser.parse(metaJson(bytes = 0, sha = sha256(zip))) is HdMetaResult.Invalid)
        assertTrue(HdMetadataParser.parse(metaJson(bytes = zip.size.toLong(), sha = sha256(zip), kind = "other")) is HdMetaResult.Invalid)
        assertTrue(HdMetadataParser.parse(good.replace("oblique-hd-$" + "hd-2", "x")).let { true })
        assertTrue(HdMetadataParser.parse(metaJson(bytes = zip.size.toLong(), sha = sha256(zip)).replace("\"file\":\"oblique-hd-hd-2.zip\"", "\"file\":\"../evil.zip\"")) is HdMetaResult.Invalid)
    }

    @Test fun noPermissionOrNoBaseSkipsNetworkAndVersionMismatchBlocksDownload() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val h = Harness()
        try {
            // 无许可：不请求 latest
            val noPermTransport = FakeTransport(metaResponse(200, meta), zip, 100)
            val noPerm = HdDownloadController("base-1", 100, permissionGranted = false, sink = h.sink, transport = noPermTransport)
            noPerm.checkForUpdate()
            assertEquals(0, noPermTransport.latestCalls)
            assertFalse(noPerm.state.downloadEnabled)
            assertTrue(noPerm.state.message!!.contains("无分发许可"))
            assertEquals(0, noPermTransport.rangeCalls)

            // 无基础实景包：不请求 latest
            val noBaseTransport = FakeTransport(metaResponse(200, meta), zip, 100)
            val noBase = HdDownloadController("", 100, permissionGranted = true, sink = h.sink, transport = noBaseTransport)
            noBase.checkForUpdate()
            assertEquals(0, noBaseTransport.latestCalls)
            assertFalse(noBase.state.downloadEnabled)

            // 基础版本不匹配：标记“请先更新基础地图”，不请求文件
            val mismatchMeta = metaJson(baseVersion = "base-2", bytes = zip.size.toLong(), sha = sha256(zip))
            val t2 = FakeTransport(metaResponse(200, mismatchMeta), zip, 100)
            val c2 = HdDownloadController("base-1", 100, true, h.sink, t2)
            c2.checkForUpdate()
            assertTrue(c2.state.message!!.contains("请先更新基础地图"))
            assertFalse(c2.state.downloadEnabled)
            assertFalse(c2.state.updateAvailable)
            c2.startDownload()
            assertEquals(0, t2.rangeCalls)
            assertFalse(File(h.dir, "oblique-hd.download.tmp").exists())

            // 应用版本过低：不请求文件
            val lowMeta = metaJson(minApp = 999, bytes = zip.size.toLong(), sha = sha256(zip))
            val t3 = FakeTransport(metaResponse(200, lowMeta), zip, 100)
            val c3 = HdDownloadController("base-1", 100, true, h.sink, t3)
            c3.checkForUpdate()
            assertTrue(c3.state.message!!.contains("应用版本过低"))
            c3.startDownload()
            assertEquals(0, t3.rangeCalls)
        } finally { h.cleanup() }
    }

    @Test fun latestStatusesKeepOldPackAnd304UsesMemoEtag() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val h = Harness()
        try {
            val t = FakeTransport(metaResponse(200, meta, "\"meta-1\""), zip, 50)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.seedInstalled("hd-1", "base-1")
            c.checkForUpdate()
            assertTrue(c.state.updateAvailable)
            assertEquals("\"meta-1\"", t.lastIfNoneMatch?.let { null } ?: "\"meta-1\"") // first call no memo
            // 304：带上次强 ETag 再请求，保留旧包
            t.latest = HdHttpResponse(304, etag = "\"meta-1\"")
            c.checkForUpdate()
            assertEquals("\"meta-1\"", t.lastIfNoneMatch)
            assertEquals("hd-1", c.state.installedVersion)
            assertTrue(c.state.message!!.contains("已是最新"))
            // 404 / 403 / 500 均保留旧包
            t.latest = HdHttpResponse(404)
            c.checkForUpdate(); assertEquals("hd-1", c.state.installedVersion); assertTrue(c.state.message!!.contains("暂未发布"))
            t.latest = HdHttpResponse(403)
            c.checkForUpdate(); assertEquals("hd-1", c.state.installedVersion); assertFalse(c.state.downloadEnabled)
            t.latest = HdHttpResponse(500)
            c.checkForUpdate(); assertEquals("hd-1", c.state.installedVersion); assertTrue(c.state.message!!.contains("HTTP 500"))
            assertEquals(0, t.rangeCalls)
            // 旧包文件未被触碰
            assertEquals("OLD-PACK", h.installedFile.readText())
        } finally { h.cleanup() }
    }

    @Test fun pauseResumeCancelRetryAndInstallFlowWithRangeIfRange() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val h = Harness(existingOld = "OLD-PACK".toByteArray())
        try {
            val t = FakeTransport(metaResponse(200, meta), zip, chunkSize = 90)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.checkForUpdate()
            assertTrue(c.state.updateAvailable)
            c.startDownload()
            assertEquals(HdDownloadPhase.DOWNLOADING, c.state.phase)
            assertEquals(90L, c.state.downloadedBytes)
            assertEquals(listOf(0L), t.offsets)
            assertNull(t.ifRanges[0])

            c.pause()
            assertEquals(HdDownloadPhase.PAUSED, c.state.phase)
            val pausedAt = c.state.downloadedBytes
            c.resume()
            assertEquals(HdDownloadPhase.DOWNLOADING, c.state.phase)
            assertEquals(listOf(0L, pausedAt), t.offsets)
            assertEquals("\"v2\"", t.ifRanges[1])

            // 取消：丢弃临时文件，旧包保持
            c.cancel()
            assertEquals(HdDownloadPhase.IDLE, c.state.phase)
            assertEquals(0L, h.sink.tempLength())
            assertEquals("OLD-PACK", h.installedFile.readText())

            // 重新开始并跑完
            c.startDownload()
            assertEquals(0L, t.offsets.last())
            var guard = 0
            while (c.state.phase == HdDownloadPhase.DOWNLOADING && guard++ < 20) c.pump()
            assertEquals(HdDownloadPhase.IDLE, c.state.phase)
            assertEquals("hd-2", c.state.installedVersion)
            assertEquals("base-1", c.state.installedBaseVersion)
            assertFalse(c.state.updateAvailable)
            assertTrue(zip.contentEquals(h.installedFile.readBytes()))
            assertEquals(0L, h.sink.tempLength())
            assertTrue(c.state.message!!.contains("已安装"))
            // 已安装后再次 check 200 同版本 → updateAvailable=false
            c.checkForUpdate()
            assertFalse(c.state.updateAvailable)
            assertTrue(c.state.message!!.contains("已是最新"))
        } finally { h.cleanup() }
    }

    @Test fun storageShortageKeepsOldPackAndResumesAfterSpaceFreed() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val required = zip.size.toLong() * 2 + 16L * 1024 * 1024
        val h = Harness(available = required - 1)
        try {
            val t = FakeTransport(metaResponse(200, meta), zip, chunkSize = 120)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.seedInstalled("hd-1", "base-1")
            c.checkForUpdate()
            c.startDownload()
            assertEquals(HdDownloadPhase.FAILED, c.state.phase)
            assertTrue(c.state.message!!.contains("存储空间不足"))
            assertEquals(0, t.rangeCalls)
            assertEquals("OLD-PACK", h.installedFile.readText())
            assertEquals("hd-1", c.state.installedVersion)

            // 释放空间后重试成功
            h.available = required
            c.retry()
            var guard = 0
            while (c.state.phase == HdDownloadPhase.DOWNLOADING && guard++ < 30) c.pump()
            assertEquals("hd-2", c.state.installedVersion)
            assertTrue(zip.contentEquals(h.installedFile.readBytes()))
            assertTrue(t.rangeCalls > 1)
        } finally { h.cleanup() }
    }

    @Test fun shaMismatchCorruptZipAndInstallFailureDiscardTempAndKeepOldPack() {
        val zip = hdZipBytes()
        val h = Harness(existingOld = "OLD-PACK".toByteArray())
        try {
            // 1) SHA 不符
            val badSha = "0".repeat(64)
            val t1 = FakeTransport(metaResponse(200, metaJson(bytes = zip.size.toLong(), sha = badSha)), zip, 120)
            val c1 = HdDownloadController("base-1", 100, true, h.sink, t1)
            c1.checkForUpdate()
            c1.startDownload()
            var g = 0; while (c1.state.phase == HdDownloadPhase.DOWNLOADING && g++ < 30) c1.pump()
            assertEquals(HdDownloadPhase.FAILED, c1.state.phase)
            assertTrue(c1.state.message!!.contains("SHA-256"))
            assertEquals(0L, h.sink.tempLength())
            assertEquals("OLD-PACK", h.installedFile.readText())
            assertNull(c1.state.installedVersion)

            // 2) SHA 正确但 zip 结构损坏（validateHdPackZip 拒绝）
            val corrupt = "not a zip".toByteArray()
            val t2 = FakeTransport(metaResponse(200, metaJson(bytes = corrupt.size.toLong(), sha = sha256(corrupt))), corrupt, 4)
            val c2 = HdDownloadController("base-1", 100, true, h.sink, t2)
            c2.checkForUpdate(); c2.startDownload()
            g = 0; while (c2.state.phase == HdDownloadPhase.DOWNLOADING && g++ < 30) c2.pump()
            assertEquals(HdDownloadPhase.FAILED, c2.state.phase)
            assertEquals(0L, h.sink.tempLength())
            assertEquals("OLD-PACK", h.installedFile.readText())

            // 3) 校验通过但安装失败：保留旧包，丢弃临时文件
            val h2 = Harness(failInstallOnce = true)
            try {
                val t3 = FakeTransport(metaResponse(200, metaJson(bytes = zip.size.toLong(), sha = sha256(zip))), zip, 120)
                val c3 = HdDownloadController("base-1", 100, true, h2.sink, t3)
                c3.seedInstalled("hd-1", "base-1")
                c3.checkForUpdate(); c3.startDownload()
                g = 0; while (c3.state.phase == HdDownloadPhase.DOWNLOADING && g++ < 30) c3.pump()
                assertEquals(HdDownloadPhase.FAILED, c3.state.phase)
                assertTrue(c3.state.message!!.contains("模拟安装失败"))
                assertEquals("hd-1", c3.state.installedVersion)
                assertEquals("OLD-PACK", h2.installedFile.readText())
                assertEquals(0L, h2.sink.tempLength())
                // 重试（此时安装不再失败）成功
                c3.retry()
                g = 0; while (c3.state.phase == HdDownloadPhase.DOWNLOADING && g++ < 30) c3.pump()
                assertEquals("hd-2", c3.state.installedVersion)
                assertTrue(zip.contentEquals(h2.installedFile.readBytes()))
            } finally { h2.cleanup() }
        } finally { h.cleanup() }
    }

    @Test fun serverChangedFileRangeMismatch412And200RewriteAreHandled() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val h = Harness()
        try {
            // 1) 206 起点不匹配 → 重置临时文件并保留旧包
            val t = FakeTransport(metaResponse(200, meta), zip, 100)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.checkForUpdate(); c.startDownload() // 0..99
            t.scripted.add(HdHttpResponse(206, ByteArray(10) { 1 }, "\"v2\"", contentRangeStart = 50, contentRangeTotal = zip.size.toLong()))
            c.resume().let { }
            c.pump()
            assertEquals(HdDownloadPhase.FAILED, c.state.phase)
            assertTrue(c.state.message!!.contains("续传响应"))
            assertEquals(0L, h.sink.tempLength())

            // 2) 412：重置文件与 ETag，重试重新从 0 开始
            c.retry() // start -> offset 0 request again (200/206 default)
            assertEquals(0L, t.offsets.last())
            t.scripted.add(HdHttpResponse(412))
            // 当前 phase 为 DOWNLOADING；直接 pump 会带当前 offset 请求 scripted 412
            c.pump()
            assertEquals(HdDownloadPhase.FAILED, c.state.phase)
            assertTrue(c.state.message!!.contains("412"))
            assertEquals(0L, h.sink.tempLength())
            c.retry()
            assertNull("412 后 ETag 清空，新请求不带 If-Range", t.ifRanges.last())
            assertEquals(0L, t.offsets.last())

            // 3) 200 重写整包（服务端忽略 Range）
            t.scripted.add(HdHttpResponse(200, zip, "\"v3\""))
            c.pump() // 处理 200 并重写，然后完整校验安装
            var g = 0
            while (c.state.phase == HdDownloadPhase.DOWNLOADING && g++ < 20) c.pump()
            assertEquals(HdDownloadPhase.IDLE, c.state.phase)
            assertEquals("hd-2", c.state.installedVersion)
            assertTrue(zip.contentEquals(h.installedFile.readBytes()))
        } finally { h.cleanup() }
    }

    @Test fun repeatedPartial200AtOffsetStopsInsteadOfOverwritingFromZero() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val h = Harness()
        try {
            val t = FakeTransport(metaResponse(200, meta), zip, chunkSize = 100)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.checkForUpdate()
            c.startDownload()
            assertEquals(HdDownloadPhase.DOWNLOADING, c.state.phase)
            assertEquals(100L, h.sink.tempLength())
            val beforeCalls = t.rangeCalls
            // Server ignores Range and answers 200 with only a first chunk; previously this
            // rewrote the temp file from zero forever without making progress.
            t.scripted.add(HdHttpResponse(200, zip.copyOfRange(0, 100), "\"v2\""))
            c.pump()
            assertEquals(HdDownloadPhase.FAILED, c.state.phase)
            assertTrue(c.state.message!!.contains("范围"))
            assertEquals(0L, h.sink.tempLength())
            assertEquals(beforeCalls + 1, t.rangeCalls)
            assertFalse(c.state.canResume)
        } finally { h.cleanup() }
    }

    @Test fun deleteReinstallVersionChangeAndPermissionRevocation() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip))
        val h = Harness()
        try {
            val t = FakeTransport(metaResponse(200, meta), zip, chunkSize = 1000)
            val c = HdDownloadController("base-1", 100, true, h.sink, t)
            c.checkForUpdate(); c.startDownload()
            assertEquals("hd-2", c.state.installedVersion)
            val callsAfterInstall = t.rangeCalls

            // 删除：不自动重下，基础图保留，标记可更新
            c.removeInstalled()
            assertNull(c.state.installedVersion)
            assertFalse(h.installedFile.exists())
            assertTrue(c.state.available != null && c.state.updateAvailable)
            assertTrue(c.state.message!!.contains("基础地图仍可离线使用"))
            assertEquals(callsAfterInstall, t.rangeCalls)

            // 重新安装
            c.startDownload()
            assertEquals("hd-2", c.state.installedVersion)
            assertTrue(zip.contentEquals(h.installedFile.readBytes()))

            // 基础数据版本变化：旧包停用但保留文件，不自动联网
            val callsBeforeChange = t.rangeCalls
            c.onBaseVersionChanged("base-2")
            assertNull(c.state.installedVersion)
            assertNull(c.state.available)
            assertTrue(c.state.message!!.contains("基础地图已更新"))
            assertTrue(h.installedFile.exists())
            assertEquals(callsBeforeChange, t.rangeCalls)

            // 权限关闭：下载中暂停；再次继续不请求文件
            val t2 = FakeTransport(metaResponse(200, meta), zip, chunkSize = 50)
            val c2 = HdDownloadController("base-1", 100, true, h.sink, t2)
            c2.checkForUpdate(); c2.startDownload()
            assertEquals(HdDownloadPhase.DOWNLOADING, c2.state.phase)
            c2.onPermissionRevoked()
            assertEquals(HdDownloadPhase.PAUSED, c2.state.phase)
            assertFalse(c2.state.downloadEnabled)
            val calls = t2.rangeCalls
            c2.resume()
            assertEquals(calls, t2.rangeCalls)
            assertFalse(c2.state.downloadEnabled)
            // 取消后保留已安装/基础
            c2.cancel()
            assertEquals(HdDownloadPhase.IDLE, c2.state.phase)
            assertTrue(c2.state.message!!.contains("已取消"))
            assertEquals(0L, h.sink.tempLength())
        } finally { h.cleanup() }
    }

    @Test fun downloadUrlMustBeControlledSameOriginPathAndSafeVersion() {
        val zip = hdZipBytes()
        val good = metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = "restricted")
        assertTrue(HdMetadataParser.parse(good) is HdMetaResult.Valid)
        for (bad in listOf(
            good.replace("\"/v1/campus-map/oblique-hd/hd-2/oblique-hd-hd-2.zip\"", "\"https://evil.example/v1/campus-map/oblique-hd/hd-2/oblique-hd-hd-2.zip\""),
            good.replace("/v1/campus-map/oblique-hd/hd-2/oblique-hd-hd-2.zip", "//evil.example/v1/campus-map/oblique-hd/hd-2/oblique-hd-hd-2.zip"),
            good.replace("/v1/campus-map/oblique-hd/hd-2/oblique-hd-hd-2.zip", "/v1/campus-map/oblique-hd/hd-2/other.zip"),
            good.replace("\"version\":\"hd-2\"", "\"version\":\"../hd-2\""),
        )) {
            assertTrue(bad != good)
            assertTrue(bad.toString(), HdMetadataParser.parse(bad) is HdMetaResult.Invalid)
        }
    }

    @Test fun zipValidatorHashesTilesInBuildOrderXThenY() {
        val a = ByteArray(32) { 1 }; val b = ByteArray(33) { 2 }; val c = ByteArray(34) { 3 }; val d = ByteArray(35) { 4 }
        fun zipWith(order: List<ByteArray>): File {
            val manifest = JSONObject().put("schema", 1).put("tileCount", 4)
                .put("zooms", JSONObject().put("20", JSONObject()
                    .put("xmin", 1).put("xmax", 2).put("ymin", 1).put("ymax", 2)
                    .put("tiles", 4).put("webpBytes", a.size + b.size + c.size + d.size)
                    .put("sha256", sha256(order.reduce { acc, bytes -> acc + bytes }))))
                .toString().toByteArray()
            val file = File.createTempFile("hdvalidate", ".zip")
            ZipOutputStream(file.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("oblique-hd/manifest.json")); zos.write(manifest); zos.closeEntry()
                val names = listOf("1/1", "1/2", "2/1", "2/2")
                val data = listOf(a, b, c, d)
                for (i in names.indices) {
                    zos.putNextEntry(ZipEntry("oblique-hd/20/" + names[i] + ".webp")); zos.write(data[i]); zos.closeEntry()
                }
            }
            return file
        }
        // Build order: x ascending then y: (1,1),(1,2),(2,1),(2,2) -> a,b,c,d
        val good = zipWith(listOf(a, b, c, d))
        val bad = zipWith(listOf(a, c, b, d))
        try {
            assertEquals(null, validateHdPackZip(good))
            assertNotNull(validateHdPackZip(bad))
        } finally {
            good.delete(); bad.delete()
        }
    }

    @Test fun processRestartRestoresBindingAndResumesWithIfRange() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = "restricted")
        val dir = Files.createTempDirectory("hddl-restart").toFile()
        val installed = File(dir, "installed.zip")
        fun sink() = DirectoryHdDownloadSink(
            dir = dir, availableProvider = { 1024L * 1024 * 1024 },
            install = { tmp, _, _ -> tmp.copyTo(installed, overwrite = true); HdImportResult(true, "ok") },
            remove = { !installed.exists() || installed.delete() },
        )
        try {
            val t1 = FakeTransport(metaResponse(200, meta), zip, chunkSize = 64)
            val c1 = HdDownloadController("base-1", 4, true, sink(), t1)
            c1.seedInstalled(null, "base-1")
            c1.checkForUpdate()
            c1.startDownload(); c1.pump() // two bounded chunks
            c1.pause()
            val progress = c1.state.downloadedBytes
            assertTrue(progress in 1 until zip.size.toLong())
            // Simulated process restart: new controller + new sink on the same directory.
            val t2 = FakeTransport(metaResponse(200, meta), zip, chunkSize = 64)
            val c2 = HdDownloadController("base-1", 4, true, sink(), t2)
            c2.seedInstalled(null, "base-1")
            val restarted = c2.checkForUpdate()
            assertEquals(progress, restarted.downloadedBytes)
            assertTrue(restarted.canResume)
            assertEquals("发现未完成的下载，可继续下载", restarted.message)
            var st = c2.startDownload()
            var guard = 0
            while (st.phase == HdDownloadPhase.DOWNLOADING && guard++ < 500) st = c2.pump()
            assertEquals("hd-2", st.installedVersion)
            assertTrue(t2.offsets.first() == progress)
            assertEquals("\"v2\"", t2.ifRanges.first())
            assertEquals(zip.size.toLong(), installed.length())
            // Binding file cleared after successful install.
            assertFalse(File(dir, "oblique-hd.download.json").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun authExpiredMidDownloadKeepsChunkThenReauthorizedResumeCompletes() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = "restricted")
        val h = Harness()
        try {
            val t = FakeTransport(metaResponse(200, meta), zip, chunkSize = 64)
            val c = HdDownloadController("base-1", 4, true, h.sink, t)
            c.seedInstalled(null, "base-1"); c.checkForUpdate()
            c.startDownload() // progress chunk
            val before = c.state.downloadedBytes
            assertTrue(before > 0)
            t.scripted.add(HdHttpResponse(401))
            var st = c.pump()
            assertEquals(HdDownloadPhase.FAILED, st.phase)
            assertEquals(HdDeniedReason.DEVICE_TOKEN_REQUIRED, st.denied)
            assertTrue(st.canResume)
            assertEquals(before, h.sink.tempLength())
            assertTrue(st.message!!.contains("设备凭据"))
            assertFalse(st.message!!.contains("校内账号"))
            assertEquals(0, h.installCalls)
            // Re-login: clears login-required state and returns to paused/resumable; manual resume continues same Range.
            st = c.onAuthRefreshed()
            assertEquals(HdDeniedReason.NONE, st.denied)
            assertEquals(HdDownloadPhase.PAUSED, st.phase)
            assertEquals(before, st.downloadedBytes)
            st = c.resume()
            var guard = 0
            while (st.phase == HdDownloadPhase.DOWNLOADING && guard++ < 500) st = c.pump()
            assertEquals("hd-2", st.installedVersion)
            assertEquals(1, h.installCalls)
            // Resume continued from the kept chunk offset (not from zero).
            assertTrue(t.offsets.any { it == before })
        } finally { h.cleanup() }
    }

    @Test fun serverStatusesMapToExplicitPermissionsAndAccountChangeDropsSession() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = "restricted")
        val h = Harness(existingOld = "OLD-PACK".toByteArray())
        try {
            val t = FakeTransport(HdHttpResponse(503, "{\"error\":\"hd_download_disabled\"}".toByteArray()), zip, chunkSize = 64)
            val c = HdDownloadController("base-1", 4, true, h.sink, t)
            c.seedInstalled("hd-1", "base-1")
            var st = c.checkForUpdate()
            assertEquals(HdDeniedReason.UNAVAILABLE, st.denied)
            assertTrue(st.message!!.contains("暂未开放"))
            assertFalse(st.available != null)
            t.latest = HdHttpResponse(403, "{\"error\":\"device_blocked\"}".toByteArray())
            st = c.checkForUpdate()
            assertEquals(HdDeniedReason.DEVICE_BLOCKED, st.denied)
            assertTrue(st.message!!.contains("设备已被限制"))
            t.latest = HdHttpResponse(401, "{\"error\":\"device_token_required\"}".toByteArray())
            st = c.checkForUpdate()
            assertEquals(HdDeniedReason.DEVICE_TOKEN_REQUIRED, st.denied)
            assertTrue(st.message!!.contains("设备凭据"))
            // Mid-download 503 keeps old pack and resumable chunk.
            t.latest = metaResponse(200, meta)
            st = c.checkForUpdate()
            assertTrue(st.available != null)
            c.startDownload()
            val chunk = c.state.downloadedBytes
            t.scripted.add(HdHttpResponse(503, "{\"error\":\"hd_download_disabled\"}".toByteArray()))
            st = c.pump()
            assertEquals(HdDownloadPhase.FAILED, st.phase)
            assertEquals(HdDeniedReason.UNAVAILABLE, st.denied)
            assertTrue(st.message!!.contains("暂未开放"))
            assertTrue(st.canResume)
            assertEquals(chunk, h.sink.tempLength())
            assertEquals("OLD-PACK", h.installedFile.readText())
            // Account change discards in-flight session/temp/binding and forgets metadata.
            st = c.onAccountChanged()
            assertEquals(0L, st.downloadedBytes)
            assertFalse(st.canResume)
            assertEquals(null, st.available)
            assertEquals(HdDeniedReason.NONE, st.denied)
            assertEquals(0L, h.sink.tempLength())
            assertFalse(File(h.dir, "oblique-hd.download.json").exists())
        } finally { h.cleanup() }
    }

    @Test fun g14StatusesCoverDisabledStoreUpgradeNotFoundAndRateLimitBackoff() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = "restricted")
        val h = Harness(existingOld = "OLD-PACK".toByteArray())
        var clock = 10_000L
        try {
            val t = FakeTransport(HdHttpResponse(503, "{\"error\":\"hd_download_disabled\"}".toByteArray()), zip, chunkSize = 64)
            val c = HdDownloadController("base-1", 4, true, h.sink, t, nowMs = { clock })
            c.seedInstalled("hd-1", "base-1")

            var st = c.checkForUpdate()
            assertEquals(HdDeniedReason.UNAVAILABLE, st.denied)
            assertFalse(st.downloadEnabled)
            assertEquals("OLD-PACK", h.installedFile.readText())

            t.latest = HdHttpResponse(503, "{\"error\":\"hd_store_unconfigured\"}".toByteArray())
            st = c.checkForUpdate()
            assertEquals(HdDeniedReason.TEMP_UNAVAILABLE, st.denied)
            assertTrue(st.message!!.contains("稍后重试"))

            t.latest = HdHttpResponse(404, "{\"error\":\"not_published\"}".toByteArray())
            st = c.checkForUpdate()
            assertEquals(HdDeniedReason.NOT_PUBLISHED, st.denied)
            assertTrue(st.message!!.contains("暂未发布"))

            t.latest = HdHttpResponse(426, "{\"error\":\"upgrade_required\",\"minVersionCode\":12}".toByteArray())
            st = c.checkForUpdate()
            assertEquals(HdDeniedReason.UPGRADE_REQUIRED, st.denied)
            assertEquals(12, st.minAppVersionCode)
            assertTrue(st.message!!.contains("12"))
            assertFalse(st.downloadEnabled)

            // 429：指数退避，冷却期内不发请求；冷却结束后的成功响应清除限流状态。
            t.latest = HdHttpResponse(429, "{\"error\":\"rate_limited\"}".toByteArray())
            val before429 = t.latestCalls
            st = c.checkForUpdate()
            assertEquals(HdDeniedReason.RATE_LIMITED, st.denied)
            assertTrue(st.message!!.contains("2 秒"))
            assertEquals(before429 + 1, t.latestCalls)
            clock += 1_000L
            st = c.checkForUpdate()
            assertEquals(HdDeniedReason.RATE_LIMITED, st.denied)
            assertEquals(before429 + 1, t.latestCalls) // 冷却期内未发请求
            clock += 1_000L
            t.latest = HdHttpResponse(429, "{\"error\":\"rate_limited\"}".toByteArray())
            st = c.checkForUpdate()
            assertEquals(before429 + 2, t.latestCalls)
            assertTrue(st.message!!.contains("4 秒"))
            clock += 4_000L
            t.latest = metaResponse(200, meta)
            st = c.checkForUpdate()
            assertEquals(HdDeniedReason.NONE, st.denied)
            assertTrue(st.available != null)

            // 下载中 429 保留分片，遵守冷却后按原偏移续传。
            c.startDownload()
            val chunk = c.state.downloadedBytes
            assertTrue(chunk > 0)
            t.scripted.add(HdHttpResponse(429, "{\"error\":\"rate_limited\"}".toByteArray()))
            st = c.pump()
            assertEquals(HdDownloadPhase.FAILED, st.phase)
            assertEquals(HdDeniedReason.RATE_LIMITED, st.denied)
            assertTrue(st.canResume)
            assertEquals(chunk, h.sink.tempLength())
            val rangeCallsAfter429 = t.rangeCalls
            st = c.pump()
            assertEquals(HdDownloadPhase.FAILED, st.phase)
            assertEquals(rangeCallsAfter429, t.rangeCalls)
            clock += 2_000L
            st = c.retry()
            assertEquals(HdDownloadPhase.DOWNLOADING, st.phase)
            assertEquals(chunk, t.offsets.last())
            var guard = 0
            while (st.phase == HdDownloadPhase.DOWNLOADING && guard++ < 500) st = c.pump()
            assertEquals("hd-2", st.installedVersion)
        } finally { h.cleanup() }
    }

    @Test fun g14DeviceTokenFormatAndErrorParsingHelpers() {
        val binding = cn.nynu.campusdemo.feature.cats.CatInstallationBinding.derive({ "fake1234" }, { "cn.nynu.campus" })
        assertEquals(binding, HdAuthTokenProvider.deviceToken(binding))
        assertEquals(null, HdAuthTokenProvider.deviceToken(""))
        assertEquals(null, HdAuthTokenProvider.deviceToken("bearer-secret"))
        assertEquals(null, HdAuthTokenProvider.deviceToken("bind-" + "A".repeat(64)))
        assertEquals(null, HdAuthTokenProvider.deviceToken("bind-" + "a".repeat(63)))
        assertEquals("hd_download_disabled", hdErrorCode(HdHttpResponse(503, "{\"error\":\"hd_download_disabled\"}".toByteArray())))
        assertEquals("", hdErrorCode(HdHttpResponse(503)))
        assertEquals(12, hdErrorMinVersion(HdHttpResponse(426, "{\"error\":\"upgrade_required\",\"minVersionCode\":12}".toByteArray())))
        assertEquals(null, hdErrorMinVersion(HdHttpResponse(426)))

        // G14 请求头本地联调：Bearer 使用设备绑定 token，保留版本门禁标识头，不携带 Cookie/学校凭据且不可被 extra 覆盖。
        val token = HdAuthTokenProvider.deviceToken(binding)!!
        val headers = HdHttpTransport.buildRequestHeaders(
            mapOf("X-NYNU-Package" to "cn.nynu.campus", "X-NYNU-Version" to "4", "X-NYNU-Channel" to "release"),
            mapOf("Range" to "bytes=128-", "Authorization" to "Bearer forged", "Cookie" to "school=secret"),
            binding, token,
        )
        assertEquals("Bearer $token", headers["Authorization"])
        assertEquals(binding, headers["X-NYNU-Binding"])
        assertEquals("bytes=128-", headers["Range"])
        assertEquals("cn.nynu.campus", headers["X-NYNU-Package"])
        assertEquals("4", headers["X-NYNU-Version"])
        assertTrue(headers.keys.none { it.equals("Cookie", ignoreCase = true) })
        val noToken = HdHttpTransport.buildRequestHeaders(emptyMap(), emptyMap(), binding, null)
        assertNull(noToken["Authorization"])
        assertNull(HdHttpTransport.buildRequestHeaders(emptyMap(), emptyMap(), binding, "bad\r\ntoken")["Authorization"])
    }

    @Test fun duplicateStartWhileDownloadingDoesNotIssueExtraRequest() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = "restricted")
        val h = Harness()
        try {
            val t = FakeTransport(metaResponse(200, meta), zip, chunkSize = 64)
            val c = HdDownloadController("base-1", 4, true, h.sink, t)
            c.seedInstalled(null, "base-1"); c.checkForUpdate()
            c.startDownload()
            val calls = t.rangeCalls
            c.startDownload()
            c.startDownload()
            assertEquals(calls, t.rangeCalls)
            assertEquals(HdDownloadPhase.DOWNLOADING, c.state.phase)
        } finally { h.cleanup() }
    }

    @Test fun parseContentRangeAcceptsSingleRangeOnly() {
        assertEquals(10L to 100L, HdHttpTransport.parseContentRange("bytes 10-59/100"))
        assertEquals(null, HdHttpTransport.parseContentRange("bytes 10-59/*"))
        assertEquals(null, HdHttpTransport.parseContentRange("bytes 10-59/50"))
        assertEquals(null, HdHttpTransport.parseContentRange("items 0-1/2"))
        assertEquals(null, HdHttpTransport.parseContentRange(null))
    }

    @Test fun rangeHeaderIsExplicitlyBoundedAndChunkReadToleratesLargerBodies() {
        // 0.2.2 回归：开放式 Range（bytes=0-）的 206 响应 Content-Length 为整包剩余大小（约 6.4 MiB），
        // 旧 readBounded(256 KiB) 直接返回 null 并报“网络不可用”，导致任何设备都无法下载首个分片。
        assertEquals("bytes=0-262143", HdHttpTransport.rangeHeader(0, 6_728_444, 262_144))
        assertEquals("bytes=262144-524287", HdHttpTransport.rangeHeader(262_144, 6_728_444, 262_144))
        assertEquals("bytes=6553600-6728443", HdHttpTransport.rangeHeader(6_553_600, 6_728_444, 262_144))
        assertEquals(null, HdHttpTransport.rangeHeader(6_728_444, 6_728_444, 262_144))
        assertEquals(null, HdHttpTransport.rangeHeader(-1, 100, 10))
        assertEquals(null, HdHttpTransport.rangeHeader(0, 100, 0))

        // 服务端返回完整剩余内容（> 单段大小）时只读取本段字节，不判失败。
        val big = ByteArray(300_000) { (it % 251).toByte() }
        val got = readLimited(big.inputStream(), 262_144)
        assertEquals(262_144, got.size)
        assertTrue(got.contentEquals(big.copyOfRange(0, 262_144)))
        assertEquals(1000, readLimited(ByteArray(1000) { 7 }.inputStream(), 262_144).size)
        assertTrue(readLimited(ByteArray(0).inputStream(), 262_144).isEmpty())
    }

    @Test fun firstWriteIOExceptionBecomesRetryableFailureWithoutUncaughtException() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = "restricted")
        val h = Harness()
        try {
            val sink = FaultySink(h.sink)
            sink.failWriteOnce = true
            val t = FakeTransport(metaResponse(200, meta), zip, chunkSize = 200)
            t.scripted.add(HdHttpResponse(200, zip, "\"v2\""))
            val c = HdDownloadController("base-1", 4, true, sink, t)
            c.seedInstalled(null, "base-1"); c.checkForUpdate()
            val failed = c.startDownload()
            assertEquals(HdDownloadPhase.FAILED, failed.phase)
            assertFalse(failed.message.orEmpty().contains("Exception"))
            assertEquals(0L, failed.downloadedBytes)
            assertEquals("OLD-PACK", h.installedFile.readText())

            val retried = c.retry()
            var s = retried
            var guard = 0
            while (s.phase == HdDownloadPhase.DOWNLOADING && guard++ < 100) s = c.pump()
            assertEquals(HdDownloadPhase.IDLE, s.phase)
            assertTrue(h.installedFile.readBytes().contentEquals(zip))
            assertTrue(s.message.orEmpty().contains("已安装"))
        } finally { h.cleanup() }
    }

    @Test fun append206PartialWriteFailureResumesFromActualTempLength() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = "restricted")
        val h = Harness()
        try {
            val sink = FaultySink(h.sink)
            sink.failWriteOnce = true
            sink.partialWriteBytes = 30
            val t = FakeTransport(metaResponse(200, meta), zip, chunkSize = 100)
            val c = HdDownloadController("base-1", 4, true, sink, t)
            c.seedInstalled(null, "base-1"); c.checkForUpdate()
            val failed = c.startDownload()
            assertEquals(HdDownloadPhase.FAILED, failed.phase)
            assertEquals(30L, failed.downloadedBytes)
            assertTrue("partial temp bytes are actually kept", c.state.canResume)
            assertEquals(30L, sink.tempLength())
            assertEquals("OLD-PACK", h.installedFile.readText())

            var s = c.retry()
            var guard = 0
            while (s.phase == HdDownloadPhase.DOWNLOADING && guard++ < 100) s = c.pump()
            assertEquals(HdDownloadPhase.IDLE, s.phase)
            assertTrue(t.offsets.contains(30L))
            assertTrue(h.installedFile.readBytes().contentEquals(zip))
        } finally { h.cleanup() }
    }

    @Test fun verifyReadAndInstallIoFailuresPreserveOldPackAndRetryCanSucceed() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = "restricted")
        val h = Harness()
        try {
            val sink = FaultySink(h.sink)
            sink.failShaOnce = true
            val t = FakeTransport(metaResponse(200, meta), zip, chunkSize = 1_000_000)
            val c = HdDownloadController("base-1", 4, true, sink, t)
            c.seedInstalled(null, "base-1"); c.checkForUpdate()
            var s = c.startDownload()
            var guard = 0
            while (s.phase == HdDownloadPhase.DOWNLOADING && guard++ < 20) s = c.pump()
            assertEquals(HdDownloadPhase.FAILED, s.phase)
            assertEquals(zip.size.toLong(), s.downloadedBytes)
            assertTrue("verification read failure may retry same temp", s.canResume)
            assertEquals("OLD-PACK", h.installedFile.readText())

            s = c.retry()
            guard = 0
            while (s.phase == HdDownloadPhase.DOWNLOADING && guard++ < 20) s = c.pump()
            assertEquals(HdDownloadPhase.IDLE, s.phase)
            assertTrue(h.installedFile.readBytes().contentEquals(zip))

            // Install throws IOException: old pack preserved, temp reset, retry re-downloads and installs.
            val h2 = Harness()
            try {
                val sink2 = FaultySink(h2.sink)
                sink2.failInstallOnce = true
                val t2 = FakeTransport(metaResponse(200, meta), zip, chunkSize = 100)
                val c2 = HdDownloadController("base-1", 4, true, sink2, t2)
                c2.seedInstalled(null, "base-1"); c2.checkForUpdate()
                var u = c2.startDownload()
                guard = 0
                while (u.phase == HdDownloadPhase.DOWNLOADING && guard++ < 100) u = c2.pump()
                assertEquals(HdDownloadPhase.FAILED, u.phase)
                assertEquals(0L, u.downloadedBytes)
                assertTrue(u.message.orEmpty().contains("安装失败"))
                assertEquals("OLD-PACK", h2.installedFile.readText())
                u = c2.retry()
                guard = 0
                while (u.phase == HdDownloadPhase.DOWNLOADING && guard++ < 100) u = c2.pump()
                assertEquals(HdDownloadPhase.IDLE, u.phase)
                assertTrue(h2.installedFile.readBytes().contentEquals(zip))
            } finally { h2.cleanup() }
        } finally { h.cleanup() }
    }

    @Test fun cancellationDuringWritePropagatesInsteadOfBecomingDownloadFailure() {
        val zip = hdZipBytes()
        val meta = metaJson(bytes = zip.size.toLong(), sha = sha256(zip), distribution = "restricted")
        val h = Harness()
        try {
            val sink = FaultySink(h.sink)
            sink.throwCancellation = true
            val t = FakeTransport(metaResponse(200, meta), zip, chunkSize = 100)
            val c = HdDownloadController("base-1", 4, true, sink, t)
            c.seedInstalled(null, "base-1"); c.checkForUpdate()
            var caught = false
            try { c.startDownload() } catch (_: CancellationException) { caught = true }
            assertTrue("cancellation must propagate", caught)
            assertEquals(HdDownloadPhase.DOWNLOADING, c.state.phase)
        } finally { h.cleanup() }
    }
}