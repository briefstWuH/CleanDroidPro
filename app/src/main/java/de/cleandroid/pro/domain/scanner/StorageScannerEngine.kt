package de.cleandroid.pro.domain.scanner

import android.app.admin.DevicePolicyManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.UserManager
import android.os.storage.StorageManager
import de.cleandroid.pro.domain.model.AppStorageInfo
import de.cleandroid.pro.domain.model.FullScanResult
import de.cleandroid.pro.domain.model.ScanCategory
import de.cleandroid.pro.domain.model.ScannedFileItem
import de.cleandroid.pro.domain.model.StorageOverview
import de.cleandroid.pro.domain.safety.FileSafetyGuard
import de.cleandroid.pro.util.PermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

data class ScanProgress(
    val phase: String,
    val progressFraction: Float
)

/**
 * Performs real Android storage inspection using:
 * - StatFs on Environment.getDataDirectory() for actual device capacity & free space
 * - StorageStatsManager (UUID_DEFAULT) for exact per-app APK, data, and cache sizes
 * - UserManager / DevicePolicyManager to identify & exclude Work Profiles / managed apps
 * - Safe non-destructive filesystem traversal over accessible user storage
 */
class StorageScannerEngine(private val context: Context) {

    fun measureAvailableDataBytes(): Long {
        val statFs = StatFs(Environment.getDataDirectory().path)
        return statFs.availableBytes
    }

    fun measureTotalDataBytes(): Long {
        val statFs = StatFs(Environment.getDataDirectory().path)
        return statFs.totalBytes
    }

    suspend fun runFullScan(
        excludedPackages: Set<String>,
        excludedPaths: Set<String>,
        largeFileThresholdBytes: Long,
        oldApkDaysThreshold: Long,
        excludeWorkProfile: Boolean,
        onProgress: (ScanProgress) -> Unit
    ): FullScanResult = withContext(Dispatchers.IO) {
        val warnings = mutableListOf<String>()
        val now = System.currentTimeMillis()

        onProgress(ScanProgress("Gerätespeicher wird ausgelesen…", 0.08f))
        val totalBytes = measureTotalDataBytes()
        val availableBytes = measureAvailableDataBytes()
        val usedBytes = (totalBytes - availableBytes).coerceAtLeast(0L)

        // 1. Scan installed apps via StorageStatsManager
        onProgress(ScanProgress("App-Caches via StorageStatsManager analysieren…", 0.22f))
        val apps = scanInstalledApps(
            excludedPackages = excludedPackages,
            excludeWorkProfile = excludeWorkProfile,
            warnings = warnings
        )

        // 2. Scan accessible external storage
        onProgress(ScanProgress("Dateisystem nach Temp, APKs & Downloads durchsuchen…", 0.48f))
        val scannedFiles = mutableListOf<ScannedFileItem>()
        val duplicateCandidates = mutableListOf<File>()

        if (PermissionHelper.hasAllFilesAccess()) {
            val storageRoot = Environment.getExternalStorageDirectory()
            val installedPackageSet = apps.map { it.packageName }.toSet()

            walkUserStorage(
                root = storageRoot,
                nowMillis = now,
                excludedPaths = excludedPaths,
                installedPackages = installedPackageSet,
                largeFileThresholdBytes = largeFileThresholdBytes,
                oldApkAgeMillis = oldApkDaysThreshold * 24L * 60L * 60L * 1000L,
                outFiles = scannedFiles,
                duplicateCandidates = duplicateCandidates
            )
        } else {
            warnings.add(
                "All-Files-Zugriff (MANAGE_EXTERNAL_STORAGE) fehlt: Dateisystem-Scan eingeschränkt."
            )
        }

        // 3. Two-pass SHA-256 duplicate detection
        onProgress(ScanProgress("Duplikate über Dateigröße & SHA-256 prüfen…", 0.78f))
        val duplicates = if (duplicateCandidates.isNotEmpty()) {
            DuplicateDetector.findDuplicates(duplicateCandidates) { processed, total ->
                val frac = 0.78f + (0.18f * (processed.toFloat() / total.coerceAtLeast(1)))
                onProgress(ScanProgress("SHA-256 Prüfung ($processed/$total)…", frac))
            }
        } else {
            emptyList()
        }

        val safeFileBytes = scannedFiles
            .filter { it.eligibleForSafeAutoClean }
            .sumOf { it.sizeBytes }
        val safeCacheBytes = apps
            .filter { it.cacheCleanable }
            .sumOf { it.cacheBytes }
        val reviewBytes = scannedFiles
            .filter { !it.eligibleForSafeAutoClean && !it.isProtected && !it.isExcluded }
            .sumOf { it.sizeBytes } + duplicates.sumOf { it.potentialSavingsBytes }

        onProgress(ScanProgress("Analyse abgeschlossen", 1.0f))

        FullScanResult(
            timestampMillis = now,
            storageOverview = StorageOverview(
                totalBytes = totalBytes,
                usedBytes = usedBytes,
                availableBytes = availableBytes,
                safeReclaimableBytes = safeFileBytes + safeCacheBytes,
                reviewableBytes = reviewBytes
            ),
            apps = apps.sortedByDescending { it.totalBytes },
            files = scannedFiles.sortedByDescending { it.sizeBytes },
            duplicateGroups = duplicates,
            warnings = warnings
        )
    }

    private suspend fun scanInstalledApps(
        excludedPackages: Set<String>,
        excludeWorkProfile: Boolean,
        warnings: MutableList<String>
    ): List<AppStorageInfo> {
        val pm = context.packageManager
        val hasUsageStats = PermissionHelper.hasUsageStatsPermission(context)
        if (!hasUsageStats) {
            warnings.add(
                "Nutzungszugriff (PACKAGE_USAGE_STATS) fehlt: App-Cache-Größen können nicht aus StorageStatsManager gelesen werden."
            )
        }

        val storageStatsManager = context.getSystemService(StorageStatsManager::class.java)
        val userManager = context.getSystemService(UserManager::class.java)
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val currentUser = Process.myUserHandle()
        val hasManagedProfile = userManager?.userProfiles?.size?.let { it > 1 } == true

        val installedApps = pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
        val results = ArrayList<AppStorageInfo>(installedApps.size)

        for (appInfo in installedApps) {
            coroutineContext.ensureActive()
            val pkg = appInfo.packageName
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isManaged = excludeWorkProfile && (
                dpm?.isProfileOwnerApp(pkg) == true ||
                    dpm?.isDeviceOwnerApp(pkg) == true ||
                    (hasManagedProfile && pkg.contains("work", ignoreCase = true) && isSystem)
                )

            var appBytes = 0L
            var dataBytes = 0L
            var cacheBytes = 0L

            if (hasUsageStats && storageStatsManager != null) {
                runCatching {
                    val stats = storageStatsManager.queryStatsForPackage(
                        StorageManager.UUID_DEFAULT,
                        pkg,
                        currentUser
                    )
                    appBytes = stats.appBytes
                    dataBytes = stats.dataBytes
                    cacheBytes = stats.cacheBytes
                }
            }

            val label = runCatching { pm.getApplicationLabel(appInfo).toString() }.getOrDefault(pkg)
            results.add(
                AppStorageInfo(
                    packageName = pkg,
                    appName = label,
                    appBytes = appBytes,
                    dataBytes = dataBytes,
                    cacheBytes = cacheBytes,
                    isSystemApp = isSystem,
                    isWorkProfileOrManaged = isManaged,
                    isExcluded = pkg in excludedPackages || pkg == context.packageName
                )
            )
        }
        return results
    }

    private suspend fun walkUserStorage(
        root: File,
        nowMillis: Long,
        excludedPaths: Set<String>,
        installedPackages: Set<String>,
        largeFileThresholdBytes: Long,
        oldApkAgeMillis: Long,
        outFiles: MutableList<ScannedFileItem>,
        duplicateCandidates: MutableList<File>
    ) {
        if (!root.exists() || !root.isDirectory) return

        // Detect potential orphaned package directories under Android/media (strictly manual review)
        val androidMedia = File(root, "Android/media")
        if (androidMedia.exists() && androidMedia.isDirectory) {
            androidMedia.listFiles()?.forEach { dir ->
                coroutineContext.ensureActive()
                if (dir.isDirectory && dir.name.contains('.') && dir.name !in installedPackages) {
                    val dirSize = calculateDirectorySize(dir)
                    outFiles.add(
                        ScannedFileItem(
                            path = dir.absolutePath,
                            name = dir.name,
                            sizeBytes = dirSize,
                            lastModifiedMillis = dir.lastModified(),
                            category = ScanCategory.ORPHANED_DIR,
                            reason = "Paket '${dir.name}' nicht mehr installiert – verwaistes Verzeichnis (manuelle Prüfung).",
                            isProtected = false,
                            isExcluded = excludedPaths.any { dir.absolutePath.startsWith(it, ignoreCase = true) },
                            isDirectory = true
                        )
                    )
                }
            }
        }

        // Iterative DFS (no unbounded recursion, never descends into Android/data or Android/obb)
        val stack = ArrayDeque<File>()
        stack.add(root)

        while (stack.isNotEmpty()) {
            coroutineContext.ensureActive()
            val current = stack.removeLast()
            val normalizedLower = current.absolutePath.lowercase()

            if (normalizedLower.endsWith("/android/data") || normalizedLower.endsWith("/android/obb")) {
                continue
            }

            val children = current.listFiles() ?: continue
            for (child in children) {
                coroutineContext.ensureActive()
                if (child.isDirectory) {
                    // Skip hidden system/trash markers and symlinks
                    val isSymlink = runCatching {
                        child.canonicalPath != child.toPath().normalize().toString()
                    }.getOrDefault(true)
                    if (!isSymlink) {
                        stack.add(child)
                    }
                    continue
                }

                val size = child.length()
                val age = (nowMillis - child.lastModified()).coerceAtLeast(0L)
                val verdict = FileSafetyGuard.evaluatePath(
                    rawPath = child.absolutePath,
                    fileSizeBytes = size,
                    ageMillis = age,
                    excludedPaths = excludedPaths,
                    largeFileThresholdBytes = largeFileThresholdBytes,
                    oldApkAgeMillis = oldApkAgeMillis
                )

                // Collect duplicate candidates across non-excluded user files >= 16 KB
                if (size >= 16L * 1024L && !excludedPaths.any { child.absolutePath.startsWith(it, ignoreCase = true) }) {
                    duplicateCandidates.add(child)
                }

                if (verdict.category != ScanCategory.UNKNOWN_REVIEW || size >= 1024L * 1024L) {
                    outFiles.add(
                        ScannedFileItem(
                            path = verdict.normalizedPath,
                            name = child.name,
                            sizeBytes = size,
                            lastModifiedMillis = child.lastModified(),
                            category = verdict.category,
                            reason = verdict.reason,
                            isProtected = verdict.isProtected,
                            isExcluded = excludedPaths.any { verdict.normalizedPath.startsWith(it, ignoreCase = true) }
                        )
                    )
                }
            }
        }
    }

    private fun calculateDirectorySize(dir: File): Long {
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.add(dir)
        while (stack.isNotEmpty()) {
            val f = stack.removeLast()
            f.listFiles()?.forEach { child ->
                if (child.isDirectory) stack.add(child) else total += child.length()
            }
        }
        return total
    }
}
