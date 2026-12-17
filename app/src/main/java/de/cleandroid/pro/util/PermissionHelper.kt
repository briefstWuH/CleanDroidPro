package de.cleandroid.pro.util

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import de.cleandroid.pro.accessibility.AccessibilityCacheAutomationBus
import de.cleandroid.pro.accessibility.CleanDroidCacheAccessibilityService
import java.io.File
import java.util.Locale

object PermissionHelper {

    fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun hasAllFilesAccess(): Boolean = Environment.isExternalStorageManager()

    fun hasNotificationPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun createUsageAccessIntent(): Intent =
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun createAllFilesAccessIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * Native Android fallback dialog to clear an individual app's cache manually when Shizuku is unavailable.
     */
    fun createNativeAppDetailsIntent(packageName: String): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName")
        )

    /**
     * Native Android Storage Manager fallback dialog.
     */
    fun createNativeStorageManagerIntent(): Intent =
        Intent(StorageManager.ACTION_MANAGE_STORAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun createAccessibilitySettingsIntent(): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        if (AccessibilityCacheAutomationBus.isServiceConnected()) return true
        val enabledServices = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        }.getOrNull().orEmpty()
        if (enabledServices.isBlank()) return false
        val fullComponent = "${context.packageName}/${CleanDroidCacheAccessibilityService::class.java.name}"
        val shortComponent = "${context.packageName}/.accessibility.${CleanDroidCacheAccessibilityService::class.java.simpleName}"
        return enabledServices.split(':')
            .any { entry ->
                val trimmed = entry.trim()
                trimmed.equals(fullComponent, ignoreCase = true) ||
                    trimmed.equals(shortComponent, ignoreCase = true)
            }
    }

    private fun Context.findActivity(): Activity? {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    fun launchIntentSafely(context: Context, intent: Intent): Boolean {
        return runCatching {
            val activity = context.findActivity()
            if (activity != null) {
                activity.startActivity(intent)
            } else {
                val safeIntent = if ((intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) == 0) {
                    Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                } else {
                    intent
                }
                context.startActivity(safeIntent)
            }
            true
        }.getOrDefault(false)
    }

    fun createOpenFileIntent(context: Context, file: File): Intent? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val extension = file.extension.lowercase(Locale.ROOT)
            val mimeType = if (extension.isNotEmpty()) {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            } else {
                null
            } ?: "*/*"

            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }.getOrNull()
    }

    fun queryLastUsedMap(context: Context, lookbackDays: Long = 90L): Map<String, Long> {
        if (!hasUsageStatsPermission(context)) return emptyMap()
        val usageStatsManager = context.getSystemService(UsageStatsManager::class.java) ?: return emptyMap()
        val safeDays = lookbackDays.coerceAtLeast(1L)
        val endMillis = System.currentTimeMillis()
        val startMillis = (endMillis - safeDays * 86_400_000L).coerceAtLeast(0L)

        val stats = runCatching {
            usageStatsManager.queryUsageStats(UsageStatsManager.INTERVAL_BEST, startMillis, endMillis)
        }.getOrNull().orEmpty()

        val result = mutableMapOf<String, Long>()
        for (stat in stats) {
            val pkg = stat.packageName ?: continue
            val lastUsed = stat.lastTimeUsed
            if (pkg.isBlank() || lastUsed <= 0L) continue
            val previous = result[pkg]
            if (previous == null || lastUsed > previous) {
                result[pkg] = lastUsed
            }
        }
        return result
    }

    fun copyTextToClipboard(context: Context, label: String, text: String): Boolean {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        return runCatching {
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
            true
        }.getOrDefault(false)
    }
}
