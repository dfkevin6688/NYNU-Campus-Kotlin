package cn.nynu.campusdemo.feature.map

import java.util.Locale

fun formatPackSize(bytes: Long): String {
    if (bytes <= 0L) return "未知大小"
    return String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
}
