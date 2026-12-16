package de.cleandroid.pro.domain.model

enum class ScanCategory(
    val displayName: String,
    val autoCleanAllowed: Boolean,
    val manualReviewOnly: Boolean
) {
    APP_CACHE("App-Cache", autoCleanAllowed = true, manualReviewOnly = false),
    SAFE_TEMP("Temporäre Dateien", autoCleanAllowed = true, manualReviewOnly = false),
    OLD_APK("Alte APK-Dateien", autoCleanAllowed = true, manualReviewOnly = false),
    INCOMPLETE_DOWNLOAD("Unvollständige Downloads", autoCleanAllowed = true, manualReviewOnly = false),
    ORPHANED_DIR("Verwaiste Dateien & Ordner", autoCleanAllowed = false, manualReviewOnly = true),
    LARGE_FILE("Große Dateien", autoCleanAllowed = false, manualReviewOnly = true),
    DUPLICATE_FILE("Duplikate (SHA-256)", autoCleanAllowed = false, manualReviewOnly = true),
    UNKNOWN_REVIEW("Unbekannte Dateien (Prüfung)", autoCleanAllowed = false, manualReviewOnly = true),
    EMPTY_DIR("Leere Ordner", autoCleanAllowed = false, manualReviewOnly = true),
    MESSENGER_MEDIA("Messenger-Medien", autoCleanAllowed = false, manualReviewOnly = true)
}

enum class CleaningMethod {
    SHIZUKU_CACHE_ONLY,
    SHIZUKU_EXTERNAL_CACHE,
    DIRECT_SAFE_DELETE,
    NATIVE_ANDROID_FALLBACK,
    SKIPPED_PROTECTED,
    SHIZUKU_TRIM_CACHES,
    MANUAL_SAFE_DELETE
}

enum class ShizukuConnectionState {
    NOT_INSTALLED,
    BINDER_NOT_RUNNING,
    PERMISSION_REQUIRED,
    CONNECTED_READY,
    UNSUPPORTED_VERSION
}

enum class ScheduleFrequency {
    OFF,
    DAILY,
    WEEKLY
}

data class StorageOverview(
    val totalBytes: Long,
    val usedBytes: Long,
    val availableBytes: Long,
    val safeReclaimableBytes: Long,
    val reviewableBytes: Long
) {
    val usedFraction: Float
        get() = if (totalBytes > 0L) (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class AppStorageInfo(
    val packageName: String,
    val appName: String,
    val appBytes: Long,
    val dataBytes: Long,
    val cacheBytes: Long,
    val isSystemApp: Boolean,
    val isWorkProfileOrManaged: Boolean,
    val isExcluded: Boolean,
    val isProtectedSystemPackage: Boolean = false,
    val lastUsedMillis: Long? = null
) {
    val totalBytes: Long get() = appBytes + dataBytes + cacheBytes
    val cacheCleanable: Boolean
        get() = cacheBytes > 0L && !isWorkProfileOrManaged && !isExcluded && !isProtectedSystemPackage
}

data class ScannedFileItem(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMillis: Long,
    val category: ScanCategory,
    val reason: String,
    val sha256: String? = null,
    val isProtected: Boolean = false,
    val isExcluded: Boolean = false,
    val isDirectory: Boolean = false
) {
    val eligibleForSafeAutoClean: Boolean
        get() = category.autoCleanAllowed && !category.manualReviewOnly && !isProtected && !isExcluded
}

data class DuplicateGroup(
    val sha256: String,
    val fileSizeBytes: Long,
    val files: List<ScannedFileItem>
) {
    val potentialSavingsBytes: Long
        get() = if (files.size > 1) fileSizeBytes * (files.size - 1) else 0L
}

data class FolderSizeInfo(
    val path: String,
    val displayName: String,
    val sizeBytes: Long,
    val fileCount: Int
)

data class MessengerMediaGroup(
    val appLabel: String,
    val bucketLabel: String,
    val totalBytes: Long,
    val files: List<ScannedFileItem>
)

data class AppGrowthInfo(
    val packageName: String,
    val appName: String,
    val currentBytes: Long,
    val deltaBytes: Long
)

data class FullScanResult(
    val timestampMillis: Long,
    val storageOverview: StorageOverview,
    val apps: List<AppStorageInfo>,
    val files: List<ScannedFileItem>,
    val duplicateGroups: List<DuplicateGroup>,
    val warnings: List<String> = emptyList(),
    val topFolders: List<FolderSizeInfo> = emptyList(),
    val messengerGroups: List<MessengerMediaGroup> = emptyList()
)

data class DryRunAction(
    val targetLabel: String,
    val targetPathOrPackage: String,
    val category: ScanCategory,
    val estimatedBytes: Long,
    val method: CleaningMethod,
    val exactCommand: String? = null,
    val skipReason: String? = null,
    val actionId: String = java.util.UUID.randomUUID().toString(),
    val selected: Boolean = true
)

data class DryRunPlan(
    val planId: String,
    val createdAtMillis: Long,
    val actions: List<DryRunAction>,
    val skippedItems: List<DryRunAction>,
    val totalEstimatedBytes: Long,
    val usesShizuku: Boolean,
    val dryRunReviewed: Boolean = false
)

data class CleaningExecutionReport(
    val planId: String,
    val startedAtMillis: Long,
    val finishedAtMillis: Long,
    val availableBeforeBytes: Long,
    val availableAfterBytes: Long,
    val measuredFreedBytes: Long,
    val estimatedFreedBytes: Long,
    val succeededCount: Int,
    val failedCount: Int,
    val fallbackRequiredPackages: List<String>,
    val summary: String,
    val logs: List<String>,
    val measuredCacheDeltaBytes: Long = 0L,
    val deletedFilesBytes: Long = 0L,
    val quarantinedCount: Int = 0
)

data class DiagnosticCheck(
    val id: String,
    val title: String,
    val passed: Boolean,
    val detail: String,
    val recommendation: String? = null
)
