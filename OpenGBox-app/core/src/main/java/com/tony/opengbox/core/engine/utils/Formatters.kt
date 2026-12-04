package com.tony.opengbox.core.engine.utils

import java.util.Locale

/** 人类可读的体积格式化（1024 进制，保留合适精度）。 */
fun formatSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    val pattern = if (value >= 100 || unit == 0) "%.0f %s" else "%.1f %s"
    return String.format(Locale.US, pattern, value, units[unit])
}

/** 版本号拼接：`1.2.3 (123)`，缺省字段自动省略。 */
fun formatVersion(versionName: String, versionCode: Long): String = when {
    versionName.isBlank() && versionCode <= 0 -> "未知版本"
    versionName.isBlank() -> "($versionCode)"
    versionCode <= 0 -> versionName
    else -> "$versionName ($versionCode)"
}
