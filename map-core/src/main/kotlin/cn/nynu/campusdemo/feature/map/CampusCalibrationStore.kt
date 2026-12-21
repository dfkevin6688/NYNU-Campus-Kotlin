package cn.nynu.campusdemo.feature.map

import android.content.Context
import java.io.File

/**
 * P4.10 采集数据本地持久化：应用私有目录 files/campus-calibration/collection-v1.json。
 * - 版本化 schema（[CALIB_SCHEMA]）；带 .bak 备份与临时文件原子替换，异常时自动回退并保留损坏副本；
 * - 只落本机私有目录，不写公共存储、不上传；应用升级/覆盖安装不会清理 filesDir 下数据；
 * - 不主动删除任何已有采集记录（用户显式删除单条除外）。
 */
data class CalibrationLoad(
    val collection: CalibrationCollection,
    val recoveredFromBackup: Boolean = false,
    val warning: String? = null,
)

class CalibrationFileStore(private val dir: File) {
    private val mainFile = File(dir, "collection-v1.json")
    private val backupFile = File(dir, "collection-v1.bak.json")
    private val tmpFile = File(dir, "collection-v1.tmp")

    fun load(): CalibrationLoad {
        if (!mainFile.isFile) {
            if (backupFile.isFile) {
                val b = readFile(backupFile)
                if (b != null) return CalibrationLoad(b, recoveredFromBackup = true, warning = "主数据文件缺失，已从备份恢复")
            }
            return CalibrationLoad(CalibrationCollection.EMPTY)
        }
        val parsed = readFile(mainFile)
        if (parsed != null) return CalibrationLoad(parsed)
        // 主文件损坏：保留损坏副本供人工排查，尝试备份恢复
        runCatching { mainFile.copyTo(File(dir, "collection-v1.corrupt-${System.currentTimeMillis()}.json"), overwrite = true) }
        val backup = if (backupFile.isFile) readFile(backupFile) else null
        return if (backup != null) {
            runCatching { backupFile.copyTo(mainFile, overwrite = true) }
            CalibrationLoad(backup, recoveredFromBackup = true, warning = "主数据文件损坏，已从备份恢复（损坏副本已保留）")
        } else {
            CalibrationLoad(CalibrationCollection.EMPTY, warning = "主数据文件损坏且无可用备份，已保留损坏副本并以空记录启动")
        }
    }

    fun save(collection: CalibrationCollection): Boolean {
        return try {
            if (!dir.isDirectory && !dir.mkdirs()) return false
            val bytes = collection.encode().toByteArray(Charsets.UTF_8)
            tmpFile.writeBytes(bytes)
            if (mainFile.isFile) runCatching { mainFile.copyTo(backupFile, overwrite = true) }
            if (mainFile.exists()) mainFile.delete()
            if (!tmpFile.renameTo(mainFile)) {
                mainFile.writeBytes(bytes)
                tmpFile.delete()
            }
            if (!backupFile.isFile) runCatching { mainFile.copyTo(backupFile, overwrite = true) }
            readFile(mainFile) != null
        } catch (_: Throwable) {
            runCatching { tmpFile.delete() }
            false
        }
    }

    private fun readFile(f: File): CalibrationCollection? = runCatching {
        val bytes = f.readBytes()
        if (bytes.isEmpty()) null else CalibrationCollection.decode(bytes.toString(Charsets.UTF_8))
    }.getOrNull()
}

class CalibrationStore(context: Context) {
    private val files = CalibrationFileStore(File(context.applicationContext.filesDir, DIR_NAME))
    fun load(): CalibrationLoad = files.load()
    fun save(collection: CalibrationCollection): Boolean = files.save(collection)

    companion object { const val DIR_NAME = "campus-calibration" }
}
