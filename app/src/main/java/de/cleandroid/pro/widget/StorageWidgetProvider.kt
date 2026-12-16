package de.cleandroid.pro.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.widget.RemoteViews
import de.cleandroid.pro.MainActivity
import de.cleandroid.pro.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class StorageWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId)
        }
    }

    companion object {
        private const val REQUEST_CODE_AUTO_SCAN = 2001

        fun requestUpdate(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val componentName = ComponentName(context, StorageWidgetProvider::class.java)
            val appWidgetIds = manager.getAppWidgetIds(componentName)
            if (appWidgetIds.isEmpty()) return
            for (appWidgetId in appWidgetIds) {
                updateAppWidget(context, manager, appWidgetId)
            }
        }

        private fun updateAppWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ) {
            val snapshot = WidgetSnapshotStore.load(context)
            val totalBytes: Long
            val usedBytes: Long
            val reclaimableText: String
            val timestampText: String

            if (snapshot != null) {
                totalBytes = snapshot.totalBytes
                usedBytes = snapshot.usedBytes
                reclaimableText = "Sicher bereinigbar: ${WidgetSnapshotStore.formatBytes(snapshot.safeReclaimableBytes)}"
                val formatter = SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY)
                timestampText = "Stand: ${formatter.format(Date(snapshot.updatedAtMillis))}"
            } else {
                val (fallbackTotal, fallbackUsed) = readFallbackDataStorage()
                totalBytes = fallbackTotal
                usedBytes = fallbackUsed
                reclaimableText = "Sicher bereinigbar: –"
                timestampText = "Noch kein Scan"
            }

            val storageText = if (totalBytes > 0L) {
                "${WidgetSnapshotStore.formatGb(usedBytes)} / ${WidgetSnapshotStore.formatGb(totalBytes)} belegt"
            } else {
                "Speicherstatus nicht verfügbar"
            }

            val pendingIntent = MainActivity.createAutoScanPendingIntent(context, REQUEST_CODE_AUTO_SCAN)

            val views = RemoteViews(context.packageName, R.layout.widget_storage_overview).apply {
                setTextViewText(R.id.widget_storage_text, storageText)
                setTextViewText(R.id.widget_reclaimable_text, reclaimableText)
                setTextViewText(R.id.widget_timestamp, timestampText)
                setOnClickPendingIntent(R.id.widget_root, pendingIntent)
                setOnClickPendingIntent(R.id.widget_scan_button, pendingIntent)
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        private fun readFallbackDataStorage(): Pair<Long, Long> {
            return runCatching {
                val statFs = StatFs(Environment.getDataDirectory().path)
                val total = statFs.totalBytes
                val available = statFs.availableBytes
                total to (total - available).coerceAtLeast(0L)
            }.getOrDefault(0L to 0L)
        }
    }
}
