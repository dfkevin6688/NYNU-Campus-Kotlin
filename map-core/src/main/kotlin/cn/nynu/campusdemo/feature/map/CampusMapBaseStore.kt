package cn.nynu.campusdemo.feature.map

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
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

/** 基础地图本地存储：只读定位当前版本、原子安装校验过的包、显式删除。 */
class BaseMapStore(filesDir: File) {
    private val root = File(filesDir, "campus-map/base")
    private val versionsDir = File(root, "versions")
    private val pointer = File(root, "current.json")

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
     * 原子替换 current.json。任何失败只清理 staging，旧版本与旧指针保持不变。
     */
    fun installValidated(tempZip: File, version: String, expectedBytes: Long, sha256: String): BaseInstallResult {
        if (!BASE_VERSION_RE.matches(version)) return BaseInstallResult(false, "地图版本无效")
        if (!tempZip.isFile || tempZip.length() != expectedBytes) return BaseInstallResult(false, "地图文件大小不符")
        if (!sha256BaseFile(tempZip).equals(sha256, ignoreCase = true)) return BaseInstallResult(false, "地图文件校验失败")
        val invalid = validateBasePackZip(tempZip)
        if (invalid != null) return BaseInstallResult(false, invalid)
        val staging = File(versionsDir, ".staging-$version-${System.nanoTime()}")
        return try {
            versionsDir.mkdirs()
            extractSafely(tempZip, staging)
            // 内层清单必须可解析且不是样例（validate 已检查，落盘后再确认一次）。
            val manifest = JSONObject(File(staging, "campus-map/manifest.json").readText(Charsets.UTF_8))
            if (manifest.optBoolean("demo", true)) throw BasePackInvalid("地图包为合成样例")
            val finalDir = File(versionsDir, "$version-${sha256.take(12).lowercase(Locale.US)}")
            val finalCanonical = finalDir.canonicalFile
            if (finalCanonical.parentFile != versionsDir.canonicalFile) throw BasePackInvalid("安装目录无效")
            if (!finalDir.exists()) {
                if (!staging.renameTo(finalDir)) throw IOException("install rename failed")
            } else {
                deleteBaseTree(staging)
            }
            val pointerTmp = File(root, "current.json.tmp")
            val payload = JSONObject()
                .put("schema", 1)
                .put("version", version)
                .put("schemaVersion", manifest.optInt("schema", 1))
                .put("dir", "versions/${finalDir.name}")
                .put("bytes", expectedBytes)
                .put("sha256", sha256.lowercase(Locale.US))
                .put("installedAt", java.time.Instant.now().toString())
                .put("mapVersion", manifest.optString("version", ""))
            pointerTmp.writeText(payload.toString(), Charsets.UTF_8)
            try {
                Files.move(
                    pointerTmp.toPath(), pointer.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: Exception) {
                if (!pointerTmp.renameTo(pointer)) throw IOException("pointer switch failed")
            }
            BaseInstallResult(true, "校园地图已准备好")
        } catch (e: Exception) {
            deleteBaseTree(staging)
            BaseInstallResult(false, e.message?.takeIf { it == "地图包为合成样例" } ?: "地图安装失败，已保留原版本")
        }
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
