package de.cleandroid.pro.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shared German-locale display formatters for storage sizes, timestamps, and retention badges.
 */
object CleanDroidFormatters {

    private const val HOUR_MILLIS = 60L * 60L * 1000L
    private const val DAY_MILLIS = 24L * HOUR_MILLIS
    private const val KB_BYTES = 1024L
    private const val MB_BYTES = 1024L * 1024L
    private const val GB_BYTES = 1024L * 1024L * 1024L

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= GB_BYTES -> String.format(Locale.GERMANY, "%.2f GB", safe / GB_BYTES.toDouble())
            safe >= MB_BYTES -> String.format(Locale.GERMANY, "%.1f MB", safe / MB_BYTES.toDouble())
            safe >= KB_BYTES -> String.format(Locale.GERMANY, "%.0f KB", safe / KB_BYTES.toDouble())
            else -> "$safe B"
        }
    }

    fun formatGb(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return String.format(Locale.GERMANY, "%.1f GB", safe / GB_BYTES.toDouble())
    }

    fun formatDateTime(millis: Long): String {
        val formatter = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY)
        return formatter.format(Date(millis))
    }

    fun formatLastUsed(
        lastUsedMillis: Long?,
        nowMillis: Long = System.currentTimeMillis()
    ): String {
        if (lastUsedMillis == null || lastUsedMillis <= 0L) {
            return "Unbekannt"
        }
        val elapsedMillis = (nowMillis - lastUsedMillis).coerceAtLeast(0L)
        val days = elapsedMillis / DAY_MILLIS
        return when {
            days == 0L -> "Heute"
            days == 1L -> "vor 1 Tag"
            else -> "vor $days Tagen"
        }
    }

    fun formatDaysRemaining(
        expiresAtMillis: Long,
        nowMillis: Long = System.currentTimeMillis()
    ): String {
        val remainingMillis = expiresAtMillis - nowMillis
        if (remainingMillis <= 0L) {
            return "Abgelaufen"
        }
        val days = remainingMillis / DAY_MILLIS
        return when {
            days == 0L -> "Noch < 1 Tag"
            days == 1L -> "Noch 1 Tag"
            else -> "Noch $days Tage"
        }
    }
}
