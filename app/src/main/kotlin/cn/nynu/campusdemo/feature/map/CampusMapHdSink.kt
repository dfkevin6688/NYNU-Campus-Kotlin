package cn.nynu.campusdemo.feature.map

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** 基于本机目录的临时文件/校验/安装回调实现；install/remove 由现有 ObliqueTileLoader 适配注入。 */
internal class DirectoryHdDownloadSink(
    private val dir: File,
    private val availableProvider: () -> Long,
    private val validate: (File) -> String? = { validateHdPackZip(it) },
    private val install: (File, HdPackMetadata, MapResourceLease?) -> HdImportResult,
    private val remove: () -> Boolean,
    tempName: String = "oblique-hd.download.tmp",
    bindingName: String = "oblique-hd.download.json",
) : HdDownloadSink, HdBindingStore {
    private val temp = File(dir, tempName)
    private val bindingFile = File(dir, bindingName)

    override fun availableBytes(): Long = availableProvider()
    override fun tempLength(): Long = if (temp.isFile) temp.length() else 0L
    override fun writeTemp(offset: Long, data: ByteArray, append: Boolean) {
        dir.mkdirs()
        if (!append && offset == 0L) {
            temp.outputStream().use { it.write(data) }
            return
        }
        RandomAccessFile(temp, "rw").use { raf ->
            raf.seek(offset)
            raf.write(data)
            if (raf.length() > offset + data.size) raf.setLength(offset + data.size)
        }
    }
    override fun truncateTemp() {
        runCatching { temp.delete() }
        runCatching { bindingFile.delete() }
    }
    override fun tempSha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        temp.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    override fun validateTemp(): String? = validate(temp)
    override fun installTemp(meta: HdPackMetadata, lease: MapResourceLease?): HdImportResult = install(temp, meta, lease)
    override fun discardTemp() {
        runCatching { temp.delete() }
        runCatching { bindingFile.delete() }
    }
    override fun removeInstalled(): Boolean = remove()

    override fun load(): HdBinding? = try {
        if (!bindingFile.isFile) null else {
            val o = JSONObject(bindingFile.readText(Charsets.UTF_8))
            val version = o.optString("version", "")
            val sha = o.optString("sha256", "")
            val etag = o.optString("etag", "")
            if (version.isEmpty() || sha.length != 64 || etag.length < 2) null else HdBinding(version, sha, etag)
        }
    } catch (_: Exception) {
        null
    }

    override fun save(binding: HdBinding?) {
        runCatching {
            if (binding == null) {
                bindingFile.delete()
            } else {
                dir.mkdirs()
                val tmp = File(dir, "oblique-hd.download.json.tmp")
                tmp.writeText(
                    JSONObject().put("version", binding.version).put("sha256", binding.sha256)
                        .put("etag", binding.etag).toString(),
                    Charsets.UTF_8,
                )
                if (!tmp.renameTo(bindingFile)) {
                    bindingFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }
}
