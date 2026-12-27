package cn.nynu.campusdemo.feature.map

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/** `campus-map/oblique-hd.installed.json` 的安装记录（字段与旧版一致）。 */
internal data class HdInstalledRecord(val version: String?, val baseVersion: String?, val sha256: String?)

/** 已安装高清包记录读写：保留既有文件路径、JSON 键与 64 位 SHA-256 校验。 */
internal class HdInstalledRecordStore(private val dir: File) {
    private val recordFile = File(dir, "oblique-hd.installed.json")

    fun read(): HdInstalledRecord? = runCatching {
        if (!recordFile.isFile) null else {
            val o = JSONObject(recordFile.readText(Charsets.UTF_8))
            HdInstalledRecord(
                o.optString("version", "").takeIf { it.isNotEmpty() },
                o.optString("baseVersion", "").takeIf { it.isNotEmpty() },
                o.optString("sha256", "").takeIf { it.length == 64 },
            )
        }
    }.getOrNull()

    fun write(meta: HdPackMetadata) {
        runCatching {
            dir.mkdirs()
            recordFile.writeText(
                JSONObject().put("version", meta.version).put("baseVersion", meta.baseVersion)
                    .put("sha256", meta.sha256).toString(),
                Charsets.UTF_8,
            )
        }
    }

    fun clear() {
        runCatching { recordFile.delete() }
    }

    fun installedSha256(file: File): String? = runCatching { sha256File(file) }.getOrNull()

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { String.format(Locale.US, "%02x", it) }
    }
}
