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
 * 基础校园地图包客户端测试：清单解析、ZIP 安全校验、私有目录原子安装/保留旧版本/删除，
 * 以及复用现有 [HdDownloadController] 状态机完成断点续传下载与安装的完整链路。
 * 只使用合成测试数据与本地模拟传输，不联网、不接触真实地图包。
 */
class CampusMapBaseTest {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun sha256(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun baseContent(version: String = "map-v1"): Map<String, ByteArray> {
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
            .put("schema", 1).put("kind", "nynu-45deg").put("tileCount", 2)
            .put("zooms", JSONObject().put("14", JSONObject()
                .put("xmin", 0).put("xmax", 1).put("ymin", 0).put("ymax", 0).put("tiles", 2)))
            .toString().toByteArray()
        val checksums = JSONObject()
        for ((name, bytes) in payload) checksums.put(name, sha256(bytes))
        val manifest = JSONObject()
            .put("schema", 1).put("version", version).put("demo", false)
            .put("builtAt", "2026-12-22T00:00:00Z").put("source", "合成测试数据")
            .put("buildings", org.json.JSONArray())
            .put("checksums", checksums)
            .toString().toByteArray()
        return payload + mapOf(
            "manifest.json" to manifest,
            "oblique/manifest.json" to oblique,
            "oblique/14/0/0.webp" to ByteArray(40) { (it + 1).toByte() },
            "oblique/14/1/0.webp" to ByteArray(50) { (it + 2).toByte() },
        )
    }

    private fun zipOf(entries: Map<String, ByteArray>, prefix: String = "campus-map/"): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(prefix + name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun baseZip(version: String = "map-v1"): ByteArray = zipOf(baseContent(version))

    private fun baseMetaJson(
        version: String = "2026.12.22",
        bytes: Long,
        sha: String,
        kind: String = BASE_PACK_KIND,
        distribution: String? = "restricted",
        downloadUrl: String = "/v1/campus-map/base/$version/campus-map-base-$version.zip",
    ): String {
        val o = JSONObject()
            .put("schema", 1).put("kind", kind).put("version", version).put("schemaVersion", 1)
            .put("requires", "none").put("minAppVersionCode", 5)
            .put("file", "campus-map-base-$version.zip").put("bytes", bytes).put("sha256", sha)
            .put("builtAt", "2026-12-22T00:00:00Z").put("publishedAt", "2026-12-22T01:00:00Z")
            .put("notes", "测试基础地图").put("downloadUrl", downloadUrl)
        if (distribution != null) o.put("distribution", distribution)
        return o.toString()
    }

    private class FakeBaseTransport(
        var latest: HdHttpResponse,
        var payload: ByteArray,
        val chunkSize: Int = 1024,
        var etag: String? = "\"base-v1\"",
    ) : HdDownloadTransport {
        var latestCalls = 0
        var rangeCalls = 0
        override fun fetchLatest(ifNoneMatch: String?): HdHttpResponse {
            latestCalls++
            return latest
        }
        override fun fetchRange(version: String, file: String, offset: Long, ifRange: String?, totalBytes: Long): HdHttpResponse {
            rangeCalls++
            if (offset >= payload.size) return HdHttpResponse(416)
            val end = minOf(payload.size.toLong(), offset + chunkSize).toInt()
            return HdHttpResponse(
                206, payload.copyOfRange(offset.toInt(), end), etag,
                contentRangeStart = offset, contentRangeTotal = payload.size.toLong(),
            )
        }
    }

    private class BaseFlow(
        val filesDir: File = Files.createTempDirectory("baseflow").toFile(),
    ) {
        val store = BaseMapStore(filesDir)
        val baseDir = File(filesDir, "campus-map/base")
        val sink = DirectoryHdDownloadSink(
            dir = baseDir,
            availableProvider = { 1024L * 1024 * 1024 },
            validate = { validateBasePackZip(it) },
            install = { tmp, meta ->
                val r = store.installValidated(tmp, meta.version, meta.bytes, meta.sha256)
                HdImportResult(r.ok, r.message)
            },
            remove = { store.removeInstalled() },
            tempName = "base.download.tmp",
            bindingName = "base.download.json",
        )
        fun controller(transport: HdDownloadTransport, appVersion: Int = 5): HdDownloadController =
            HdDownloadController(
                baseVersion = BaseMapController.BASE_BASE_VERSION,
                appVersionCode = appVersion,
                permissionGranted = true,
                sink = sink,
                transport = transport,
                parseMeta = BaseMetadataParser::parse,
            ).also { it.seedInstalled(store.installed()?.version, BaseMapController.BASE_BASE_VERSION, store.installed()?.sha256) }

        fun cleanup() = filesDir.deleteRecursively()
    }

    private fun drive(c: HdDownloadController): HdDownloadState {
        var s = c.startDownload()
        var guard = 0
        while (s.phase == HdDownloadPhase.DOWNLOADING && guard++ < 500) s = c.pump()
        return s
    }

    @Test fun baseMetadataParserValidatesContractAndRejectsUnsafeValues() {
        val payload = baseZip()
        val sha = sha256(payload)
        val good = BaseMetadataParser.parse(baseMetaJson(bytes = payload.size.toLong(), sha = sha))
        assertTrue(good is HdMetaResult.Valid)
        val meta = (good as HdMetaResult.Valid).meta
        assertEquals("2026.12.22", meta.version)
        assertEquals("base", meta.baseVersion)
        assertEquals(sha, meta.sha256)
        assertEquals("/v1/campus-map/base/2026.12.22/campus-map-base-2026.12.22.zip", meta.downloadUrl)

        // Wrong kind / wrong host / missing distribution / non-restricted distribution.
        assertTrue(BaseMetadataParser.parse(baseMetaJson(bytes = 1, sha = sha, kind = "nynu-45deg-hd-pack")) is HdMetaResult.Invalid)
        assertTrue(BaseMetadataParser.parse(baseMetaJson(bytes = 1, sha = sha, downloadUrl = "https://evil.example/x.zip")) is HdMetaResult.Invalid)
        assertTrue(BaseMetadataParser.parse(baseMetaJson(bytes = 1, sha = sha, downloadUrl = "/v1/campus-map/base/other/x.zip")) is HdMetaResult.Invalid)
        assertTrue(BaseMetadataParser.parse(baseMetaJson(bytes = 1, sha = sha, distribution = null)) is HdMetaResult.Disabled)
        assertTrue(BaseMetadataParser.parse(baseMetaJson(bytes = 1, sha = sha, distribution = "public")) is HdMetaResult.Disabled)
        assertTrue(BaseMetadataParser.parse("not json") is HdMetaResult.Invalid)
    }

    @Test fun zipValidationAcceptsCompletePackAndRejectsDemoTamperTraversalAndMissingFiles() {
        val good = File(Files.createTempDirectory("bz").toFile(), "base.zip").apply { writeBytes(baseZip()) }
        assertNull(validateBasePackZip(good))

        // demo=true synthetic sample is never accepted as a formal base pack.
        val demo = baseContent().toMutableMap()
        val manifest = JSONObject(String(demo.getValue("manifest.json"), Charsets.UTF_8)).put("demo", true)
        demo["manifest.json"] = manifest.toString().toByteArray()
        val demoFile = File(good.parentFile, "demo.zip").apply { writeBytes(zipOf(demo)) }
        assertEquals("地图包为合成样例，不能作为正式校园地图", validateBasePackZip(demoFile))

        // Tampered file content fails SHA-256.
        val tampered = baseContent().toMutableMap()
        tampered["outdoor.json"] = """{"bounds":[1,2]}""".toByteArray()
        val tamperedFile = File(good.parentFile, "tampered.zip").apply { writeBytes(zipOf(tampered)) }
        assertTrue(validateBasePackZip(tamperedFile)!!.contains("校验失败"))

        // Missing required file.
        val missing = baseContent().toMutableMap().also { it.remove("navigation-v2.json") }
        val missingFile = File(good.parentFile, "missing.zip").apply { writeBytes(zipOf(missing)) }
        assertTrue(validateBasePackZip(missingFile)!!.contains("缺少必需文件"))

        // Missing oblique tile.
        val noTile = baseContent().toMutableMap().also { it.remove("oblique/14/1/0.webp") }
        val noTileFile = File(good.parentFile, "notile.zip").apply { writeBytes(zipOf(noTile)) }
        assertTrue(validateBasePackZip(noTileFile)!!.contains("45° 实景底图不完整"))

        // Path traversal zip entry is rejected before extraction.
        val bad = baseContent().toMutableMap()
        val traversal = File(good.parentFile, "traversal.zip").apply {
            writeBytes(zipOf(bad + mapOf("../evil.txt" to "x".toByteArray())))
        }
        assertEquals("地图包包含不安全的路径", validateBasePackZip(traversal))
    }

    @Test fun reusedControllerDownloadsResumesVerifiesAndAtomicallyInstallsBasePack() {
        val flow = BaseFlow()
        try {
            val payload = baseZip()
            val sha = sha256(payload)
            val metaJson = baseMetaJson(bytes = payload.size.toLong(), sha = sha)
            val transport = FakeBaseTransport(HdHttpResponse(200, metaJson.toByteArray(), "\"meta-1\""), payload, chunkSize = 700)
            val c = flow.controller(transport)
            assertEquals(HdDownloadPhase.IDLE, c.state.phase)
            c.checkForUpdate()
            assertTrue(c.state.updateAvailable)
            assertEquals("2026.12.22", c.state.available?.version)
            // Simulate an interrupted download: first chunk written, then paused, then resumed.
            var s = c.startDownload()
            assertEquals(HdDownloadPhase.DOWNLOADING, s.phase)
            assertTrue(flow.sink.tempLength() > 0L)
            c.pause()
            val before = flow.sink.tempLength()
            assertTrue(before > 0L && before < payload.size)
            s = c.resume()
            var guard = 0
            while (s.phase == HdDownloadPhase.DOWNLOADING && guard++ < 200) s = c.pump()
            assertEquals(HdDownloadPhase.IDLE, s.phase)
            assertEquals("2026.12.22", s.installedVersion)
            assertEquals(false, s.updateAvailable)
            // Range requests resumed from the saved offset (not restarted from zero).
            assertTrue(transport.rangeCalls >= 2)

            val installed = flow.store.installed()
            assertNotNull(installed)
            assertEquals("2026.12.22", installed!!.version)
            assertEquals(sha, installed.sha256)
            assertEquals("map-v1", installed.mapVersion)
            assertFalse(installed.mapDir.canonicalPath.contains(".."))
            assertTrue(File(installed.mapDir, "outdoor.json").isFile)
            assertTrue(File(installed.mapDir, "oblique/14/1/0.webp").isFile)
            // Temporary download artifacts are gone after install; installed data remains in private filesDir.
            assertFalse(File(flow.baseDir, "base.download.tmp").exists())
            assertTrue(installed.dir.path.startsWith(File(flow.filesDir, "campus-map/base/versions").path))
        } finally {
            flow.cleanup()
        }
    }

    @Test fun hdBaseVersionUsesReleaseVersionInsteadOfManifestDataVersion() {
        val flow = BaseFlow()
        try {
            val payload = baseZip()
            val tmp = File(flow.filesDir, "base.zip").apply { writeBytes(payload) }
            assertTrue(flow.store.installValidated(tmp, "2026.12.22", tmp.length(), sha256(payload)).ok)
            val installed = flow.store.installed()
            assertNotNull(installed)
            // 发布版本（current.json）与地图内层数据构建版本（manifest.json）不同；
            // 高清清单 baseVersion 对齐的是发布版本，必须用它比较/重建加载器。
            assertEquals("2026.12.22", installed!!.version)
            assertEquals("map-v1", installed.mapVersion)
            assertEquals("2026.12.22", hdBaseVersion(installed.version, installed.mapVersion))
            // 未安装基础包（开发样例）时回退到内层数据版本。
            assertEquals("map-v1", hdBaseVersion(null, "map-v1"))
            assertEquals("map-v1", hdBaseVersion("  ", "map-v1"))
        } finally {
            flow.cleanup()
        }
    }

    @Test fun failedUpdateOrCorruptPackKeepsInstalledVersionAndRetainsOldData() {
        val flow = BaseFlow()
        try {
            // Install v1.
            val payload1 = baseZip("map-v1")
            val transport1 = FakeBaseTransport(
                HdHttpResponse(200, baseMetaJson("2026.12.22", payload1.size.toLong(), sha256(payload1)).toByteArray(), "\"m1\""),
                payload1, chunkSize = 2000,
            )
            val c1 = flow.controller(transport1)
            c1.checkForUpdate()
            drive(c1)
            val old = flow.store.installed()
            assertNotNull(old)
            assertEquals("2026.12.22", old!!.version)
            val oldOutdoor = File(old.mapDir, "outdoor.json").readBytes()

            // Publish v2 but return corrupted bytes (SHA mismatch): download fails, old stays current.
            val payload2 = baseZip("map-v2")
            val badPayload = payload2.copyOf().also { it[10] = (it[10] + 1).toByte() }
            val meta2 = baseMetaJson("2026.12.30", payload2.size.toLong(), sha256(payload2))
            val transport2 = FakeBaseTransport(HdHttpResponse(200, meta2.toByteArray(), "\"m2\""), badPayload, chunkSize = 2000)
            val c2 = flow.controller(transport2)
            c2.checkForUpdate()
            assertEquals("2026.12.30", c2.state.available?.version)
            assertTrue(c2.state.updateAvailable)
            val failed = drive(c2)
            assertEquals(HdDownloadPhase.FAILED, failed.phase)
            assertTrue(failed.message!!.contains("校验失败"))
            assertEquals("2026.12.22", flow.store.installed()?.version)
            assertTrue(File(old.mapDir, "outdoor.json").readBytes().contentEquals(oldOutdoor))
            assertFalse(File(flow.baseDir, "base.download.tmp").exists())

            // Install failure after download also keeps the old pointer.
            val flow2 = BaseFlow()
            try {
                val store2 = flow2.store
                val tmpV1 = File(flow2.filesDir, "v1.zip").apply { writeBytes(payload1) }
                val r1 = store2.installValidated(tmpV1, "2026.12.22", tmpV1.length(), sha256(payload1))
                assertTrue(r1.ok)
                val badZip = File(flow2.filesDir, "bad.zip").apply { writeBytes(zipOf(baseContent().toMutableMap().also { it.remove("outdoor.json") })) }
                val r2 = store2.installValidated(badZip, "2026.12.30", badZip.length(), sha256(badZip.readBytes()))
                assertFalse(r2.ok)
                assertEquals("2026.12.22", store2.installed()?.version)
            } finally {
                flow2.cleanup()
            }
        } finally {
            flow.cleanup()
        }
    }

    @Test fun deleteBaseRemovesOnlyBaseMapDataAndKeepsUnrelatedFiles() {
        val flow = BaseFlow()
        try {
            val payload = baseZip()
            val tmp = File(flow.filesDir, "base.zip").apply { writeBytes(payload) }
            assertTrue(flow.store.installValidated(tmp, "2026.12.22", tmp.length(), sha256(payload)).ok)
            val sentinel = File(flow.filesDir, "unrelated-user-data.txt").apply { writeText("keep") }
            val hdSentinel = File(flow.filesDir, "campus-map/oblique-hd.zip").apply { parentFile.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }

            val c = flow.controller(FakeBaseTransport(HdHttpResponse(404), ByteArray(0)))
            c.removeInstalled()
            assertNull(flow.store.installed())
            assertFalse(File(flow.baseDir, "versions").exists())
            assertTrue(sentinel.isFile && sentinel.readText() == "keep")
            assertTrue(hdSentinel.isFile)
        } finally {
            flow.cleanup()
        }
    }

    @Test fun failureTextsAreUserReadableWithoutTechnicalDetails() {
        val states = listOf(
            BaseMapUiState(denied = HdDeniedReason.UNAVAILABLE),
            BaseMapUiState(denied = HdDeniedReason.TEMP_UNAVAILABLE),
            BaseMapUiState(denied = HdDeniedReason.RATE_LIMITED),
            BaseMapUiState(denied = HdDeniedReason.UPGRADE_REQUIRED),
            BaseMapUiState(denied = HdDeniedReason.DEVICE_BLOCKED),
            BaseMapUiState(denied = HdDeniedReason.NOT_PUBLISHED),
            BaseMapUiState(phase = HdDownloadPhase.FAILED, canResume = true),
            BaseMapUiState(phase = HdDownloadPhase.FAILED, canResume = false),
        )
        for (s in states) {
            val text = baseFailureMessage(s)
            assertTrue(text.isNotBlank())
            assertFalse(text.contains("Exception"))
            assertFalse(text.contains("/data/"))
            assertFalse(text.contains("SHA"))
            assertFalse(text.contains("HTTP"))
            assertFalse(text.contains("versionCode"))
            assertFalse(text.contains("z19") || text.contains("z20"))
        }
        assertEquals("3.0 MB / 6.0 MB", formatBaseProgress(3L * 1048576, 6L * 1048576))
        // Progress percent is bounded to 0..100.
        assertEquals(50, BaseMapUiState(downloadedBytes = 500, totalBytes = 1000).percent)
        assertEquals(100, BaseMapUiState(downloadedBytes = 1200, totalBytes = 1000).percent)
        assertEquals("6.0 MB", BaseMapUiState(totalBytes = 6L * 1048576).sizeLabel)
        // 错误分类可区分：登录 / 设备凭据 / 网络 / 服务器 / 资源 / 校验 / 存储空间。
        assertTrue(baseFailureMessage(BaseMapUiState(denied = HdDeniedReason.LOGIN_REQUIRED)).contains("登录"))
        assertTrue(baseFailureMessage(BaseMapUiState(denied = HdDeniedReason.DEVICE_TOKEN_REQUIRED)).contains("设备凭据"))
        assertTrue(baseFailureMessage(BaseMapUiState(phase = HdDownloadPhase.FAILED, lastStatus = 0)).contains("网络"))
        assertTrue(baseFailureMessage(BaseMapUiState(phase = HdDownloadPhase.FAILED, lastStatus = 503)).contains("服务器"))
        assertTrue(baseFailureMessage(BaseMapUiState(phase = HdDownloadPhase.FAILED, lastStatus = 404)).contains("资源"))
        assertTrue(baseFailureMessage(BaseMapUiState(phase = HdDownloadPhase.FAILED, message = "校验失败：SHA-256 校验失败")).contains("校验"))
        assertTrue(baseFailureMessage(BaseMapUiState(phase = HdDownloadPhase.FAILED, message = "存储空间不足：需预留")).contains("存储空间"))
    }
}
