package cn.nynu.campusdemo.feature.map

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** MAP-006：界面只消费基础地图安装快照，组合期间不读安装指针/清单文件。 */
class CampusMapSnapshotTest {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun sha256(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun baseZip(version: String): ByteArray {
        val outdoor = """{"bounds":[0,0,100,100],"version":"$version"}""".toByteArray()
        val filler = """{"ok":true}""".toByteArray()
        val payload = mapOf(
            "outdoor.json" to outdoor, "points.json" to filler, "building-extras.json" to filler,
            "roof-anchors.json" to filler, "roof-corrections.json" to filler, "panorama.json" to filler,
            "navigation-v2.json" to filler, "entrances-v1.json" to filler,
        )
        val oblique = JSONObject().put("schema", 1).put("kind", "nynu-45deg").put("tileCount", 1)
            .put("zooms", JSONObject().put("14", JSONObject()
                .put("xmin", 0).put("xmax", 0).put("ymin", 0).put("ymax", 0).put("tiles", 1)))
            .toString().toByteArray()
        val checksums = JSONObject()
        for ((name, bytes) in payload) checksums.put(name, sha256(bytes))
        val manifest = JSONObject().put("schema", 1).put("version", version).put("demo", false)
            .put("builtAt", "2026-12-22T00:00:00Z").put("source", "合成测试数据")
            .put("buildings", org.json.JSONArray()).put("checksums", checksums).toString().toByteArray()
        val entries = payload + mapOf(
            "manifest.json" to manifest, "oblique/manifest.json" to oblique,
            "oblique/14/0/0.webp" to ByteArray(40) { (it + 1).toByte() },
        )
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry("campus-map/$name")); zos.write(data); zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    @Test fun loadingSnapshotDefersHdBindingInsteadOfTreatingManifestAsInstalledVersion() {
        assertEquals(BaseInstallSnapshot.Loading, baseInstallSnapshot(scanCompleted = false, installedVersion = null))
        assertEquals(BaseInstallSnapshot.Loading, baseInstallSnapshot(scanCompleted = false, installedVersion = "2026.12.22"))
        assertNull(hdBaseVersionForSnapshot(BaseInstallSnapshot.Loading, "map-v1"))
    }

    @Test fun snapshotDistinguishesMissingInstalledAndPreservesVersionSelectionRule() {
        val missing = baseInstallSnapshot(scanCompleted = true, installedVersion = null)
        assertEquals(BaseInstallSnapshot.Missing, missing)
        assertEquals("map-v1", hdBaseVersionForSnapshot(missing, "map-v1"))

        val installed = baseInstallSnapshot(scanCompleted = true, installedVersion = "2026.12.22")
        assertEquals(BaseInstallSnapshot.Installed("2026.12.22"), installed)
        // 已安装时仍使用发布版本而不是包内数据版本，保持原 hid 清单匹配规则。
        assertEquals("2026.12.22", hdBaseVersionForSnapshot(installed, "map-v1"))
    }

    @Test fun fakeLifecycleSnapshotsCoverFirstEntryPresentMissingCorruptRepairSwitchAndDelete() {
        val filesDir = Files.createTempDirectory("map-snapshot").toFile()
        try {
            val store = BaseMapStore(filesDir)
            // 首次进入：读取尚未完成 -> Loading，不绑定高清包。
            assertEquals(BaseInstallSnapshot.Loading, baseInstallSnapshot(false, store.installed()?.version))

            // 无包：Missing -> 回退到地图内层版本。
            val none = baseInstallSnapshot(true, store.installed()?.version)
            assertEquals(BaseInstallSnapshot.Missing, none)
            assertEquals("map-v1", hdBaseVersionForSnapshot(none, "map-v1"))

            // 有包：Installed(发布版本)。
            val zip1 = File(filesDir, "v1.zip").apply { writeBytes(baseZip("map-v1")) }
            assertTrue(store.installValidated(zip1, "2026.12.22", zip1.length(), sha256(zip1.readBytes())).ok)
            val present = baseInstallSnapshot(true, store.installed()?.version)
            assertEquals(BaseInstallSnapshot.Installed("2026.12.22"), present)
            assertEquals("2026.12.22", hdBaseVersionForSnapshot(present, "map-v1"))

            // 损坏：清单被破坏后不再视为已安装，不把损坏包版本绑定给高清包。
            val installed = store.installed()!!
            val manifest = File(installed.mapDir, "manifest.json")
            manifest.writeText("{broken")
            val corrupt = baseInstallSnapshot(true, store.installed()?.version)
            assertEquals(BaseInstallSnapshot.Missing, corrupt)
            assertEquals("map-v1", hdBaseVersionForSnapshot(corrupt, "map-v1"))

            // 同版重装修复：快照恢复为同一发布版本且内容完整。
            assertTrue(store.installValidated(zip1, "2026.12.22", zip1.length(), sha256(zip1.readBytes())).ok)
            val repaired = baseInstallSnapshot(true, store.installed()?.version)
            assertEquals(BaseInstallSnapshot.Installed("2026.12.22"), repaired)
            assertTrue(File(store.installed()!!.mapDir, "manifest.json").isFile)

            // 切版：快照跟随新发布版本。
            val zip2 = File(filesDir, "v2.zip").apply { writeBytes(baseZip("map-v2")) }
            assertTrue(store.installValidated(zip2, "2026.12.30", zip2.length(), sha256(zip2.readBytes())).ok)
            val switched = baseInstallSnapshot(true, store.installed()?.version)
            assertEquals(BaseInstallSnapshot.Installed("2026.12.30"), switched)
            assertEquals("2026.12.30", hdBaseVersionForSnapshot(switched, "map-v2"))

            // 删除：回到 Missing。
            assertTrue(store.removeInstalled())
            val deleted = baseInstallSnapshot(true, store.installed()?.version)
            assertEquals(BaseInstallSnapshot.Missing, deleted)
            assertEquals("map-v2", hdBaseVersionForSnapshot(deleted, "map-v2"))
        } finally {
            filesDir.deleteRecursively()
        }
    }

    @Test fun screenComposesFromSnapshotWithoutDirectInstallStoreFileReads() {
        val roots = listOf(File("src/main/kotlin"), File("app/src/main/kotlin"))
        val source = roots.map { File(it, "cn/nynu/campusdemo/feature/map/CampusMapScreen.kt") }
            .firstOrNull { it.isFile } ?: error("CampusMapScreen.kt not found from ${File(".").absolutePath}")
        val text = source.readText(Charsets.UTF_8)
        assertFalse("composition must not open BaseMapStore", text.contains("BaseMapStore"))
        assertFalse("composition must not call installed() directly", text.contains(".installed()"))
        assertFalse("composition must not read files directly", Regex("""\bFile\s*\(|readText\s*\(|readBytes\s*\(""").containsMatchIn(text))
        assertTrue(text.contains("baseUi.installSnapshot"))
        assertTrue(text.contains("hdBaseVersionForSnapshot(baseSnapshot"))
        assertTrue("initial loading gating must skip HD binding", text.contains("baseReleaseVersion == null"))
    }
}
