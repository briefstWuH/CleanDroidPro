package de.cleandroid.pro.widget

import android.content.Context
import java.util.Locale

data class WidgetStorageSnapshot(
    val totalBytes: Long,
    val usedBytes: Long,
    val availableBytes: Long,
    val safeReclaimableBytes: Long,
    val updatedAtMillis: Long
)

/**
 * Offline cache in private SharedPreferences so the home-screen widget and
 * Quick-Settings tile can render the latest storage status without launching the full UI.
 */
object WidgetSnapshotStore {

    private const val PREFS_NAME = "cleandroid_widget_cache"
    private const val KEY_TOTAL_BYTES = "total_bytes"
    private const val KEY_USED_BYTES = "used_bytes"
    private const val KEY_AVAILABLE_BYTES = "available_bytes"
    private const val KEY_SAFE_RECLAIMABLE_BYTES = "safe_reclaimable_bytes"
    private const val KEY_UPDATED_AT_MILLIS = "updated_at_millis"

    fun save(
        context: Context,
        totalBytes: Long,
        usedBytes: Long,
        availableBytes: Long,
        safeReclaimableBytes: Long,
        updatedAtMillis: Long = System.currentTimeMillis()
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_TOTAL_BYTES, totalBytes.coerceAtLeast(0L))
            .putLong(KEY_USED_BYTES, usedBytes.coerceAtLeast(0L))
            .putLong(KEY_AVAILABLE_BYTES, availableBytes.coerceAtLeast(0L))
            .putLong(KEY_SAFE_RECLAIMABLE_BYTES, safeReclaimableBytes.coerceAtLeast(0L))
            .putLong(KEY_UPDATED_AT_MILLIS, updatedAtMillis)
            .apply()
    }

    fun load(context: Context): WidgetStorageSnapshot? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_TOTAL_BYTES) || !prefs.contains(KEY_UPDATED_AT_MILLIS)) {
            return null
        }
        val total = prefs.getLong(KEY_TOTAL_BYTES, 0L).coerceAtLeast(0L)
        val available = prefs.getLong(KEY_AVAILABLE_BYTES, 0L).coerceAtLeast(0L)
        val used = prefs.getLong(KEY_USED_BYTES, (total - available).coerceAtLeast(0L)).coerceAtLeast(0L)
        val safeReclaimable = prefs.getLong(KEY_SAFE_RECLAIMABLE_BYTES, 0L).coerceAtLeast(0L)
        val updatedAt = prefs.getLong(KEY_UPDATED_AT_MILLIS, 0L)
        return WidgetStorageSnapshot(
            totalBytes = total,
            usedBytes = used,
            availableBytes = available,
            safeReclaimableBytes = safeReclaimable,
            updatedAtMillis = updatedAt
        )
    }

    internal fun formatGb(bytes: Long): String =
        String.format(Locale.GERMANY, "%.1f GB", bytes.coerceAtLeast(0L) / (1024.0 * 1024.0 * 1024.0))

    internal fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1024L * 1024L * 1024L ->
                String.format(Locale.GERMANY, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
            safe >= 1024L * 1024L ->
                String.format(Locale.GERMANY, "%.1f MB", safe / (1024.0 * 1024.0))
            safe >= 1024L ->
                String.format(Locale.GERMANY, "%.0f KB", safe / 1024.0)
            else -> "$safe B"
        }
    }
}
