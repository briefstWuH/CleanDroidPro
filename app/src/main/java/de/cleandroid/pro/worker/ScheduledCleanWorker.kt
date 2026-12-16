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
import de.cleandroid.pro.data.local.AppSizeSnapshotEntity
import de.cleandroid.pro.data.local.CleanDroidDatabase
import de.cleandroid.pro.data.local.CleaningHistoryEntity
import de.cleandroid.pro.data.local.SettingsRepository
import de.cleandroid.pro.data.local.StorageSnapshotEntity
import de.cleandroid.pro.domain.cleaner.CacheCleanerGateway
import de.cleandroid.pro.domain.cleaner.CleaningOrchestrator
import de.cleandroid.pro.domain.cleaner.StorageMeter
import de.cleandroid.pro.domain.cleaner.TrimCachesCalculator
import de.cleandroid.pro.domain.model.CleaningExecutionReport
import de.cleandroid.pro.domain.model.ScheduleFrequency
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.domain.safety.QuarantineManager
import de.cleandroid.pro.domain.scanner.StorageScannerEngine
import de.cleandroid.pro.shizuku.ShizukuBridge
import de.cleandroid.pro.util.PermissionHelper
import de.cleandroid.pro.widget.StorageWidgetProvider
import de.cleandroid.pro.widget.WidgetSnapshotStore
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

        try {
            QuarantineManager.create(applicationContext, db.quarantineDao()).purgeExpired()

            val scanResult = scanner.runFullScan(
                excludedPackages = excludedPackages,
                excludedPaths = excludedPaths,
                largeFileThresholdBytes = settings.largeFileThresholdMb * 1024L * 1024L,
                oldApkDaysThreshold = settings.oldApkDaysThreshold,
                excludeWorkProfile = settings.excludeWorkProfileByDefault,
                tempFileMinAgeHours = settings.tempFileMinAgeHours,
                includeDuplicates = false,
                onProgress = {}
            )

            val shizukuReady = shizukuBridge.refreshConnectionState() == ShizukuConnectionState.CONNECTED_READY
            if (shizukuReady && settings.scheduleCleanAppCaches) {
                shizukuBridge.ensureCapabilitiesProbed()
            }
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

                    override suspend fun trimSystemCaches(targetBytes: Long): Pair<Boolean, String> {
                        val res = shizukuBridge.trimSystemCaches(targetBytes)
                        return res.success to res.output
                    }

                    override fun measureAppCaches(packages: Collection<String>): Map<String, Long> =
                        scanner.measureAppCaches(packages)

                    override fun isCacheOnlyKnownBlocked(): Boolean =
                        shizukuBridge.isCacheOnlyKnownBlocked()

                    override fun isTrimCachesSupported(): Boolean =
                        shizukuBridge.isTrimCachesSupported()

                    override fun isExternalCacheSupported(): Boolean =
                        shizukuBridge.isExternalCacheSupported()

                    override suspend fun clearExternalAppCache(
                        packageName: String,
                        excludedPackages: Set<String>,
                        managedProfilePackages: Set<String>
                    ): Pair<Boolean, String> {
                        val res = shizukuBridge.clearExternalAppCache(packageName, excludedPackages, managedProfilePackages)
                        return res.success to res.output
                    }
                },
                storageMeter = object : StorageMeter {
                    override fun availableBytes(): Long = scanner.measureAvailableDataBytes()
                },
                allowedStorageRoot = Environment.getExternalStorageDirectory()
            )

            val (trimTarget, trimEstimate) = TrimCachesCalculator.compute(
                availableBytes = scanner.measureAvailableDataBytes(),
                totalBytes = scanner.measureTotalDataBytes(),
                allAppCacheBytes = scanResult.apps.sumOf { it.cacheBytes }
            )

            // Scheduled background runs ONLY execute pre-approved safe categories (never manual-review items)
            val dryRunPlan = orchestrator.buildSafeDryRunPlan(
                apps = scanResult.apps,
                files = scanResult.files,
                excludedPackages = excludedPackages,
                excludedPaths = excludedPaths,
                includeAppCaches = settings.scheduleCleanAppCaches && shizukuReady,
                includeTempFiles = settings.scheduleCleanTempFiles,
                includeOldApks = settings.scheduleCleanOldApks,
                includeIncompleteDownloads = settings.scheduleCleanIncompleteDownloads,
                trimCachesTargetBytes = trimTarget,
                trimCachesEstimatedBytes = trimEstimate
            ).copy(dryRunReviewed = true)

            var report: CleaningExecutionReport? = null
            if (dryRunPlan.actions.isNotEmpty()) {
                val managedPackages = scanResult.apps.filter { it.isWorkProfileOrManaged }.map { it.packageName }.toSet()
                val cachedPkgs = scanResult.apps.filter { it.cacheBytes > 0L }.map { it.packageName }
                val executionReport = orchestrator.executeReviewedPlan(
                    plan = dryRunPlan,
                    excludedPackages = excludedPackages,
                    excludedPaths = excludedPaths,
                    managedProfilePackages = managedPackages,
                    oldApkAgeMillis = settings.oldApkDaysThreshold * DAY_MILLIS,
                    tempFileMinAgeMillis = settings.tempFileMinAgeHours * HOUR_MILLIS,
                    allCachedPackagesForTrimMeasurement = cachedPkgs
                )
                report = executionReport

                db.historyDao().insert(
                    CleaningHistoryEntity(
                        timestampMillis = executionReport.finishedAtMillis,
                        triggerSource = "WORK_MANAGER",
                        measuredFreedBytes = executionReport.measuredFreedBytes,
                        estimatedFreedBytes = executionReport.estimatedFreedBytes,
                        itemsCleanedCount = executionReport.succeededCount,
                        shizukuUsed = dryRunPlan.usesShizuku,
                        dryRunVerified = true,
                        summary = executionReport.summary
                    )
                )

                if (settings.notificationsEnabled && PermissionHelper.hasNotificationPermission(applicationContext)) {
                    postCompletionNotification(
                        applicationContext,
                        executionReport.measuredFreedBytes,
                        executionReport.succeededCount
                    )
                }
            }

            persistSnapshotsAndRefreshWidget(
                db = db,
                scanResult = scanResult,
                report = report
            )

            return Result.success()
        } finally {
            shizukuBridge.unbindService()
        }
    }

    private suspend fun persistSnapshotsAndRefreshWidget(
        db: CleanDroidDatabase,
        scanResult: de.cleandroid.pro.domain.model.FullScanResult,
        report: CleaningExecutionReport?
    ) {
        val overview = scanResult.storageOverview
        val snapshotTime = report?.finishedAtMillis ?: scanResult.timestampMillis
        val availableBytes = report?.availableAfterBytes ?: overview.availableBytes
        val usedBytes = if (report != null) {
            (overview.totalBytes - availableBytes).coerceAtLeast(0L)
        } else {
            overview.usedBytes
        }
        val cleanedEstimate = if (report != null) {
            if (report.failedCount == 0) report.estimatedFreedBytes
            else (report.deletedFilesBytes + report.measuredCacheDeltaBytes)
        } else {
            0L
        }
        val safeReclaimableBytes = (overview.safeReclaimableBytes - cleanedEstimate).coerceAtLeast(0L)

        val snapshotDao = db.snapshotDao()
        snapshotDao.insertSnapshot(
            StorageSnapshotEntity(
                timestampMillis = snapshotTime,
                totalBytes = overview.totalBytes,
                usedBytes = usedBytes,
                availableBytes = availableBytes,
                safeReclaimableBytes = safeReclaimableBytes
            )
        )

        val topApps = scanResult.apps
            .sortedByDescending { it.totalBytes }
            .take(TOP_APP_SNAPSHOT_LIMIT)
            .map { app ->
                AppSizeSnapshotEntity(
                    snapshotTimestampMillis = snapshotTime,
                    packageName = app.packageName,
                    appName = app.appName,
                    totalBytes = app.totalBytes,
                    cacheBytes = app.cacheBytes
                )
            }
        if (topApps.isNotEmpty()) {
            snapshotDao.insertAppSnapshots(topApps)
        }

        WidgetSnapshotStore.save(
            context = applicationContext,
            totalBytes = overview.totalBytes,
            usedBytes = usedBytes,
            availableBytes = availableBytes,
            safeReclaimableBytes = safeReclaimableBytes,
            updatedAtMillis = snapshotTime
        )
        StorageWidgetProvider.requestUpdate(applicationContext)
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "cleandroid_pro_scheduled_clean"
        private const val CHANNEL_ID = "cleandroid_cleaning_reports"
        private const val TOP_APP_SNAPSHOT_LIMIT = 30
        private const val HOUR_MILLIS = 60L * 60L * 1000L
        private const val DAY_MILLIS = 24L * HOUR_MILLIS

        fun schedule(
            context: Context,
            frequency: ScheduleFrequency,
            requireCharging: Boolean = false
        ) {
            val workManager = WorkManager.getInstance(context)
            if (frequency == ScheduleFrequency.OFF) {
                workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
                return
            }

            val intervalDays = if (frequency == ScheduleFrequency.DAILY) 1L else 7L
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .setRequiresDeviceIdle(true)
                .setRequiresCharging(requireCharging)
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
