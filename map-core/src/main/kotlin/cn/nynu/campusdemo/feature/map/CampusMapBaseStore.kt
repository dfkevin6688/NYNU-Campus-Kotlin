package cn.nynu.campusdemo.feature.map

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile

/**
 * 基础校园地图包的本地持久化存储（应用私有 filesDir，不受系统缓存回收影响）。
 *
 * 目录结构（与版本指针分离，支持原子切换、失败保留旧版本）：:
 *
 *     files/campus-map/base/
 *       current.json                          # 当前启用的数据版本指针（原子替换）
 *       versions/<version>-<sha12>/campus-map/...   # 完整基础地图（manifest/outdoor/oblique/indoor/...）
 *       base.download.tmp / base.download.json      # 未完成下载分片与续传绑定（由控制器管理）
 *
 * 基础包不包含任何个人信息，可跨账号保留；下载授权与登录门槛由客户端上下文与服务端设备凭据共同控制。
 */
const val BASE_PACK_KIND = "nynu-campus-base-pack"
const val MAX_BASE_PACK_BYTES: Long = 64L * 1024 * 1024
const val MAX_BASE_UNCOMPRESSED_BYTES: Long = 128L * 1024 * 1024
private const val BASE_MAX_ENTRIES = 20_000
const val BASE_STAGING_GRACE_MS = 24L * 60 * 60 * 1_000L

private val BASE_VERSION_RE = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")

/** 已安装的基础地图信息（界面展示用：只含数据版本、大小、来源等非敏感信息）。 */
data class InstalledBaseMap(
    val version: String,
    val schemaVersion: Int,
    val bytes: Long,
    val sha256: String,
    val installedAt: String,
    val dir: File,
    val mapVersion: String,
    val builtAt: String,
    val source: String,
) {
    val mapDir: File get() = File(dir, "campus-map")
}

/**
 * 高清扩展包与 45° 加载器使用的 `baseVersion`：取已安装基础地图的“发布版本”
 * （`current.json` 的 `version`，如 `2026.12.22`，与服务端高清清单 `baseVersion` 一致），
 * 而不是包内 `manifest.json` 的数据构建版本（如 `20261220-1b3a5549`）。
 * 未安装基础地图（仅开发构建内嵌样例）时回退到内层数据版本。
 */
fun hdBaseVersion(installedReleaseVersion: String?, mapDataVersion: String): String {
    val release = installedReleaseVersion?.trim().orEmpty()
    return if (release.isNotEmpty()) release else mapDataVersion
}

data class BaseInstallResult(val ok: Boolean, val message: String)

/** 基础地图包安装失败：携带用户可读原因。 */
class BasePackInvalid(message: String) : IOException(message)

private fun baseHex(bytes: ByteArray): String {
    val digits = "0123456789abcdef"
    val out = CharArray(bytes.size * 2)
    for (i in bytes.indices) {
        val v = bytes[i].toInt() and 0xFF
        out[i * 2] = digits[v ushr 4]
        out[i * 2 + 1] = digits[v and 0x0F]
    }
    return String(out)
}

internal fun sha256BaseFile(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    }
    return baseHex(digest.digest())
}

/** 拒绝绝对路径、反斜杠、`..` 段与空/超长名称；基础包只允许位于 campus-map/ 下。 */
internal fun safeBaseEntryName(raw: String): Boolean {
    if (raw.isEmpty() || raw.length > 200 || raw.startsWith("/") || raw.contains('\\') || raw.contains('\u0000')) return false
    val parts = raw.split('/')
    if (parts.any { it.isEmpty() || it == "." || it == ".." }) return false
    return parts.first() == "campus-map" && parts.size >= 2
}

/**
 * 校验基础地图 zip（不解压落盘）：结构安全、必需文件齐全、清单内所有 SHA-256 与
 * 室内平面、45° 基础瓦片网格一致，且拒绝合成样例（demo=true）。通过返回 null，否则返回原因。
 */
fun validateBasePackZip(file: File): String? {
    if (!file.isFile) return "找不到地图文件"
    if (file.length() <= 0L) return "地图文件为空"
    if (file.length() > MAX_BASE_PACK_BYTES) return "地图文件过大，不是校园地图基础包"
    var zip: ZipFile? = null
    try {
        zip = ZipFile(file)
        val entries = zip.entries()
        val names = HashSet<String>()
        var total = 0L
        var count = 0
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            count++
            if (count > BASE_MAX_ENTRIES) return "地图包文件数量异常"
            if (!safeBaseEntryName(e.name)) return "地图包包含不安全的路径"
            if (e.isDirectory) continue
            if (e.size < -1 || e.size > MAX_BASE_UNCOMPRESSED_BYTES) return "地图包条目大小异常"
            total += e.size.coerceAtLeast(0L)
            if (total > MAX_BASE_UNCOMPRESSED_BYTES) return "地图包解压后体积异常"
            if (!names.add(e.name)) return "地图包包含重复文件"
        }
        val manifestEntry = zip.getEntry("campus-map/manifest.json") ?: return "不是校园地图基础包（缺少地图清单）"
        val manifest = JSONObject(zip.getInputStream(manifestEntry).use { it.readBytes().toString(Charsets.UTF_8) })
        if (manifest.optInt("schema", 0) != 1) return "地图数据格式不兼容"
        if (manifest.optBoolean("demo", true)) return "地图包为合成样例，不能作为正式校园地图"
        for (required in REQUIRED_BASE_ENTRIES) {
            if (!names.contains("campus-map/$required")) return "地图包缺少必需文件（$required）"
        }
        val checksums = manifest.optJSONObject("checksums") ?: return "地图清单缺少校验信息"
        if (checksums.length() == 0) return "地图清单缺少校验信息"
        val keys = checksums.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            if (name.contains('/') || name.contains('\\') || name == ".." || name == "." || name.length > 96) return "地图清单文件名异常"
            val expected = checksums.optString(name, "")
            if (!Regex("^[0-9a-fA-F]{64}$").matches(expected)) return "地图清单校验值异常"
            val entry = zip.getEntry("campus-map/$name") ?: return "地图包缺少清单文件（$name）"
            val actual = sha256Entry(zip, entry) ?: return "地图包读取失败（$name）"
            if (!actual.equals(expected, ignoreCase = true)) return "地图数据校验失败（$name）"
        }
        // 楼栋室内平面必须齐全（无论是否在 checksums 内）。
        val buildings = manifest.optJSONArray("buildings") ?: return "地图清单缺少楼栋信息"
        for (i in 0 until buildings.length()) {
            val indoor = buildings.optJSONObject(i)?.optString("indoor", "").orEmpty()
            if (indoor.isNotEmpty() && !names.contains("campus-map/$indoor")) return "地图包缺少室内平面（$indoor）"
        }
        // 45° 基础底图：z14–z19 网格必须完整。
        val obliqueEntry = zip.getEntry("campus-map/oblique/manifest.json") ?: return "地图包缺少 45° 实景底图清单"
        val oblique = JSONObject(zip.getInputStream(obliqueEntry).use { it.readBytes().toString(Charsets.UTF_8) })
        if (oblique.optInt("schema", 0) != 1 || oblique.optString("kind", "") != "nynu-45deg") return "45° 实景底图清单无效"
        val zooms = oblique.optJSONObject("zooms") ?: return "45° 实景底图缺少层级信息"
        var tiles = 0
        val zkeys = zooms.keys()
        while (zkeys.hasNext()) {
            val zkey = zkeys.next()
            val z = zkey.toIntOrNull() ?: return "45° 实景底图层级无效"
            if (z !in 1..24) return "45° 实景底图层级无效"
            val o = zooms.optJSONObject(zkey) ?: continue
            val xmin = o.optInt("xmin", Int.MIN_VALUE); val xmax = o.optInt("xmax", Int.MIN_VALUE)
            val ymin = o.optInt("ymin", Int.MIN_VALUE); val ymax = o.optInt("ymax", Int.MIN_VALUE)
            if (xmin == Int.MIN_VALUE || ymin == Int.MIN_VALUE || xmax < xmin || ymax < ymin) return "45° 实景底图网格无效"
            if ((xmax - xmin + 1).toLong() * (ymax - ymin + 1).toLong() > 50_000L) return "45° 实景底图网格过大"
            for (x in xmin..xmax) for (y in ymin..ymax) {
                if (!names.contains("campus-map/oblique/$z/$x/$y.webp")) return "45° 实景底图不完整（z$z $x,$y）"
                tiles++
            }
        }
        val expectedTiles = oblique.optInt("tileCount", -1)
        if (tiles <= 0 || (expectedTiles >= 0 && expectedTiles != tiles)) return "45° 实景底图瓦片数量不符"
        return null
    } catch (e: BasePackInvalid) {
        return e.message
    } catch (e: Exception) {
        return "地图包无法读取或已损坏"
    } finally {
        runCatching { zip?.close() }
    }
}

private val REQUIRED_BASE_ENTRIES = listOf(
    "manifest.json", "outdoor.json", "points.json", "building-extras.json",
    "roof-anchors.json", "roof-corrections.json", "panorama.json",
    "navigation-v2.json", "entrances-v1.json", "oblique/manifest.json",
)

private fun sha256Entry(zip: ZipFile, entry: java.util.zip.ZipEntry): String? {
    return runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        zip.getInputStream(entry).use { input ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        baseHex(digest.digest())
    }.getOrNull()
}

/** 读者持有的基础地图目录引用：目录在引用释放前不会被回收。 */
class BaseMapReadPin internal constructor(
    private val store: BaseMapStore,
    val installed: InstalledBaseMap,
) : AutoCloseable {
    private val released = AtomicBoolean(false)

    override fun close() {
        if (released.compareAndSet(false, true)) store.releaseReadPin(installed)
    }
}

private object BaseMapReaderRegistry {
    private val counts = ConcurrentHashMap<String, AtomicInteger>()

    private fun key(dir: File): String = try {
        dir.canonicalPath
    } catch (_: Exception) {
        dir.absolutePath
    }

    fun acquire(dir: File) {
        val k = key(dir)
        counts.computeIfAbsent(k) { AtomicInteger(0) }.incrementAndGet()
    }

    fun release(dir: File) {
        val k = key(dir)
        val counter = counts[k] ?: return
        if (counter.decrementAndGet() <= 0) counts.remove(k, counter)
    }

    fun activePaths(): Set<String> =
        counts.entries.filter { it.value.get() > 0 }.mapTo(HashSet()) { it.key }
}

/** 基础地图本地存储：只读定位当前版本、原子安装校验过的包、显式删除与有界回收。 */
class BaseMapStore(filesDir: File) {
    private val root = File(filesDir, "campus-map/base")
    private val versionsDir = File(root, "versions")
    private val pointer = File(root, "current.json")
    private val coordinator = MapResourceCoordinator.forDirectory(root)

    val rootDir: File get() = root

    /** 当前已安装版本；指针、目录、清单任一无效时返回 null（保留文件，不自动删除）。 */
    fun installed(): InstalledBaseMap? {
        if (!pointer.isFile) return null
        return runCatching {
            val o = JSONObject(pointer.readText(Charsets.UTF_8))
            val version = o.optString("version", "")
            if (!BASE_VERSION_RE.matches(version)) return null
            val dirName = o.optString("dir", "")
            if (!dirName.startsWith("versions/") || dirName.contains("..") || dirName.contains('\\')) return null
            val dir = File(root, dirName).canonicalFile
            val versionsCanonical = versionsDir.canonicalFile
            if (dir.parentFile != versionsCanonical) return null
            val mapDir = File(dir, "campus-map")
            val manifestFile = File(mapDir, "manifest.json")
            if (!manifestFile.isFile) return null
            val manifest = JSONObject(manifestFile.readText(Charsets.UTF_8))
            if (manifest.optInt("schema", 0) != 1) return null
            if (manifest.optBoolean("demo", true)) return null
            InstalledBaseMap(
                version = version,
                schemaVersion = o.optInt("schemaVersion", manifest.optInt("schema", 1)),
                bytes = o.optLong("bytes", 0L),
                sha256 = o.optString("sha256", ""),
                installedAt = o.optString("installedAt", ""),
                dir = dir,
                mapVersion = manifest.optString("version", ""),
                builtAt = manifest.optString("builtAt", ""),
                source = manifest.optString("source", ""),
            )
        }.getOrNull()
    }

    /**
     * 安装已完成完整性校验的临时 zip：安全解压到 staging → 校验内层清单 → 移动为不可变版本目录 →
     * 原子替换 current.json。任何失败只清理本次 staging/新目录，旧版本与旧指针保持不变。
     *
     * 同版本重装时不再盲目复用已存在目录：先逐项核对清单、必需文件、摘要与 45° 瓦片网格；
     * 残缺或损坏的旧目录保留到新内容完整落盘并成功切指针后才退出使用，避免覆盖唯一可用副本。
     */
    fun installValidated(
        tempZip: File, version: String, expectedBytes: Long, sha256: String,
        lease: MapResourceLease? = null,
    ): BaseInstallResult {
        val work = { installValidatedContents(tempZip, version, expectedBytes, sha256, lease) }
        return if (lease == null) {
            coordinator.locked { work() }
        } else {
            lease.runIfActive(work) ?: BaseInstallResult(false, "地图安装任务已失效，已保留原版本")
        }
    }

    private fun installValidatedContents(
        tempZip: File, version: String, expectedBytes: Long, sha256: String, lease: MapResourceLease?,
    ): BaseInstallResult {
        if (!BASE_VERSION_RE.matches(version)) return BaseInstallResult(false, "地图版本无效")
        if (!tempZip.isFile || tempZip.length() != expectedBytes) return BaseInstallResult(false, "地图文件大小不符")
        if (!sha256BaseFile(tempZip).equals(sha256, ignoreCase = true)) return BaseInstallResult(false, "地图文件校验失败")
        val invalid = validateBasePackZip(tempZip)
        if (invalid != null) return BaseInstallResult(false, invalid)
        val staging = File(versionsDir, ".staging-$version-${System.nanoTime()}")
        var createdDir: File? = null
        var pointerSwitched = false
        return try {
            versionsDir.mkdirs()
            extractSafely(tempZip, staging)
            // 内层清单必须可解析且不是样例（validate 已检查，落盘后再确认一次）。
            val manifestFile = File(staging, "campus-map/manifest.json")
            val manifest = JSONObject(manifestFile.readText(Charsets.UTF_8))
            if (manifest.optBoolean("demo", true)) throw BasePackInvalid("地图包为合成样例")
            val baseName = "$version-${sha256.take(12).lowercase(Locale.US)}"
            val preferred = File(versionsDir, baseName)
            val finalDir: File = if (preferred.exists()) {
                val existing = safeVersionDir(preferred)
                    ?: throw BasePackInvalid("地图安装目录无效")
                if (baseDirectoryIntact(existing, manifestFile, manifest)) {
                    deleteBaseTree(staging)
                    existing
                } else {
                    val replacement = nextRepairDirectory(baseName)
                    if (!staging.renameTo(replacement)) throw IOException("install rename failed")
                    createdDir = replacement
                    replacement
                }
            } else {
                if (!staging.renameTo(preferred)) throw IOException("install rename failed")
                createdDir = preferred
                preferred
            }
            val oldPointer = pointerSnapshot()
            val oldDirRel = oldPointer?.optString("dir", "")?.takeIf { it.isNotEmpty() }
            val oldPreviousRel = oldPointer?.optString("previous", "")?.takeIf { it.isNotEmpty() }
            val finalRel = "versions/${finalDir.name}"
            val previousRel = when {
                oldDirRel == finalRel -> oldPreviousRel?.takeIf(::dirRelativeUsable)
                oldPointer?.optString("version", "") == version -> oldPreviousRel?.takeIf(::dirRelativeUsable)
                oldDirRel != null && dirRelativeUsable(oldDirRel) -> oldDirRel
                else -> oldPreviousRel?.takeIf(::dirRelativeUsable)
            }
            val pointerTmp = File(root, "current.json.tmp")
            runCatching { if (pointerTmp.isFile) pointerTmp.delete() }
            val payload = JSONObject()
                .put("schema", 1)
                .put("version", version)
                .put("schemaVersion", manifest.optInt("schema", 1))
                .put("dir", finalRel)
                .put("bytes", expectedBytes)
                .put("sha256", sha256.lowercase(Locale.US))
                .put("installedAt", java.time.Instant.now().toString())
                .put("mapVersion", manifest.optString("version", ""))
            if (previousRel != null) payload.put("previous", previousRel)
            pointerTmp.writeText(payload.toString(), Charsets.UTF_8)
            val publish: () -> Unit = {
                try {
                    Files.move(
                        pointerTmp.toPath(), pointer.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: Exception) {
                    if (!pointerTmp.renameTo(pointer)) throw IOException("pointer switch failed")
                }
            }
            if (lease == null) publish()
            else if (!lease.publishIfActive(publish)) throw IOException("地图安装任务已失效")
            pointerSwitched = true
            // 只在指针切换确认成功后回收旧目录，保留当前版本与最近回退版本。
            runCatching { pruneVersionsLocked(System.currentTimeMillis()) }
            BaseInstallResult(true, "校园地图已准备好")
        } catch (e: Exception) {
            deleteBaseTree(staging)
            if (!pointerSwitched) {
                runCatching { File(root, "current.json.tmp").delete() }
                createdDir?.let { deleteBaseTree(it) }
            }
            BaseInstallResult(false, e.message?.takeIf { it == "地图包为合成样例" } ?: "地图安装失败，已保留原版本")
        }
    }

    private fun safeVersionDir(candidate: File): File? {
        if (!candidate.exists() || !candidate.isDirectory) return null
        val canonical = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        val versionsCanonical = runCatching { versionsDir.canonicalFile }.getOrNull() ?: return null
        if (canonical.parentFile != versionsCanonical) return null
        return canonical
    }

    /** 优先使用修复序号后缀的新目录，避免在旧目录尚未切换前删除或覆盖其内容。 */
    private fun nextRepairDirectory(baseName: String): File {
        var index = 2
        while (true) {
            val candidate = File(versionsDir, "$baseName-r$index")
            if (!candidate.exists()) return candidate
            index++
        }
    }

    /**
     * 核对现有版本目录是否与本次已验证包完全一致：清单文件字节一致、所有清单摘要匹配、
     * 必需文件与 45° 瓦片网格齐全。任何缺失、截断或同长度篡改都判定为不可复用。
     */
    private fun baseDirectoryIntact(dir: File, expectedManifestFile: File, manifest: JSONObject): Boolean {
        val mapDir = File(dir, "campus-map")
        if (!mapDir.isDirectory) return false
        val manifestFile = File(mapDir, "manifest.json")
        if (!manifestFile.isFile) return false
        val existingBytes = runCatching { manifestFile.readBytes() }.getOrNull() ?: return false
        val expectedBytes = runCatching { expectedManifestFile.readBytes() }.getOrNull() ?: return false
        if (!existingBytes.contentEquals(expectedBytes)) return false
        for (required in REQUIRED_BASE_ENTRIES) {
            if (!File(mapDir, required).isFile) return false
        }
        val checksums = manifest.optJSONObject("checksums") ?: return false
        if (checksums.length() == 0) return false
        val keys = checksums.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            if (name.contains('/') || name.contains('\\') || name == ".." || name == "." || name.length > 96) return false
            val expected = checksums.optString(name, "")
            if (!Regex("^[0-9a-fA-F]{64}$").matches(expected)) return false
            val file = File(mapDir, name)
            if (!file.isFile) return false
            val actual = runCatching { sha256BaseFile(file) }.getOrNull() ?: return false
            if (!actual.equals(expected, ignoreCase = true)) return false
        }
        // 45° 网格存在于清单文件而非 checksums：直接复用已校验的 oblique 清单核对瓦片。
        val obliqueManifestFile = File(mapDir, "oblique/manifest.json")
        if (!obliqueManifestFile.isFile) return false
        val obliqueObj = runCatching {
            JSONObject(obliqueManifestFile.readText(Charsets.UTF_8))
        }.getOrNull() ?: return false
        if (obliqueObj.optInt("schema", 0) != 1 || obliqueObj.optString("kind", "") != "nynu-45deg") return false
        val zooms = obliqueObj.optJSONObject("zooms") ?: return false
        var tiles = 0
        val zkeys = zooms.keys()
        while (zkeys.hasNext()) {
            val zkey = zkeys.next()
            val z = zkey.toIntOrNull() ?: return false
            if (z !in 1..24) return false
            val o = zooms.optJSONObject(zkey) ?: continue
            val xmin = o.optInt("xmin", Int.MIN_VALUE); val xmax = o.optInt("xmax", Int.MIN_VALUE)
            val ymin = o.optInt("ymin", Int.MIN_VALUE); val ymax = o.optInt("ymax", Int.MIN_VALUE)
            if (xmin == Int.MIN_VALUE || ymin == Int.MIN_VALUE || xmax < xmin || ymax < ymin) return false
            for (x in xmin..xmax) for (y in ymin..ymax) {
                if (!File(mapDir, "oblique/$z/$x/$y.webp").isFile) return false
                tiles++
            }
        }
        val expectedTiles = obliqueObj.optInt("tileCount", -1)
        if (tiles <= 0 || (expectedTiles >= 0 && expectedTiles != tiles)) return false
        return true
    }

    /** 解压：只写普通文件、拒绝路径穿越、限制条目数与总解压体积。 */
    private fun extractSafely(zipFile: File, dest: File) {
        val destCanonical = dest.canonicalFile
        var total = 0L
        var count = 0
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                count++
                if (count > BASE_MAX_ENTRIES) throw BasePackInvalid("地图包文件数量异常")
                if (!safeBaseEntryName(e.name)) throw BasePackInvalid("地图包包含不安全的路径")
                if (e.isDirectory) continue
                val out = File(destCanonical, e.name).canonicalFile
                if (!out.path.startsWith(destCanonical.path + File.separator)) throw BasePackInvalid("地图包包含不安全的路径")
                out.parentFile?.mkdirs()
                var written = 0L
                zip.getInputStream(e).use { input ->
                    out.outputStream().use { output ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            written += n
                            total += n
                            if (written > MAX_BASE_UNCOMPRESSED_BYTES || total > MAX_BASE_UNCOMPRESSED_BYTES) {
                                throw BasePackInvalid("地图包解压后体积异常")
                            }
                            output.write(buf, 0, n)
                        }
                    }
                }
            }
        }
    }

    /** 读取当前已安装目录的长期读者引用；目录被引用期间回收器不会删除它。 */
    fun pinInstalled(): BaseMapReadPin? = coordinator.locked {
        val value = installed() ?: return@locked null
        BaseMapReaderRegistry.acquire(value.dir)
        BaseMapReadPin(this, value)
    }

    internal fun releaseReadPin(value: InstalledBaseMap) {
        BaseMapReaderRegistry.release(value.dir)
    }

    /** 在读者引用保护下读取当前安装信息，用于短时读盘操作。 */
    fun <T> withInstalled(block: (InstalledBaseMap) -> T): T? {
        val pin = pinInstalled() ?: return null
        return try {
            block(pin.installed)
        } finally {
            pin.close()
        }
    }

    /**
     * 启动对账/周期回收入口：仅在确认当前指针与目录状态后，按有界策略清理旧版本目录，
     * 保留当前、指针记录的最近回退版本、活跃读者目录与宽限期内的未完成 staging。
     */
    fun reconcile(now: Long = System.currentTimeMillis()) {
        coordinator.locked { pruneVersionsLocked(now) }
    }

    private fun pointerSnapshot(): JSONObject? = runCatching {
        if (!pointer.isFile) null else JSONObject(pointer.readText(Charsets.UTF_8))
    }.getOrNull()

    private fun dirRelativeUsable(rel: String?): Boolean {
        if (rel == null || !rel.startsWith("versions/") || rel.contains("..") || rel.contains('\\')) return false
        val dir = File(root, rel)
        val canonical = runCatching { dir.canonicalFile }.getOrNull() ?: return false
        val versionsCanonical = runCatching { versionsDir.canonicalFile }.getOrNull() ?: return false
        if (canonical.parentFile != versionsCanonical) return false
        return dirLooksValid(canonical)
    }

    private fun dirLooksValid(dir: File): Boolean {
        val manifestFile = File(File(dir, "campus-map"), "manifest.json")
        if (!manifestFile.isFile) return false
        return runCatching {
            val manifest = JSONObject(manifestFile.readText(Charsets.UTF_8))
            manifest.optInt("schema", 0) == 1 && !manifest.optBoolean("demo", true)
        }.getOrDefault(false)
    }

    /** 调用方必须持有 [coordinator] 锁（安装提交或启动对账串行区）。 */
    private fun pruneVersionsLocked(now: Long) {
        if (!versionsDir.isDirectory) return
        val versionsCanonical = runCatching { versionsDir.canonicalFile }.getOrNull() ?: return
        val children = versionsDir.listFiles().orEmpty()
        for (child in children) {
            if (!child.isDirectory || !child.name.startsWith(".staging-")) continue
            val modified = child.lastModified()
            if (modified <= 0L || now - modified >= BASE_STAGING_GRACE_MS) {
                deleteBaseTree(child)
            }
        }
        val snapshot = pointerSnapshot()
        val currentDir = snapshot?.optString("dir", "")?.takeIf { isSafeVersionRel(it) }
            ?.let { File(root, it).canonicalFile }
            ?.takeIf { it.parentFile == versionsCanonical && it.isDirectory }
        val currentKey = currentDir?.path
        val currentVersion = snapshot?.optString("version", "")?.takeIf { it.isNotEmpty() }
        val previousDir = snapshot?.optString("previous", "")?.takeIf { isSafeVersionRel(it) }
            ?.let { File(root, it).canonicalFile }
            ?.takeIf {
                it.parentFile == versionsCanonical && it.isDirectory && dirLooksValid(it) &&
                    it.path != currentKey && currentVersion?.let { version -> !it.name.startsWith("$version-") } != false
            }
        val activeKeys = BaseMapReaderRegistry.activePaths()
        val fallbackKey = previousDir?.path ?: children
            .filter { it.isDirectory && !it.name.startsWith(".") }
            .mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
            .filter {
                it.parentFile == versionsCanonical && it.path != currentKey && it.path !in activeKeys &&
                    dirLooksValid(it) && currentVersion?.let { version -> !it.name.startsWith("$version-") } != false
            }
            .maxByOrNull { it.lastModified() }
            ?.path
        for (child in children) {
            if (!child.isDirectory || child.name.startsWith(".staging-")) continue
            val canonical = runCatching { child.canonicalFile }.getOrNull() ?: continue
            if (canonical.parentFile != versionsCanonical) continue
            val key = canonical.path
            if (key == currentKey || key == fallbackKey || key in activeKeys) continue
            deleteBaseTree(canonical)
        }
    }

    private fun isSafeVersionRel(rel: String): Boolean =
        rel.startsWith("versions/") && !rel.contains("..") && !rel.contains('\\') &&
            rel.removePrefix("versions/").isNotBlank() && rel.removePrefix("versions/").none { it == '/' || it == '\\' }

    /**
     * 显式删除基础地图（仅由用户在资源管理页二次确认后调用）：移除版本指针、已存版本目录与
     * 未完成下载临时文件。旧高清包文件保留（不在此处自动删除）。
     */
    fun removeInstalled(): Boolean {
        return runCatching {
            val rootCanonical = root.canonicalFile
            runCatching { pointer.delete() }
            runCatching { File(root, "current.json.tmp").delete() }
            runCatching { File(root, "base.download.tmp").delete() }
            runCatching { File(root, "base.download.json").delete() }
            if (versionsDir.isDirectory) {
                val children = versionsDir.listFiles().orEmpty()
                for (child in children) {
                    val c = child.canonicalFile
                    if (c.parentFile == versionsDir.canonicalFile && c.path.startsWith(rootCanonical.path + File.separator)) {
                        deleteBaseTree(c)
                    }
                }
                runCatching { versionsDir.delete() }
            }
            !pointer.exists() && installed() == null
        }.getOrDefault(false)
    }
}

/** 限定删除应用私有基础地图目录内的文件树；不跟随符号链接，不越出 base 根目录（后序递归）。 */
private fun deleteBaseTree(target: File) {
    val rootCanonical = runCatching { target.canonicalFile }.getOrNull() ?: return
    deleteBaseTreeRecursive(rootCanonical, 0)
}

private fun deleteBaseTreeRecursive(target: File, depth: Int) {
    if (depth > 32) return
    if (!target.exists()) return
    val link = runCatching { Files.isSymbolicLink(target.toPath()) }.getOrDefault(false)
    if (link || target.isFile) {
        runCatching { target.delete() }
        return
    }
    val children = target.listFiles().orEmpty()
    for (child in children) deleteBaseTreeRecursive(child, depth + 1)
    runCatching { target.delete() }
}
