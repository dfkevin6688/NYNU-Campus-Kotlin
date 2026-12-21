package cn.nynu.campusdemo.feature.map

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 旧版主应用内置采集工具的记录迁移出口（Debug 可调试包）：
 * - 原生读取旧目录 files/campus-calibration/（CalibrationStore，含 .bak 备份恢复），只读不改、不删除任何记录；
 * - 仅当存在旧记录时在图层弹窗 Debug 区提供“导出旧采集 ZIP”，导出后可导入独立的「南师地图采集助手」；
 * - 普通用户界面不再出现采集入口、采集浮层与采集状态。
 */
internal data class LegacyCalibrationInfo(
    val total: Int = 0,
    val gps: Int = 0,
    val warning: String? = null,
) {
    val hasRecords: Boolean get() = total > 0
}

internal fun loadLegacyCalibrationInfo(context: Context): LegacyCalibrationInfo {
    val loaded = runCatching { CalibrationStore(context).load() }.getOrNull() ?: return LegacyCalibrationInfo()
    val c = loaded.collection
    return LegacyCalibrationInfo(total = c.total, gps = c.gpsPoints.size, warning = loaded.warning)
}

/** 把旧版采集记录导出为与采集助手相同格式的 ZIP；返回可读结果（路径或原因）。失败不删除任何旧记录。 */
internal fun exportLegacyCalibrationZip(context: Context, manifest: CampusMapManifest?): String {
    val loaded = runCatching { CalibrationStore(context).load() }.getOrNull()
        ?: return "读取旧采集记录失败（原记录未改动）"
    val c = loaded.collection
    if (c.total == 0) return "本机没有旧版采集记录"
    return try {
        val m = manifest
        val origin = if (m != null && m.originLon.isFinite() && m.originLat.isFinite()) {
            CalibGeoOrigin(m.originLon, m.originLat).takeIf { it.valid }
        } else null
        val bytes = CalibrationExport.zipBundle(c, origin, emptyList(), emptySet(), System.currentTimeMillis())
        val app = context.applicationContext
        val dir = app.getExternalFilesDir("exports") ?: File(app.filesDir, "exports")
        if (!dir.isDirectory) dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(dir, "legacy-campus-calibration-$stamp.zip")
        out.writeBytes(bytes)
        "已导出旧采集记录 ${c.total} 条（原件保留在本机）\n${out.absolutePath}\n可在「南师地图采集助手 → 采集记录与导出 → 导入已有记录」中选择该 ZIP"
    } catch (e: Throwable) {
        "导出失败：${e.message ?: "写入文件失败"}（原记录未改动）"
    }
}
