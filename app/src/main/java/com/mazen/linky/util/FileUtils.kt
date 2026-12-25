package com.mazen.linky.util

import java.util.Locale

object FileUtils {

    /** Formats a byte count as e.g. "84.3 MB" or "1.2 GB". */
    fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "-"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    /** Makes a filesystem-safe file name out of an arbitrary video title. */
    fun sanitizeFileName(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim().trimEnd('.', ' ')
        return if (cleaned.length > 80) cleaned.substring(0, 80).trimEnd('.', ' ')
        else cleaned.ifBlank { "linky_video" }
    }
}