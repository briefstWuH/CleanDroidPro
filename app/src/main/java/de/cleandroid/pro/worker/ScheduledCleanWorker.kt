package de.cleandroid.pro.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.cleandroid.pro.R
import de.cleandroid.pro.data.local.CleanDroidDatabase
import de.cleandroid.pro.data.local.CleaningHistoryEntity
import de.cleandroid.pro.data.local.SettingsRepository
import de.cleandroid.pro.domain.cleaner.CacheCleanerGateway
import de.cleandroid.pro.domain.cleaner.CleaningOrchestrator
import de.cleandroid.pro.domain.cleaner.StorageMeter
import de.cleandroid.pro.domain.model.ScheduleFrequency
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.domain.scanner.StorageScannerEngine
import de.cleandroid.pro.shizuku.ShizukuBridge
import de.cleandroid.pro.util.PermissionHelper
import java.util.concurrent.TimeUnit

class ScheduledCleanWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val settingsRepo = SettingsRepository(applicationContext)
        val settings = settingsRepo.currentSettings()
        if (settings.scheduleFrequency == ScheduleFrequency.OFF) {
            return Result.success()
        }

        val db = CleanDroidDatabase.getInstance(applicationContext)
        val exclusions = db.exclusionDao().getAllRulesSnapshot()
        val excludedPackages = exclusions.filter { it.ruleType == "PACKAGE" }.map { it.targetValue }.toSet()
        val excludedPaths = exclusions.filter { it.ruleType == "PATH" }.map { it.targetValue }.toSet()

        val shizukuBridge = ShizukuBridge(applicationContext)
        val scanner = StorageScannerEngine(applicationContext)

        val scanResult = scanner.runFullScan(
            excludedPackages = excludedPackages,
            excludedPaths = excludedPaths,
            largeFileThresholdBytes = settings.largeFileThresholdMb * 1024L * 1024L,
            oldApkDaysThreshold = settings.oldApkDaysThreshold,
            excludeWorkProfile = settings.excludeWorkProfileByDefault,
            onProgress = {}
        )

        val orchestrator = CleaningOrchestrator(
            cacheGateway = object : CacheCleanerGateway {
                override fun currentShizukuState(): ShizukuConnectionState = shizukuBridge.refreshConnectionState()
                override suspend fun clearAppCacheOnly(
                    packageName: String,
                    excludedPackages: Set<String>,
                    managedProfilePackages: Set<String>
                ): Pair<Boolean, String> {
                    val res = shizukuBridge.clearPackageCacheOnly(packageName, excludedPackages, managedProfilePackages)
                    return res.success to res.output
                }
            },
            storageMeter = object : StorageMeter {
                override fun availableBytes(): Long = scanner.measureAvailableDataBytes()
            },
            allowedStorageRoot = Environment.getExternalStorageDirectory()
        )

        // Scheduled background runs ONLY execute pre-approved safe categories (never manual-review items)
        val dryRunPlan = orchestrator.buildSafeDryRunPlan(
            apps = scanResult.apps,
            files = scanResult.files,
            excludedPackages = excludedPackages,
            excludedPaths = excludedPaths,
            includeAppCaches = shizukuBridge.refreshConnectionState() == ShizukuConnectionState.CONNECTED_READY
        ).copy(dryRunReviewed = true)

        if (dryRunPlan.actions.isEmpty()) {
            return Result.success()
        }

        val managedPackages = scanResult.apps.filter { it.isWorkProfileOrManaged }.map { it.packageName }.toSet()
        val report = orchestrator.executeReviewedPlan(
            plan = dryRunPlan,
            excludedPackages = excludedPackages,
            excludedPaths = excludedPaths,
            managedProfilePackages = managedPackages
        )

        db.historyDao().insert(
            CleaningHistoryEntity(
                timestampMillis = report.finishedAtMillis,
                triggerSource = "WORK_MANAGER",
                measuredFreedBytes = report.measuredFreedBytes,
                estimatedFreedBytes = report.estimatedFreedBytes,
                itemsCleanedCount = report.succeededCount,
                shizukuUsed = dryRunPlan.usesShizuku,
                dryRunVerified = true,
                summary = report.summary
            )
        )

        if (settings.notificationsEnabled && PermissionHelper.hasNotificationPermission(applicationContext)) {
            postCompletionNotification(applicationContext, report.measuredFreedBytes, report.succeededCount)
        }

        return Result.success()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "cleandroid_pro_scheduled_clean"
        private const val CHANNEL_ID = "cleandroid_cleaning_reports"

        fun schedule(context: Context, frequency: ScheduleFrequency) {
            val workManager = WorkManager.getInstance(context)
            if (frequency == ScheduleFrequency.OFF) {
                workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
                return
            }

            val intervalDays = if (frequency == ScheduleFrequency.DAILY) 1L else 7L
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresDeviceIdle(true)
                .build()

            val request = PeriodicWorkRequestBuilder<ScheduledCleanWorker>(intervalDays, TimeUnit.DAYS)
                .setConstraints(constraints)
                .build()

            workManager.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun postCompletionNotification(context: Context, freedBytes: Long, cleanedCount: Int) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.notification_channel_desc)
            }
            manager.createNotificationChannel(channel)

            val mb = freedBytes / (1024.0 * 1024.0)
            val sizeLabel = if (mb >= 1024.0) "%.2f GB".format(mb / 1024.0) else "%.1f MB".format(mb)

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_manage)
                .setContentTitle("CleanDroid Pro: Bereinigung abgeschlossen")
                .setContentText("$sizeLabel real freigegeben ($cleanedCount sichere Elemente bereinigt).")
                .setAutoCancel(true)
                .build()

            manager.notify(1802, notification)
        }
    }
}
