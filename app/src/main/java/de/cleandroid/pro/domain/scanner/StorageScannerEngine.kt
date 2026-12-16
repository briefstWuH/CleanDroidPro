package de.cleandroid.pro.domain.scanner

import android.app.admin.DevicePolicyManager
import android.app.usage.StorageStats
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.UserHandle
import android.os.UserManager
import android.os.storage.StorageManager
import de.cleandroid.pro.domain.model.AppStorageInfo
import de.cleandroid.pro.domain.model.DuplicateGroup
import de.cleandroid.pro.domain.model.FolderSizeInfo
import de.cleandroid.pro.domain.model.FullScanResult
import de.cleandroid.pro.domain.model.MessengerMediaGroup
import de.cleandroid.pro.domain.model.ScanCategory
import de.cleandroid.pro.domain.model.ScannedFileItem
import de.cleandroid.pro.domain.model.StorageOverview
import de.cleandroid.pro.domain.safety.FileSafetyGuard
import de.cleandroid.pro.domain.safety.ShellCommandValidator
import de.cleandroid.pro.util.PermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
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
 * - Safe non-destructive single-pass filesystem traversal over accessible user storage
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

    /**
     * Reads current cacheBytes via StorageStatsManager for each package when usage-stats
     * permission is granted. Returns empty map if permission or system service is unavailable.
     */
    fun measureAppCaches(packages: Collection<String>): Map<String, Long> {
        if (packages.isEmpty() || !PermissionHelper.hasUsageStatsPermission(context)) {
            return emptyMap()
        }
        val storageStatsManager = context.getSystemService(StorageStatsManager::class.java) ?: return emptyMap()
        val currentUser = Process.myUserHandle() ?: return emptyMap()
        val results = LinkedHashMap<String, Long>(packages.size)

        for (pkg in packages) {
            if (pkg.isBlank() || pkg in results) continue
            queryPackageStats(storageStatsManager, pkg, currentUser)?.let { stats ->
                results[pkg] = stats.cacheBytes.coerceAtLeast(0L)
            }
        }
        return results
    }

    private fun queryPackageStats(
        storageStatsManager: StorageStatsManager,
        packageName: String,
        user: UserHandle
    ): StorageStats? = runCatching {
        storageStatsManager.queryStatsForPackage(
            StorageManager.UUID_DEFAULT,
            packageName,
            user
        )
    }.getOrNull()

    suspend fun runFullScan(
        excludedPackages: Set<String>,
        excludedPaths: Set<String>,
        largeFileThresholdBytes: Long,
        oldApkDaysThreshold: Long,
        excludeWorkProfile: Boolean,
        tempFileMinAgeHours: Long = 24L,
        includeDuplicates: Boolean = true,
        onProgress: (ScanProgress) -> Unit
    ): FullScanResult = withContext(Dispatchers.IO) {
        val warnings = mutableListOf<String>()
        val now = System.currentTimeMillis()
        val tempFileMinAgeMillis = tempFileMinAgeHours.coerceAtLeast(0L) * 3_600_000L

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

        // 2. Scan accessible external storage in a single pass
        onProgress(ScanProgress("Dateisystem nach Temp, APKs, Ordnern & Medien durchsuchen…", 0.48f))
        val scannedFiles = mutableListOf<ScannedFileItem>()
        val duplicateCandidates = mutableListOf<File>()
        var topFolders: List<FolderSizeInfo> = emptyList()
        var messengerGroups: List<MessengerMediaGroup> = emptyList()

        if (PermissionHelper.hasAllFilesAccess()) {
            val storageRoot = Environment.getExternalStorageDirectory()
            val installedPackageSet = apps.map { it.packageName }.toSet()

            val walkResult = walkUserStorage(
                root = storageRoot,
                nowMillis = now,
                excludedPaths = excludedPaths,
                installedPackages = installedPackageSet,
                largeFileThresholdBytes = largeFileThresholdBytes,
                oldApkAgeMillis = oldApkDaysThreshold * 24L * 60L * 60L * 1000L,
                tempFileMinAgeMillis = tempFileMinAgeMillis,
                includeDuplicates = includeDuplicates,
                outFiles = scannedFiles,
                duplicateCandidates = duplicateCandidates
            )
            topFolders = walkResult.topFolders
            messengerGroups = walkResult.messengerGroups
        } else {
            warnings.add(
                "All-Files-Zugriff (MANAGE_EXTERNAL_STORAGE) fehlt: Dateisystem-Scan eingeschränkt."
            )
        }

        // 3. Optional three-stage SHA-256 duplicate detection
        val duplicates = if (includeDuplicates && duplicateCandidates.isNotEmpty()) {
            onProgress(ScanProgress("Duplikate über Dateigröße & SHA-256 prüfen…", 0.78f))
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
        val safeCacheBytes = ScannerAggregationHelper.calculateSafeCacheBytes(apps)
        val reviewBytes = ScannerAggregationHelper.calculateReviewableBytes(
            scannedFiles = scannedFiles,
            duplicates = duplicates,
            messengerGroups = messengerGroups
        )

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
            warnings = warnings,
            topFolders = topFolders,
            messengerGroups = messengerGroups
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

        val usageMap = PermissionHelper.queryLastUsedMap(context)
        val storageStatsManager = context.getSystemService(StorageStatsManager::class.java)
        val userManager = context.getSystemService(UserManager::class.java)
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val currentUser = Process.myUserHandle()
        val hasManagedProfile = userManager?.userProfiles?.size?.let { it > 1 } == true

        val installedApps = pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
        val results = ArrayList<AppStorageInfo>(installedApps.size)

        installedApps.forEachIndexed { index, appInfo ->
            coroutineContext.ensureActive()
            if (index % 25 == 24) yield()
            val pkg = appInfo.packageName
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val appUser = runCatching { UserHandle.getUserHandleForUid(appInfo.uid) }.getOrNull()
            val isManaged = ScannerAggregationHelper.isWorkProfileOrManagedApp(
                excludeWorkProfile = excludeWorkProfile,
                isProfileOwner = dpm?.isProfileOwnerApp(pkg) == true,
                isDeviceOwner = dpm?.isDeviceOwnerApp(pkg) == true,
                hasManagedProfile = hasManagedProfile,
                isDifferentUserHandle = currentUser != null && appUser != null && appUser != currentUser
            )

            var appBytes = 0L
            var dataBytes = 0L
            var cacheBytes = 0L

            if (hasUsageStats && storageStatsManager != null && currentUser != null) {
                queryPackageStats(storageStatsManager, pkg, currentUser)?.let { stats ->
                    appBytes = stats.appBytes
                    dataBytes = stats.dataBytes
                    cacheBytes = stats.cacheBytes
                }
            }

            val label = runCatching { pm.getApplicationLabel(appInfo).toString() }.getOrDefault(pkg)
            val isResourceOverlay = appInfo.isResourceOverlay || pkg.contains(".auto_generated_rro")
            results.add(
                AppStorageInfo(
                    packageName = pkg,
                    appName = label,
                    appBytes = appBytes,
                    dataBytes = dataBytes,
                    cacheBytes = cacheBytes,
                    isSystemApp = isSystem,
                    isWorkProfileOrManaged = isManaged,
                    isExcluded = pkg in excludedPackages || pkg == context.packageName,
                    isProtectedSystemPackage = ShellCommandValidator.isProtectedPackage(pkg) || isResourceOverlay,
                    lastUsedMillis = usageMap[pkg]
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
        tempFileMinAgeMillis: Long,
        includeDuplicates: Boolean,
        outFiles: MutableList<ScannedFileItem>,
        duplicateCandidates: MutableList<File>
    ): ScannerAggregationHelper.StorageWalkResult {
        return ScannerAggregationHelper.walkStorageDirectory(
            root = root,
            nowMillis = nowMillis,
            excludedPaths = excludedPaths,
            installedPackages = installedPackages,
            largeFileThresholdBytes = largeFileThresholdBytes,
            oldApkAgeMillis = oldApkAgeMillis,
            tempFileMinAgeMillis = tempFileMinAgeMillis,
            includeDuplicates = includeDuplicates,
            outFiles = outFiles,
            duplicateCandidates = duplicateCandidates,
            dirSizeCalculator = ::calculateDirectorySize
        )
    }

    private suspend fun calculateDirectorySize(dir: File): Long =
        ScannerAggregationHelper.calculateDirectorySize(dir)
}

internal object ScannerAggregationHelper {

    const val DEFAULT_MAX_DIR_DEPTH = 16
    const val DEFAULT_TOP_FOLDERS_LIMIT = 20
    private const val MIN_DUPLICATE_CANDIDATE_BYTES = 16L * 1024L
    private const val MIN_UNKNOWN_LARGE_DISPLAY_BYTES = 1024L * 1024L

    private val PROTECTED_EMPTY_ROOT_NAMES = setOf(
        "android",
        "dcim",
        "pictures",
        "movies",
        "documents",
        "music",
        "download",
        "downloads",
        "recordings",
        "podcasts",
        "audiobooks",
        "alarms",
        "ringtones",
        "notifications"
    )

    private val AUDIO_EXTENSIONS = setOf("opus", "ogg", "m4a", "aac", "amr", "mp3", "wav", "flac")
    private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "mov", "avi", "webm", "3gp")
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "dng")
    private val DOCUMENT_EXTENSIONS = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "txt", "md", "csv", "epub", "zip", "rar", "7z"
    )

    data class FolderStatsAccumulator(
        var sizeBytes: Long = 0L,
        var fileCount: Int = 0
    )

    data class MessengerClassification(
        val appLabel: String,
        val bucketLabel: String
    )

    data class StorageWalkResult(
        val topFolders: List<FolderSizeInfo>,
        val messengerGroups: List<MessengerMediaGroup>
    )

    fun normalizePath(rawPath: String): String =
        rawPath.trim().replace(Regex("/+"), "/")

    fun relativePath(root: File, target: File): String {
        val normRoot = root.toPath().toAbsolutePath().normalize()
        val normTarget = target.toPath().toAbsolutePath().normalize()
        if (normTarget == normRoot || !normTarget.startsWith(normRoot)) return ""
        return normRoot.relativize(normTarget).toString().replace('\\', '/')
    }

    fun isSymbolicLink(file: File): Boolean =
        runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(true)

    fun isWorkProfileOrManagedApp(
        excludeWorkProfile: Boolean,
        isProfileOwner: Boolean,
        isDeviceOwner: Boolean,
        hasManagedProfile: Boolean,
        isDifferentUserHandle: Boolean
    ): Boolean {
        if (!excludeWorkProfile) return false
        return isProfileOwner || isDeviceOwner || (hasManagedProfile && isDifferentUserHandle)
    }

    private const val ONE_CLICK_MIN_APP_CACHE_BYTES = 1_048_576L

    fun calculateSafeCacheBytes(apps: List<AppStorageInfo>): Long =
        apps.filter { !it.isSystemApp && it.cacheCleanable && it.cacheBytes >= ONE_CLICK_MIN_APP_CACHE_BYTES }
            .sumOf { it.cacheBytes }

    /**
     * Symlink-safe iterative directory size calculation with coroutine cancellation and depth cap.
     */
    suspend fun calculateDirectorySize(
        dir: File,
        maxDepth: Int = DEFAULT_MAX_DIR_DEPTH
    ): Long {
        if (!dir.exists() || !dir.isDirectory || isSymbolicLink(dir)) return 0L
        var total = 0L
        val visitedDirs = HashSet<Path>()
        runCatching { dir.canonicalFile.toPath() }.getOrNull()?.let { visitedDirs.add(it) }

        val stack = ArrayDeque<Pair<File, Int>>()
        stack.add(dir to 0)

        while (stack.isNotEmpty()) {
            coroutineContext.ensureActive()
            val (current, depth) = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                coroutineContext.ensureActive()
                if (isSymbolicLink(child)) continue
                if (child.isDirectory) {
                    if (depth < maxDepth) {
                        val canonical = runCatching { child.canonicalFile.toPath() }.getOrNull()
                        if (canonical == null || visitedDirs.add(canonical)) {
                            stack.add(child to (depth + 1))
                        }
                    }
                } else if (child.isFile) {
                    total += child.length().coerceAtLeast(0L)
                }
            }
        }
        return total
    }

    fun isProtectedAppPrivateRelativePath(relativePath: String): Boolean {
        val lower = relativePath.trim('/').replace('\\', '/').lowercase()
        return lower == "android/data" ||
            lower.startsWith("android/data/") ||
            lower == "android/obb" ||
            lower.startsWith("android/obb/")
    }

    fun isReportableEmptyDir(relativePath: String): Boolean {
        val segments = relativePath
            .replace('\\', '/')
            .split('/')
            .filter { it.isNotBlank() }
        if (segments.isEmpty()) return false
        if (segments.any { it.startsWith(".") }) return false

        val normalizedLower = segments.joinToString("/").lowercase()
        if (isProtectedAppPrivateRelativePath(normalizedLower)) return false
        if (normalizedLower == "android/media") return false
        if (segments.size == 1 && segments[0].lowercase() in PROTECTED_EMPTY_ROOT_NAMES) return false

        return true
    }

    fun accumulateTopFolderStats(
        relativeFilePath: String,
        fileSizeBytes: Long,
        statsByRelativeFolder: MutableMap<String, FolderStatsAccumulator>
    ) {
        val segments = relativeFilePath
            .replace('\\', '/')
            .split('/')
            .filter { it.isNotBlank() }
        if (segments.size <= 1) return

        val dirSegments = segments.dropLast(1)
        val keys = ArrayList<String>(3)
        keys.add(dirSegments[0])
        if (dirSegments.size >= 2) {
            keys.add("${dirSegments[0]}/${dirSegments[1]}")
        }
        if (dirSegments.size >= 3 &&
            dirSegments[0].equals("android", ignoreCase = true) &&
            dirSegments[1].equals("media", ignoreCase = true)
        ) {
            keys.add("${dirSegments[0]}/${dirSegments[1]}/${dirSegments[2]}")
        }

        val safeBytes = fileSizeBytes.coerceAtLeast(0L)
        for (key in keys) {
            val acc = statsByRelativeFolder.getOrPut(key) { FolderStatsAccumulator() }
            acc.sizeBytes += safeBytes
            acc.fileCount += 1
        }
    }

    fun finalizeTopFolders(
        root: File,
        statsByRelativeFolder: Map<String, FolderStatsAccumulator>,
        limit: Int = DEFAULT_TOP_FOLDERS_LIMIT
    ): List<FolderSizeInfo> {
        return statsByRelativeFolder.entries
            .asSequence()
            .filter { it.value.sizeBytes > 0L }
            .map { (relativeFolder, stats) ->
                FolderSizeInfo(
                    path = normalizePath(File(root, relativeFolder).absolutePath),
                    displayName = relativeFolder,
                    sizeBytes = stats.sizeBytes,
                    fileCount = stats.fileCount
                )
            }
            .sortedWith(
                compareByDescending<FolderSizeInfo> { it.sizeBytes }
                    .thenByDescending { it.fileCount }
                    .thenBy { it.displayName }
            )
            .take(limit.coerceAtLeast(0))
            .toList()
    }

    fun classifyMessengerMedia(
        relativeFilePath: String,
        fileName: String = relativeFilePath.substringAfterLast('/')
    ): MessengerClassification? {
        if (fileName.equals(".nomedia", ignoreCase = true)) return null

        val segments = relativeFilePath
            .replace('\\', '/')
            .split('/')
            .filter { it.isNotBlank() }
        if (segments.size < 2) return null

        val lowerDirSegments = segments.dropLast(1).map { it.lowercase() }
        if (lowerDirSegments.isEmpty()) return null

        val (appLabel, bucketDirSegments) = when {
            // Android/media/com.whatsapp/WhatsApp/Media/...
            lowerDirSegments.size >= 5 &&
                lowerDirSegments[0] == "android" &&
                lowerDirSegments[1] == "media" &&
                lowerDirSegments[2] == "com.whatsapp" &&
                lowerDirSegments[3] == "whatsapp" &&
                lowerDirSegments[4] == "media" ->
                "WhatsApp" to lowerDirSegments.drop(5)

            // Android/media/com.whatsapp.w4b/WhatsApp Business/Media/...
            lowerDirSegments.size >= 5 &&
                lowerDirSegments[0] == "android" &&
                lowerDirSegments[1] == "media" &&
                lowerDirSegments[2] == "com.whatsapp.w4b" &&
                lowerDirSegments[3] == "whatsapp business" &&
                lowerDirSegments[4] == "media" ->
                "WhatsApp" to lowerDirSegments.drop(5)

            // Legacy WhatsApp/Media/...
            lowerDirSegments.size >= 2 &&
                lowerDirSegments[0] == "whatsapp" &&
                lowerDirSegments[1] == "media" ->
                "WhatsApp" to lowerDirSegments.drop(2)

            // Android/media/org.telegram.messenger/...
            lowerDirSegments.size >= 3 &&
                lowerDirSegments[0] == "android" &&
                lowerDirSegments[1] == "media" &&
                (lowerDirSegments[2] == "org.telegram.messenger" ||
                    lowerDirSegments[2].startsWith("org.telegram.messenger.")) ->
                "Telegram" to lowerDirSegments.drop(3)

            // Download/Telegram/...
            lowerDirSegments.size >= 2 &&
                (lowerDirSegments[0] == "download" || lowerDirSegments[0] == "downloads") &&
                lowerDirSegments[1] == "telegram" ->
                "Telegram" to lowerDirSegments.drop(2)

            // Telegram/...
            lowerDirSegments[0] == "telegram" ->
                "Telegram" to lowerDirSegments.drop(1)

            // Download/Signal/...
            lowerDirSegments.size >= 2 &&
                (lowerDirSegments[0] == "download" || lowerDirSegments[0] == "downloads") &&
                lowerDirSegments[1] == "signal" ->
                "Signal" to lowerDirSegments.drop(2)

            // Signal/...
            lowerDirSegments[0] == "signal" ->
                "Signal" to lowerDirSegments.drop(1)

            else -> return null
        }

        val bucketLabel = resolveMessengerBucket(bucketDirSegments, fileName)
        return MessengerClassification(appLabel = appLabel, bucketLabel = bucketLabel)
    }

    private fun resolveMessengerBucket(bucketDirSegments: List<String>, fileName: String): String {
        if (bucketDirSegments.any { it == "sent" }) {
            return "Gesendete Medien"
        }
        if (bucketDirSegments.any {
                it.contains("voice") || it.contains("ptt") || it.contains("sprachnachricht") || it.contains("audio")
            }
        ) {
            return "Sprachnachrichten"
        }
        if (bucketDirSegments.any { it.contains("video") || it.contains("gif") }) {
            return "Videos"
        }
        if (bucketDirSegments.any {
                it.contains("image") || it.contains("photo") || it.contains("bilder") || it.contains("sticker")
            }
        ) {
            return "Bilder"
        }
        if (bucketDirSegments.any { it.contains("document") || it.contains("doc") }) {
            return "Dokumente"
        }

        val extension = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        return when (extension) {
            in AUDIO_EXTENSIONS -> "Sprachnachrichten"
            in VIDEO_EXTENSIONS -> "Videos"
            in IMAGE_EXTENSIONS -> "Bilder"
            in DOCUMENT_EXTENSIONS -> "Dokumente"
            else -> "Sonstige"
        }
    }

    fun finalizeMessengerGroups(
        groupedItems: Map<MessengerClassification, List<ScannedFileItem>>
    ): List<MessengerMediaGroup> {
        return groupedItems.entries
            .asSequence()
            .filter { it.value.isNotEmpty() }
            .map { (key, items) ->
                val sortedFiles = items.sortedByDescending { it.sizeBytes }
                MessengerMediaGroup(
                    appLabel = key.appLabel,
                    bucketLabel = key.bucketLabel,
                    totalBytes = sortedFiles.sumOf { it.sizeBytes },
                    files = sortedFiles
                )
            }
            .sortedWith(
                compareByDescending<MessengerMediaGroup> { it.totalBytes }
                    .thenBy { it.appLabel }
                    .thenBy { it.bucketLabel }
            )
            .toList()
    }

    /**
     * Computes reviewable bytes without double-counting files that appear in multiple sections
     * (e.g., LARGE_FILE + DuplicateGroup, or scannedFiles + MessengerMediaGroup).
     */
    fun calculateReviewableBytes(
        scannedFiles: List<ScannedFileItem>,
        duplicates: List<DuplicateGroup>,
        messengerGroups: List<MessengerMediaGroup>
    ): Long {
        val duplicatePaths = duplicates
            .asSequence()
            .flatMap { it.files.asSequence() }
            .map { normalizePath(it.path) }
            .toSet()

        val reviewableScannedFiles = scannedFiles.filter { item ->
            !item.eligibleForSafeAutoClean &&
                !item.isProtected &&
                !item.isExcluded &&
                normalizePath(item.path) !in duplicatePaths
        }

        val countedPaths = HashSet<String>(
            duplicatePaths.size + scannedFiles.size
        )
        countedPaths.addAll(duplicatePaths)
        for (item in reviewableScannedFiles) {
            countedPaths.add(normalizePath(item.path))
        }
        for (item in scannedFiles) {
            if (item.eligibleForSafeAutoClean) {
                countedPaths.add(normalizePath(item.path))
            }
        }

        val countedDirPrefixes = reviewableScannedFiles
            .asSequence()
            .filter { it.isDirectory }
            .map { normalizePath(it.path).trimEnd('/') }
            .filter { it.isNotEmpty() }
            .toList()

        val scannedReviewBytes = reviewableScannedFiles.sumOf { it.sizeBytes }
        val duplicateSavingsBytes = duplicates.sumOf { it.potentialSavingsBytes }

        val countedMessengerPaths = HashSet<String>()
        var messengerBytes = 0L
        for (group in messengerGroups) {
            for (file in group.files) {
                val normPath = normalizePath(file.path)
                val insideCountedDir = countedDirPrefixes.any { prefix ->
                    normPath.equals(prefix, ignoreCase = true) ||
                        normPath.startsWith("$prefix/", ignoreCase = true)
                }
                if (!file.isProtected &&
                    !file.isExcluded &&
                    normPath !in countedPaths &&
                    !insideCountedDir &&
                    countedMessengerPaths.add(normPath)
                ) {
                    messengerBytes += file.sizeBytes
                }
            }
        }

        return scannedReviewBytes + duplicateSavingsBytes + messengerBytes
    }

    /**
     * Single-pass traversal of user storage collecting:
     * - classified files (temp, APK, incomplete downloads, large files, orphaned Android/media dirs, empty dirs)
     * - duplicate candidates (>= 16 KB, non-excluded)
     * - top folders (depth 1, depth 2, and Android/media/<pkg>)
     * - messenger media groups (WhatsApp, Telegram, Signal)
     */
    suspend fun walkStorageDirectory(
        root: File,
        nowMillis: Long,
        excludedPaths: Set<String>,
        installedPackages: Set<String>,
        largeFileThresholdBytes: Long,
        oldApkAgeMillis: Long,
        tempFileMinAgeMillis: Long,
        includeDuplicates: Boolean,
        outFiles: MutableList<ScannedFileItem>,
        duplicateCandidates: MutableList<File>,
        dirSizeCalculator: suspend (File) -> Long = { dir -> calculateDirectorySize(dir) }
    ): StorageWalkResult {
        if (!root.exists() || !root.isDirectory) {
            return StorageWalkResult(emptyList(), emptyList())
        }

        val orphanedDirPaths = HashSet<String>()

        // Detect potential orphaned package directories under Android/media (strictly manual review)
        val androidMedia = File(root, "Android/media")
        if (androidMedia.exists() && androidMedia.isDirectory && !isSymbolicLink(androidMedia)) {
            androidMedia.listFiles()?.forEach { dir ->
                coroutineContext.ensureActive()
                if (dir.isDirectory &&
                    !isSymbolicLink(dir) &&
                    dir.name.contains('.') &&
                    dir.name !in installedPackages
                ) {
                    val dirPath = normalizePath(dir.absolutePath)
                    val dirSize = dirSizeCalculator(dir)
                    orphanedDirPaths.add(dirPath)
                    outFiles.add(
                        ScannedFileItem(
                            path = dirPath,
                            name = dir.name,
                            sizeBytes = dirSize,
                            lastModifiedMillis = dir.lastModified(),
                            category = ScanCategory.ORPHANED_DIR,
                            reason = "Paket '${dir.name}' nicht mehr installiert – verwaistes Verzeichnis (manuelle Prüfung).",
                            isProtected = false,
                            isExcluded = FileSafetyGuard.isPathExcluded(dirPath, excludedPaths),
                            isDirectory = true
                        )
                    )
                }
            }
        }

        val topFolderStats = LinkedHashMap<String, FolderStatsAccumulator>()
        val messengerItems = LinkedHashMap<MessengerClassification, MutableList<ScannedFileItem>>()
        val visitedDirs = HashSet<Path>()
        runCatching { root.canonicalFile.toPath() }.getOrNull()?.let { visitedDirs.add(it) }

        val stack = ArrayDeque<File>()
        stack.add(root)
        var visitedFilesCount = 0

        while (stack.isNotEmpty()) {
            coroutineContext.ensureActive()
            val current = stack.removeLast()
            if (current != root && isSymbolicLink(current)) continue

            val relativeDir = relativePath(root, current)
            if (isProtectedAppPrivateRelativePath(relativeDir)) {
                continue
            }

            val children = current.listFiles() ?: continue
            if (relativeDir.isNotEmpty() && children.isEmpty()) {
                val currentPath = normalizePath(current.absolutePath)
                if (currentPath !in orphanedDirPaths &&
                    !FileSafetyGuard.isPathExcluded(currentPath, excludedPaths) &&
                    isReportableEmptyDir(relativeDir)
                ) {
                    outFiles.add(
                        ScannedFileItem(
                            path = currentPath,
                            name = current.name,
                            sizeBytes = 0L,
                            lastModifiedMillis = current.lastModified(),
                            category = ScanCategory.EMPTY_DIR,
                            reason = "Leeres Verzeichnis – kann sicher geprüft und entfernt werden.",
                            isProtected = false,
                            isExcluded = false,
                            isDirectory = true
                        )
                    )
                }
                continue
            }

            for (child in children) {
                coroutineContext.ensureActive()
                if (isSymbolicLink(child)) continue

                if (child.isDirectory) {
                    val childRel = relativePath(root, child)
                    if (!isProtectedAppPrivateRelativePath(childRel)) {
                        val canonical = runCatching { child.canonicalFile.toPath() }.getOrNull()
                        if (canonical == null || visitedDirs.add(canonical)) {
                            stack.add(child)
                        }
                    }
                    continue
                }

                if (!child.isFile) continue
                if (++visitedFilesCount % 100 == 0) yield()

                val size = child.length().coerceAtLeast(0L)
                val mtime = child.lastModified()
                val age = (nowMillis - mtime).coerceAtLeast(0L)
                val normalizedPath = normalizePath(child.absolutePath)
                val relativeFilePath = relativePath(root, child)
                val isExcluded = FileSafetyGuard.isPathExcluded(normalizedPath, excludedPaths)

                accumulateTopFolderStats(
                    relativeFilePath = relativeFilePath,
                    fileSizeBytes = size,
                    statsByRelativeFolder = topFolderStats
                )

                if (!isExcluded) {
                    classifyMessengerMedia(relativeFilePath, child.name)?.let { classification ->
                        messengerItems.getOrPut(classification) { mutableListOf() }.add(
                            ScannedFileItem(
                                path = normalizedPath,
                                name = child.name,
                                sizeBytes = size,
                                lastModifiedMillis = mtime,
                                category = ScanCategory.MESSENGER_MEDIA,
                                reason = "${classification.appLabel} · ${classification.bucketLabel} (manuelle Prüfung)",
                                isProtected = false,
                                isExcluded = false
                            )
                        )
                    }
                }

                val verdict = FileSafetyGuard.evaluatePath(
                    rawPath = normalizedPath,
                    fileSizeBytes = size,
                    ageMillis = age,
                    excludedPaths = excludedPaths,
                    largeFileThresholdBytes = largeFileThresholdBytes,
                    oldApkAgeMillis = oldApkAgeMillis,
                    tempFileMinAgeMillis = tempFileMinAgeMillis
                )

                if (includeDuplicates && size >= MIN_DUPLICATE_CANDIDATE_BYTES && !isExcluded) {
                    duplicateCandidates.add(child)
                }

                if (verdict.category != ScanCategory.UNKNOWN_REVIEW || size >= MIN_UNKNOWN_LARGE_DISPLAY_BYTES) {
                    outFiles.add(
                        ScannedFileItem(
                            path = verdict.normalizedPath,
                            name = child.name,
                            sizeBytes = size,
                            lastModifiedMillis = mtime,
                            category = verdict.category,
                            reason = verdict.reason,
                            isProtected = verdict.isProtected,
                            isExcluded = isExcluded
                        )
                    )
                }
            }
        }

        return StorageWalkResult(
            topFolders = finalizeTopFolders(root, topFolderStats),
            messengerGroups = finalizeMessengerGroups(messengerItems)
        )
    }
}
