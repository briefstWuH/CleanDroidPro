package de.cleandroid.pro.domain.cleaner

import de.cleandroid.pro.domain.model.AppStorageInfo
import de.cleandroid.pro.domain.model.CleaningExecutionReport
import de.cleandroid.pro.domain.model.CleaningMethod
import de.cleandroid.pro.domain.model.DryRunAction
import de.cleandroid.pro.domain.model.DryRunPlan
import de.cleandroid.pro.domain.model.DuplicateGroup
import de.cleandroid.pro.domain.model.ScanCategory
import de.cleandroid.pro.domain.model.ScannedFileItem
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.domain.safety.ExternalAppCacheCleaner
import de.cleandroid.pro.domain.safety.FileSafetyGuard
import de.cleandroid.pro.domain.safety.ShellCommandValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlin.coroutines.coroutineContext

interface CacheCleanerGateway {
    fun currentShizukuState(): ShizukuConnectionState
    suspend fun clearAppCacheOnly(
        packageName: String,
        excludedPackages: Set<String>,
        managedProfilePackages: Set<String>
    ): Pair<Boolean, String>

    suspend fun trimSystemCaches(targetBytes: Long): Pair<Boolean, String> =
        false to "Nicht unterstützt"

    fun measureAppCaches(packages: Collection<String>): Map<String, Long> = emptyMap()

    fun isCacheOnlyKnownBlocked(): Boolean = false

    fun isTrimCachesSupported(): Boolean = false

    fun isExternalCacheSupported(): Boolean = false

    suspend fun clearExternalAppCache(
        packageName: String,
        excludedPackages: Set<String>,
        managedProfilePackages: Set<String>
    ): Pair<Boolean, String> = false to "Nicht unterstützt"
}

interface StorageMeter {
    fun availableBytes(): Long
}

/**
 * Orchestrates mandatory Dry-Run planning and verified cleaning execution.
 *
 * Guarantees:
 * - Every cleaning operation requires an explicit DryRunPlan with `dryRunReviewed = true`.
 * - Measures real available storage bytes BEFORE and AFTER execution via StorageMeter (StatFs).
 * - Never performs unvalidated deletions; validates single files and safe directories via FileSafetyGuard.
 * - Falls back cleanly to native Android app-info dialogs when Shizuku is unavailable.
 */
class CleaningOrchestrator(
    private val cacheGateway: CacheCleanerGateway,
    private val storageMeter: StorageMeter,
    private val allowedStorageRoot: File,
    private val quarantineHandler: (suspend (File, String) -> Boolean)? = null
) {

    fun buildSafeDryRunPlan(
        apps: List<AppStorageInfo>,
        files: List<ScannedFileItem>,
        excludedPackages: Set<String>,
        excludedPaths: Set<String>,
        includeAppCaches: Boolean = true,
        includeTempFiles: Boolean = true,
        includeOldApks: Boolean = true,
        includeIncompleteDownloads: Boolean = true,
        trimCachesTargetBytes: Long? = null,
        trimCachesEstimatedBytes: Long = 0L
    ): DryRunPlan {
        val actions = mutableListOf<DryRunAction>()
        val skipped = mutableListOf<DryRunAction>()
        val shizukuReady = cacheGateway.currentShizukuState() == ShizukuConnectionState.CONNECTED_READY
        val cacheOnlyBlocked = shizukuReady && cacheGateway.isCacheOnlyKnownBlocked()
        val managedPackages = apps.filter { it.isWorkProfileOrManaged }.map { it.packageName }.toSet()
        val effectiveExcludedPackages = excludedPackages + apps.filter { it.isExcluded }.map { it.packageName }

        if (includeAppCaches) {
            val useBulkTrimFallback = shizukuReady &&
                cacheOnlyBlocked &&
                cacheGateway.isTrimCachesSupported() &&
                trimCachesTargetBytes != null

            if (useBulkTrimFallback) {
                val trimTarget = trimCachesTargetBytes!!
                when (val trimValidation = ShellCommandValidator.validateTrimCaches(trimTarget)) {
                    is ShellCommandValidator.ValidationResult.Allowed -> {
                        actions.add(
                            DryRunAction(
                                actionId = UUID.randomUUID().toString(),
                                targetLabel = "Systemweiter App-Cache-Trim (alle Apps)",
                                targetPathOrPackage = trimTarget.toString(),
                                category = ScanCategory.APP_CACHE,
                                estimatedBytes = trimCachesEstimatedBytes.coerceAtLeast(0L),
                                method = CleaningMethod.SHIZUKU_TRIM_CACHES,
                                exactCommand = trimValidation.canonicalCommand
                            )
                        )
                    }
                    is ShellCommandValidator.ValidationResult.Denied -> {
                        skipped.add(
                            DryRunAction(
                                actionId = UUID.randomUUID().toString(),
                                targetLabel = "Systemweiter App-Cache-Trim (alle Apps)",
                                targetPathOrPackage = trimTarget.toString(),
                                category = ScanCategory.APP_CACHE,
                                estimatedBytes = 0L,
                                method = CleaningMethod.SKIPPED_PROTECTED,
                                skipReason = trimValidation.reason
                            )
                        )
                    }
                }

                if (cacheGateway.isExternalCacheSupported()) {
                    apps.asSequence()
                        .filter { app ->
                            !app.isSystemApp &&
                                !app.isProtectedSystemPackage &&
                                !app.isWorkProfileOrManaged &&
                                !app.isExcluded &&
                                app.cacheBytes >= ONE_CLICK_EXTERNAL_MIN_CACHE_BYTES
                        }
                        .sortedByDescending { it.cacheBytes }
                        .take(MAX_ONE_CLICK_EXTERNAL_CACHE_APPS)
                        .forEach { app ->
                            val extValidation = ShellCommandValidator.validatePackageForCacheClear(
                                packageName = app.packageName,
                                excludedPackages = effectiveExcludedPackages,
                                managedProfilePackages = managedPackages
                            )
                            if (extValidation is ShellCommandValidator.ValidationResult.Allowed) {
                                actions.add(
                                    DryRunAction(
                                        actionId = UUID.randomUUID().toString(),
                                        targetLabel = "${app.appName} (Ext.-Cache)",
                                        targetPathOrPackage = app.packageName,
                                        category = ScanCategory.APP_CACHE,
                                        estimatedBytes = 0L,
                                        method = CleaningMethod.SHIZUKU_EXTERNAL_CACHE,
                                        skipReason = "Externer App-Cache (/Android/data) zusätzlich zu 'pm trim-caches'."
                                    )
                                )
                            }
                        }
                }
            } else {
                val sortedCacheApps = apps
                    .asSequence()
                    .filter { it.cacheBytes > 0L }
                    .sortedByDescending { it.cacheBytes }
                for (app in sortedCacheApps) {
                    // One-Click never targets system apps or tiny (<1 MB) caches to avoid system/IPC overload.
                    if (app.isSystemApp || app.cacheBytes < ONE_CLICK_FALLBACK_MIN_CACHE_BYTES) {
                        skipped.add(
                            DryRunAction(
                                actionId = UUID.randomUUID().toString(),
                                targetLabel = app.appName,
                                targetPathOrPackage = app.packageName,
                                category = ScanCategory.APP_CACHE,
                                estimatedBytes = app.cacheBytes,
                                method = CleaningMethod.SKIPPED_PROTECTED,
                                skipReason = if (app.isSystemApp) {
                                    "System-App im One-Click geschützt (einzeln im Apps-Tab prüfbar)."
                                } else {
                                    "Kleiner Cache (< 1 MB) im One-Click übersprungen."
                                }
                            )
                        )
                        continue
                    }
                    planAppCacheAction(
                        app = app,
                        excludedPackages = effectiveExcludedPackages,
                        managedPackages = managedPackages,
                        shizukuReady = shizukuReady,
                        cacheOnlyBlocked = cacheOnlyBlocked,
                        externalCacheSupported = false,
                        actions = actions,
                        skipped = skipped
                    )
                }
            }
        }

        for (file in files) {
            val isExcluded = file.isExcluded || FileSafetyGuard.isPathExcluded(file.path, excludedPaths)
            val categoryEnabled = when (file.category) {
                ScanCategory.SAFE_TEMP -> includeTempFiles
                ScanCategory.OLD_APK -> includeOldApks
                ScanCategory.INCOMPLETE_DOWNLOAD -> includeIncompleteDownloads
                else -> true
            }

            if (!file.eligibleForSafeAutoClean || !categoryEnabled || isExcluded || file.isDirectory) {
                skipped.add(
                    DryRunAction(
                        actionId = UUID.randomUUID().toString(),
                        targetLabel = file.name,
                        targetPathOrPackage = file.path,
                        category = file.category,
                        estimatedBytes = file.sizeBytes,
                        method = CleaningMethod.SKIPPED_PROTECTED,
                        skipReason = when {
                            isExcluded -> "Auf Ausschlussliste"
                            file.isDirectory -> "Verzeichnisse werden nie automatisch rekursiv gelöscht"
                            file.isProtected -> "Geschützte Datei oder persönliches Verzeichnis"
                            !file.category.autoCleanAllowed || file.category.manualReviewOnly ->
                                "Nur zur manuellen Prüfung freigegeben (${file.category.displayName})"
                            else -> "Kategorie '${file.category.displayName}' für automatische Bereinigung deaktiviert"
                        }
                    )
                )
            } else {
                actions.add(
                    DryRunAction(
                        actionId = UUID.randomUUID().toString(),
                        targetLabel = file.name,
                        targetPathOrPackage = file.path,
                        category = file.category,
                        estimatedBytes = file.sizeBytes,
                        method = CleaningMethod.DIRECT_SAFE_DELETE
                    )
                )
            }
        }

        actions.sortBy { action ->
            when (action.method) {
                CleaningMethod.DIRECT_SAFE_DELETE -> 0
                CleaningMethod.SHIZUKU_CACHE_ONLY,
                CleaningMethod.SHIZUKU_EXTERNAL_CACHE -> 1
                CleaningMethod.SHIZUKU_TRIM_CACHES -> 2
                CleaningMethod.MANUAL_SAFE_DELETE -> 3
                CleaningMethod.NATIVE_ANDROID_FALLBACK -> 4
                CleaningMethod.SKIPPED_PROTECTED -> 5
            }
        }

        val estimated = actions
            .filter { it.method != CleaningMethod.NATIVE_ANDROID_FALLBACK }
            .sumOf { it.estimatedBytes }

        return DryRunPlan(
            planId = UUID.randomUUID().toString(),
            createdAtMillis = System.currentTimeMillis(),
            actions = actions,
            skippedItems = skipped,
            totalEstimatedBytes = estimated,
            usesShizuku = shizukuReady && actions.any {
                it.method == CleaningMethod.SHIZUKU_CACHE_ONLY ||
                    it.method == CleaningMethod.SHIZUKU_TRIM_CACHES ||
                    it.method == CleaningMethod.SHIZUKU_EXTERNAL_CACHE
            },
            dryRunReviewed = false
        )
    }

    fun buildSelectiveAppDryRunPlan(
        apps: List<AppStorageInfo>,
        excludedPackages: Set<String>
    ): DryRunPlan {
        val actions = mutableListOf<DryRunAction>()
        val skipped = mutableListOf<DryRunAction>()
        val shizukuReady = cacheGateway.currentShizukuState() == ShizukuConnectionState.CONNECTED_READY
        val cacheOnlyBlocked = shizukuReady && cacheGateway.isCacheOnlyKnownBlocked()
        val externalCacheSupported = shizukuReady && cacheGateway.isExternalCacheSupported()
        val managedPackages = apps.filter { it.isWorkProfileOrManaged }.map { it.packageName }.toSet()
        val effectiveExcludedPackages = excludedPackages + apps.filter { it.isExcluded }.map { it.packageName }

        for (app in apps) {
            if (app.cacheBytes <= 0L) {
                val deniedReason = if (app.isProtectedSystemPackage) {
                    "Geschütztes Systempaket '${app.packageName}' darf nicht bereinigt werden."
                } else {
                    val validation = ShellCommandValidator.validatePackageForCacheClear(
                        packageName = app.packageName,
                        excludedPackages = effectiveExcludedPackages,
                        managedProfilePackages = managedPackages
                    )
                    if (validation is ShellCommandValidator.ValidationResult.Denied) {
                        validation.reason
                    } else {
                        "Kein bereinigbarer App-Cache vorhanden."
                    }
                }
                skipped.add(
                    DryRunAction(
                        actionId = UUID.randomUUID().toString(),
                        targetLabel = app.appName,
                        targetPathOrPackage = app.packageName,
                        category = ScanCategory.APP_CACHE,
                        estimatedBytes = 0L,
                        method = CleaningMethod.SKIPPED_PROTECTED,
                        skipReason = deniedReason
                    )
                )
                continue
            }

            planAppCacheAction(
                app = app,
                excludedPackages = effectiveExcludedPackages,
                managedPackages = managedPackages,
                shizukuReady = shizukuReady,
                cacheOnlyBlocked = cacheOnlyBlocked,
                externalCacheSupported = externalCacheSupported,
                actions = actions,
                skipped = skipped
            )
        }

        actions.sortBy { action ->
            when (action.method) {
                CleaningMethod.DIRECT_SAFE_DELETE -> 0
                CleaningMethod.SHIZUKU_CACHE_ONLY,
                CleaningMethod.SHIZUKU_EXTERNAL_CACHE -> 1
                CleaningMethod.SHIZUKU_TRIM_CACHES -> 2
                CleaningMethod.MANUAL_SAFE_DELETE -> 3
                CleaningMethod.NATIVE_ANDROID_FALLBACK -> 4
                CleaningMethod.SKIPPED_PROTECTED -> 5
            }
        }

        val estimated = actions
            .filter { it.method != CleaningMethod.NATIVE_ANDROID_FALLBACK }
            .sumOf { it.estimatedBytes }

        return DryRunPlan(
            planId = UUID.randomUUID().toString(),
            createdAtMillis = System.currentTimeMillis(),
            actions = actions,
            skippedItems = skipped,
            totalEstimatedBytes = estimated,
            usesShizuku = shizukuReady && actions.any {
                it.method == CleaningMethod.SHIZUKU_CACHE_ONLY ||
                    it.method == CleaningMethod.SHIZUKU_TRIM_CACHES ||
                    it.method == CleaningMethod.SHIZUKU_EXTERNAL_CACHE
            },
            dryRunReviewed = false
        )
    }

    fun buildBulkTrimCachesDryRunPlan(
        targetBytes: Long,
        estimatedReclaimableBytes: Long = targetBytes
    ): DryRunPlan {
        val actions = mutableListOf<DryRunAction>()
        val skipped = mutableListOf<DryRunAction>()
        val shizukuReady = cacheGateway.currentShizukuState() == ShizukuConnectionState.CONNECTED_READY
        val validation = ShellCommandValidator.validateTrimCaches(targetBytes)

        when (validation) {
            is ShellCommandValidator.ValidationResult.Denied -> {
                skipped.add(
                    DryRunAction(
                        actionId = UUID.randomUUID().toString(),
                        targetLabel = "Systemweiter Cache-Trim",
                        targetPathOrPackage = targetBytes.toString(),
                        category = ScanCategory.APP_CACHE,
                        estimatedBytes = 0L,
                        method = CleaningMethod.SKIPPED_PROTECTED,
                        skipReason = validation.reason
                    )
                )
            }
            is ShellCommandValidator.ValidationResult.Allowed -> {
                if (shizukuReady) {
                    actions.add(
                        DryRunAction(
                            actionId = UUID.randomUUID().toString(),
                            targetLabel = "Systemweiter Cache-Trim (Ziel frei: ${formatBytes(targetBytes)})",
                            targetPathOrPackage = targetBytes.toString(),
                            category = ScanCategory.APP_CACHE,
                            estimatedBytes = estimatedReclaimableBytes.coerceAtLeast(0L),
                            method = CleaningMethod.SHIZUKU_TRIM_CACHES,
                            exactCommand = validation.canonicalCommand
                        )
                    )
                } else {
                    skipped.add(
                        DryRunAction(
                            actionId = UUID.randomUUID().toString(),
                            targetLabel = "Systemweiter Cache-Trim (Ziel frei: ${formatBytes(targetBytes)})",
                            targetPathOrPackage = targetBytes.toString(),
                            category = ScanCategory.APP_CACHE,
                            estimatedBytes = estimatedReclaimableBytes.coerceAtLeast(0L),
                            method = CleaningMethod.SKIPPED_PROTECTED,
                            skipReason = "Shizuku nicht aktiv – 'pm trim-caches' erfordert aktives Shizuku."
                        )
                    )
                }
            }
        }

        return DryRunPlan(
            planId = UUID.randomUUID().toString(),
            createdAtMillis = System.currentTimeMillis(),
            actions = actions,
            skippedItems = skipped,
            totalEstimatedBytes = actions.sumOf { it.estimatedBytes },
            usesShizuku = shizukuReady && actions.any { it.method == CleaningMethod.SHIZUKU_TRIM_CACHES },
            dryRunReviewed = false
        )
    }

    fun buildManualFilesDryRunPlan(
        selectedFiles: List<ScannedFileItem>,
        duplicateGroups: List<DuplicateGroup>,
        excludedPaths: Set<String>
    ): DryRunPlan {
        val actions = mutableListOf<DryRunAction>()
        val skipped = mutableListOf<DryRunAction>()

        val uniqueSelected = selectedFiles.distinctBy { normalizePathKey(it.path) }
        val selectedPathKeys = uniqueSelected.map { normalizePathKey(it.path) }.toSet()

        // Hard invariant: at least one original (oldest file) per duplicate group must remain protected
        val protectedOriginalKeys = mutableSetOf<String>()
        for (group in duplicateGroups) {
            if (group.files.isEmpty()) continue
            val allGroupFilesSelected = group.files.all { normalizePathKey(it.path) in selectedPathKeys }
            if (allGroupFilesSelected) {
                val oldestOriginal = group.files.minByOrNull { it.lastModifiedMillis } ?: group.files.first()
                protectedOriginalKeys.add(normalizePathKey(oldestOriginal.path))
            }
        }

        for (item in uniqueSelected) {
            val pathKey = normalizePathKey(item.path)
            if (pathKey in protectedOriginalKeys) {
                skipped.add(
                    DryRunAction(
                        actionId = UUID.randomUUID().toString(),
                        targetLabel = item.name,
                        targetPathOrPackage = item.path,
                        category = item.category,
                        estimatedBytes = item.sizeBytes,
                        method = CleaningMethod.SKIPPED_PROTECTED,
                        skipReason = "Mindestens ein Original pro Duplikatgruppe bleibt geschützt."
                    )
                )
                continue
            }

            val isDirectoryTarget = item.isDirectory ||
                item.category == ScanCategory.ORPHANED_DIR ||
                item.category == ScanCategory.EMPTY_DIR

            val blockReason = when {
                isInvalidPath(item.path) ->
                    "Ungültiger Pfad oder Path-Traversal erkannt – strikt blockiert."
                item.isExcluded || FileSafetyGuard.isPathExcluded(item.path, excludedPaths) ->
                    "Auf Ausschlussliste"
                isProtectedSystemOrAppDataPath(item.path) ->
                    "Geschütztes System- oder App-Daten-Verzeichnis (Android/data, Android/obb)."
                isDirectoryTarget &&
                    item.category != ScanCategory.ORPHANED_DIR &&
                    item.category != ScanCategory.EMPTY_DIR ->
                    "Verzeichnisse sind nur für Verwaiste/Leere Ordner manuell löschbar."
                isDirectoryTarget && isProtectedPersonalDirectoryPath(item.path) ->
                    "Persönliches Wurzel- oder Medienverzeichnis ist geschützt."
                else -> null
            }

            if (blockReason != null) {
                skipped.add(
                    DryRunAction(
                        actionId = UUID.randomUUID().toString(),
                        targetLabel = item.name,
                        targetPathOrPackage = item.path,
                        category = item.category,
                        estimatedBytes = item.sizeBytes,
                        method = CleaningMethod.SKIPPED_PROTECTED,
                        skipReason = blockReason
                    )
                )
            } else {
                actions.add(
                    DryRunAction(
                        actionId = UUID.randomUUID().toString(),
                        targetLabel = item.name,
                        targetPathOrPackage = item.path,
                        category = item.category,
                        estimatedBytes = item.sizeBytes,
                        method = CleaningMethod.MANUAL_SAFE_DELETE
                    )
                )
            }
        }

        return DryRunPlan(
            planId = UUID.randomUUID().toString(),
            createdAtMillis = System.currentTimeMillis(),
            actions = actions,
            skippedItems = skipped,
            totalEstimatedBytes = actions.sumOf { it.estimatedBytes },
            usesShizuku = false,
            dryRunReviewed = false
        )
    }

    suspend fun executeReviewedPlan(
        plan: DryRunPlan,
        excludedPackages: Set<String>,
        excludedPaths: Set<String>,
        managedProfilePackages: Set<String>,
        oldApkAgeMillis: Long = 14L * 86_400_000L,
        tempFileMinAgeMillis: Long = 24L * 3_600_000L,
        useQuarantineForManual: Boolean = false,
        allCachedPackagesForTrimMeasurement: Collection<String> = emptyList(),
        onStepProgress: ((completed: Int, total: Int, currentLabel: String) -> Unit)? = null
    ): CleaningExecutionReport = withContext(Dispatchers.IO) {
        require(plan.dryRunReviewed) {
            "Sicherheitsabbruch: Dry-Run muss vor jeder Bereinigung explizit bestätigt werden."
        }

        val startedAt = System.currentTimeMillis()
        val beforeAvailable = storageMeter.availableBytes()
        val logs = mutableListOf<String>()
        val fallbackPackages = mutableListOf<String>()
        var succeeded = 0
        var failed = 0
        var deletedFilesBytes = 0L
        var quarantinedCount = 0
        val total = plan.actions.size

        val selectedActions = plan.actions.filter { it.selected }
        val perAppCachePackages = selectedActions
            .filter {
                it.method == CleaningMethod.SHIZUKU_CACHE_ONLY ||
                    it.method == CleaningMethod.SHIZUKU_EXTERNAL_CACHE
            }
            .map { it.targetPathOrPackage }
            .distinct()
        val hasTrimCaches = selectedActions.any { it.method == CleaningMethod.SHIZUKU_TRIM_CACHES }
        val packagesToMeasure = if (hasTrimCaches) {
            (perAppCachePackages + allCachedPackagesForTrimMeasurement).distinct()
        } else {
            perAppCachePackages
        }
        val shouldMeasureCaches = packagesToMeasure.isNotEmpty() || hasTrimCaches
        val beforeCacheSizes = if (shouldMeasureCaches) {
            runCatching { cacheGateway.measureAppCaches(packagesToMeasure) }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }

        var consecutiveShizukuFailures = 0
        var shizukuCircuitBroken = false

        for ((index, action) in plan.actions.withIndex()) {
            coroutineContext.ensureActive()
            onStepProgress?.invoke(index, total, action.targetLabel)

            if (!action.selected) {
                logs.add("ÜBERSPRUNGEN [abgewählt]: ${action.targetPathOrPackage}")
                continue
            }

            when (action.method) {
                CleaningMethod.SHIZUKU_CACHE_ONLY -> {
                    if (shizukuCircuitBroken) {
                        failed++
                        fallbackPackages.add(action.targetPathOrPackage)
                        logs.add("FALLBACK [Schutzabbruch aktiv]: ${action.targetPathOrPackage}")
                    } else {
                        val (ok, output) = cacheGateway.clearAppCacheOnly(
                            packageName = action.targetPathOrPackage,
                            excludedPackages = excludedPackages,
                            managedProfilePackages = managedProfilePackages
                        )
                        if (ok) {
                            consecutiveShizukuFailures = 0
                            succeeded++
                            logs.add("OK [Shizuku --cache-only]: ${action.targetPathOrPackage} ($output)")
                        } else {
                            consecutiveShizukuFailures++
                            failed++
                            fallbackPackages.add(action.targetPathOrPackage)
                            logs.add("FALLBACK: ${action.targetPathOrPackage} -> $output")
                            val immediateBreak = output.contains("TIMEOUT", ignoreCase = true) ||
                                output.contains("INTERNAL_DELETE_CACHE_FILES", ignoreCase = true) ||
                                output.contains("Binder-Fehler", ignoreCase = true)
                            if (immediateBreak || consecutiveShizukuFailures >= SHIZUKU_CIRCUIT_BREAKER_THRESHOLD) {
                                shizukuCircuitBroken = true
                                logs.add("SCHUTZABBRUCH [Shizuku]: '--cache-only' nicht verfügbar/Timeout – restliche Apps auf nativen Fallback umgestellt")
                            }
                        }
                        delay(SHIZUKU_PACING_DELAY_MS)
                    }
                }

                CleaningMethod.SHIZUKU_EXTERNAL_CACHE -> {
                    val pkg = action.targetPathOrPackage
                    val (ok, output) = cacheGateway.clearExternalAppCache(
                        packageName = pkg,
                        excludedPackages = excludedPackages,
                        managedProfilePackages = managedProfilePackages
                    )
                    if (ok) {
                        val (extFiles, extBytes) = ExternalAppCacheCleaner.parseOutput(output)
                        deletedFilesBytes += extBytes
                        if (hasTrimCaches) {
                            succeeded++
                            if (extBytes > 0L) {
                                logs.add("OK [Shizuku Ext.-Cache]: $pkg ($extFiles Dateien, ${formatBytes(extBytes)} entfernt)")
                            } else {
                                logs.add("OK [Shizuku Ext.-Cache]: $pkg (bereits leer; interner Cache via pm trim-caches)")
                            }
                        } else {
                            val remainingCache = runCatching {
                                cacheGateway.measureAppCaches(listOf(pkg))[pkg]
                            }.getOrNull()
                            val hasSignificantRemainingCache = remainingCache?.let {
                                it >= INTERNAL_CACHE_FALLBACK_THRESHOLD_BYTES
                            } ?: (extBytes == 0L && action.estimatedBytes >= INTERNAL_CACHE_FALLBACK_THRESHOLD_BYTES)

                            if (extBytes > 0L) {
                                succeeded++
                                if (hasSignificantRemainingCache) {
                                    fallbackPackages.add(pkg)
                                    logs.add(
                                        "OK [Shizuku Ext.-Cache]: $pkg ($extFiles Dateien, ${formatBytes(extBytes)} entfernt; " +
                                            "verbleibender interner Cache über Android App-Info)"
                                    )
                                } else {
                                    logs.add("OK [Shizuku Ext.-Cache]: $pkg ($extFiles Dateien, ${formatBytes(extBytes)} entfernt)")
                                }
                            } else if (hasSignificantRemainingCache) {
                                fallbackPackages.add(pkg)
                                logs.add(
                                    "NATIVER DIALOG [Interner Cache]: $pkg (kein externer Cache; interner Cache über Android App-Info oder 'pm trim-caches' leeren)"
                                )
                            } else {
                                succeeded++
                                logs.add("OK [Shizuku Ext.-Cache]: $pkg (bereits leer)")
                            }
                        }
                    } else {
                        failed++
                        if (!hasTrimCaches) {
                            fallbackPackages.add(pkg)
                            logs.add("FALLBACK [Ext.-Cache]: $pkg -> $output")
                        } else {
                            logs.add("FEHLER [Ext.-Cache]: $pkg -> $output")
                        }
                    }
                    delay(if (hasTrimCaches) TRIM_EXTERNAL_PACING_DELAY_MS else SHIZUKU_PACING_DELAY_MS)
                }

                CleaningMethod.SHIZUKU_TRIM_CACHES -> {
                    val targetBytes = action.targetPathOrPackage.toLongOrNull() ?: action.estimatedBytes
                    val validation = ShellCommandValidator.validateTrimCaches(targetBytes)
                    if (validation is ShellCommandValidator.ValidationResult.Denied) {
                        failed++
                        logs.add("BLOCKIERT [Trim-Caches]: ${validation.reason}")
                    } else {
                        val (ok, output) = cacheGateway.trimSystemCaches(targetBytes)
                        if (ok) {
                            succeeded++
                            logs.add("OK [pm trim-caches $targetBytes]: $output")
                            delay(TRIM_CACHES_SETTLE_DELAY_MS)
                        } else {
                            failed++
                            logs.add("FEHLER [pm trim-caches $targetBytes]: $output")
                        }
                    }
                }

                CleaningMethod.DIRECT_SAFE_DELETE -> {
                    val file = File(action.targetPathOrPackage)
                    val fileSize = if (file.exists() && file.isFile) file.length() else 0L
                    val ageMillis = (System.currentTimeMillis() - file.lastModified()).coerceAtLeast(0L)
                    val verdict = FileSafetyGuard.evaluatePath(
                        rawPath = file.absolutePath,
                        fileSizeBytes = fileSize,
                        ageMillis = ageMillis,
                        excludedPaths = excludedPaths,
                        oldApkAgeMillis = oldApkAgeMillis,
                        tempFileMinAgeMillis = tempFileMinAgeMillis
                    )
                    val safeHandle = FileSafetyGuard.isSafeToDeleteFile(file, allowedStorageRoot)
                    if (verdict.autoCleanAllowed && !verdict.isProtected && safeHandle) {
                        if (file.delete()) {
                            succeeded++
                            deletedFilesBytes += fileSize
                            logs.add("OK [Datei entfernt]: ${file.name}")
                        } else {
                            failed++
                            logs.add("FEHLER [Nicht löschbar]: ${file.absolutePath}")
                        }
                    } else {
                        failed++
                        logs.add("BLOCKIERT [Sicherheitsprüfung]: ${file.absolutePath} (${verdict.reason})")
                    }
                }

                CleaningMethod.MANUAL_SAFE_DELETE -> {
                    val file = File(action.targetPathOrPackage)
                    val isDirCategory = action.category == ScanCategory.ORPHANED_DIR ||
                        action.category == ScanCategory.EMPTY_DIR

                    if (isDirCategory || file.isDirectory) {
                        if (!isDirCategory) {
                            failed++
                            logs.add("BLOCKIERT [Sicherheitsprüfung]: Verzeichnis-Löschung nur für ORPHANED_DIR/EMPTY_DIR erlaubt: ${file.absolutePath}")
                        } else if (FileSafetyGuard.isSafeToDeleteDirectory(file, allowedStorageRoot, excludedPaths)) {
                            val (deletedOk, removedBytes) = deleteDirectorySafelyWithoutSymlinks(file)
                            if (deletedOk) {
                                succeeded++
                                deletedFilesBytes += removedBytes
                                logs.add("OK [Ordner entfernt]: ${file.name}")
                            } else {
                                failed++
                                logs.add("FEHLER [Ordner nicht vollständig löschbar]: ${file.absolutePath}")
                            }
                        } else {
                            failed++
                            logs.add("BLOCKIERT [Sicherheitsprüfung]: Geschützter oder unsicherer Ordner: ${file.absolutePath}")
                        }
                    } else {
                        val safeHandle = FileSafetyGuard.isSafeToDeleteFile(file, allowedStorageRoot)
                        val notExcluded = !FileSafetyGuard.isPathExcluded(file.absolutePath, excludedPaths) &&
                            runCatching { !FileSafetyGuard.isPathExcluded(file.canonicalPath, excludedPaths) }.getOrDefault(false)
                        val notProtectedSystemOrAppData = !isProtectedSystemOrAppDataFile(file)

                        if (safeHandle && notExcluded && notProtectedSystemOrAppData) {
                            val fileSize = file.length()
                            if (useQuarantineForManual && quarantineHandler != null) {
                                val moved = runCatching {
                                    quarantineHandler.invoke(file, action.category.name)
                                }.getOrDefault(false)
                                if (moved) {
                                    succeeded++
                                    quarantinedCount++
                                    logs.add("OK [In Quarantäne verschoben]: ${file.name}")
                                } else {
                                    failed++
                                    logs.add("FEHLER [Quarantäne fehlgeschlagen]: ${file.absolutePath}")
                                }
                            } else {
                                if (file.delete()) {
                                    succeeded++
                                    deletedFilesBytes += fileSize
                                    logs.add("OK [Manuell entfernt]: ${file.name}")
                                } else {
                                    failed++
                                    logs.add("FEHLER [Nicht löschbar]: ${file.absolutePath}")
                                }
                            }
                        } else {
                            failed++
                            logs.add("BLOCKIERT [Sicherheitsprüfung]: ${file.absolutePath}")
                        }
                    }
                }

                CleaningMethod.NATIVE_ANDROID_FALLBACK -> {
                    fallbackPackages.add(action.targetPathOrPackage)
                    logs.add("NATIVER DIALOG: ${action.targetPathOrPackage}")
                }

                CleaningMethod.SKIPPED_PROTECTED -> {
                    logs.add("ÜBERSPRUNGEN: ${action.targetPathOrPackage}")
                }
            }

            if (index % 20 == 19) {
                yield()
            }
        }

        val afterCacheSizes = if (shouldMeasureCaches) {
            runCatching { cacheGateway.measureAppCaches(packagesToMeasure) }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }
        val measuredCacheDeltaBytes = calculateCacheDelta(beforeCacheSizes, afterCacheSizes)

        val afterAvailable = storageMeter.availableBytes()
        val measuredFreed = (afterAvailable - beforeAvailable).coerceAtLeast(0L)
        val finishedAt = System.currentTimeMillis()
        val selectedEstimatedBytes = selectedActions
            .filter {
                it.method != CleaningMethod.NATIVE_ANDROID_FALLBACK &&
                    it.method != CleaningMethod.SKIPPED_PROTECTED
            }
            .sumOf { it.estimatedBytes }
        val quarantineSuffix = if (quarantinedCount > 0) ", $quarantinedCount in Quarantäne" else ""

        CleaningExecutionReport(
            planId = plan.planId,
            startedAtMillis = startedAt,
            finishedAtMillis = finishedAt,
            availableBeforeBytes = beforeAvailable,
            availableAfterBytes = afterAvailable,
            measuredFreedBytes = measuredFreed,
            estimatedFreedBytes = selectedEstimatedBytes,
            succeededCount = succeeded,
            failedCount = failed,
            fallbackRequiredPackages = fallbackPackages,
            summary = "$succeeded bereinigt$quarantineSuffix, $failed fehlgeschlagen/Fallback, real freigegeben: ${formatBytes(measuredFreed)}",
            logs = logs,
            measuredCacheDeltaBytes = measuredCacheDeltaBytes,
            deletedFilesBytes = deletedFilesBytes,
            quarantinedCount = quarantinedCount
        )
    }

    private fun planAppCacheAction(
        app: AppStorageInfo,
        excludedPackages: Set<String>,
        managedPackages: Set<String>,
        shizukuReady: Boolean,
        cacheOnlyBlocked: Boolean,
        externalCacheSupported: Boolean,
        actions: MutableList<DryRunAction>,
        skipped: MutableList<DryRunAction>
    ) {
        if (app.isProtectedSystemPackage) {
            skipped.add(
                DryRunAction(
                    actionId = UUID.randomUUID().toString(),
                    targetLabel = app.appName,
                    targetPathOrPackage = app.packageName,
                    category = ScanCategory.APP_CACHE,
                    estimatedBytes = app.cacheBytes,
                    method = CleaningMethod.SKIPPED_PROTECTED,
                    skipReason = "Geschütztes Systempaket '${app.packageName}' darf nicht bereinigt werden."
                )
            )
            return
        }

        val validation = ShellCommandValidator.validatePackageForCacheClear(
            packageName = app.packageName,
            excludedPackages = excludedPackages,
            managedProfilePackages = managedPackages
        )
        when (validation) {
            is ShellCommandValidator.ValidationResult.Denied -> {
                skipped.add(
                    DryRunAction(
                        actionId = UUID.randomUUID().toString(),
                        targetLabel = app.appName,
                        targetPathOrPackage = app.packageName,
                        category = ScanCategory.APP_CACHE,
                        estimatedBytes = app.cacheBytes,
                        method = CleaningMethod.SKIPPED_PROTECTED,
                        skipReason = validation.reason
                    )
                )
            }
            is ShellCommandValidator.ValidationResult.Allowed -> {
                when {
                    shizukuReady && !cacheOnlyBlocked -> {
                        actions.add(
                            DryRunAction(
                                actionId = UUID.randomUUID().toString(),
                                targetLabel = app.appName,
                                targetPathOrPackage = app.packageName,
                                category = ScanCategory.APP_CACHE,
                                estimatedBytes = app.cacheBytes,
                                method = CleaningMethod.SHIZUKU_CACHE_ONLY,
                                exactCommand = validation.canonicalCommand
                            )
                        )
                    }
                    shizukuReady && cacheOnlyBlocked && externalCacheSupported -> {
                        actions.add(
                            DryRunAction(
                                actionId = UUID.randomUUID().toString(),
                                targetLabel = app.appName,
                                targetPathOrPackage = app.packageName,
                                category = ScanCategory.APP_CACHE,
                                estimatedBytes = app.cacheBytes,
                                method = CleaningMethod.SHIZUKU_EXTERNAL_CACHE,
                                skipReason = "Android 15+ UID 2000: Externer Cache via Shizuku, interner Cache via Android-Dialog."
                            )
                        )
                    }
                    else -> {
                        actions.add(
                            DryRunAction(
                                actionId = UUID.randomUUID().toString(),
                                targetLabel = app.appName,
                                targetPathOrPackage = app.packageName,
                                category = ScanCategory.APP_CACHE,
                                estimatedBytes = app.cacheBytes,
                                method = CleaningMethod.NATIVE_ANDROID_FALLBACK,
                                skipReason = if (shizukuReady && cacheOnlyBlocked) {
                                    "Android 15+ UID 2000 blockiert '--cache-only' – nutze 'pm trim-caches' oder den nativen Android-Dialog."
                                } else {
                                    "Shizuku nicht aktiv – nativer Android-Dialog als Fallback."
                                }
                            )
                        )
                    }
                }
            }
        }
    }

    private fun calculateCacheDelta(before: Map<String, Long>, after: Map<String, Long>): Long {
        if (before.isEmpty() || after.isEmpty()) return 0L
        val commonKeys = before.keys.intersect(after.keys)
        return commonKeys.sumOf { pkg ->
            before.getValue(pkg) - after.getValue(pkg)
        }.coerceAtLeast(0L)
    }

    private fun deleteDirectorySafelyWithoutSymlinks(dir: File): Pair<Boolean, Long> {
        var deletedBytes = 0L
        var abortedBySymlink = false
        return try {
            Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(subDir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (Files.isSymbolicLink(subDir) || attrs.isSymbolicLink) {
                        abortedBySymlink = true
                        return FileVisitResult.TERMINATE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (Files.isSymbolicLink(file) || attrs.isSymbolicLink) {
                        abortedBySymlink = true
                        return FileVisitResult.TERMINATE
                    }
                    val size = runCatching { Files.size(file) }.getOrDefault(0L)
                    Files.delete(file)
                    deletedBytes += size
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(subDir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    if (abortedBySymlink) return FileVisitResult.TERMINATE
                    if (!Files.isSymbolicLink(subDir)) {
                        Files.delete(subDir)
                    }
                    return FileVisitResult.CONTINUE
                }
            })
            (!abortedBySymlink && !dir.exists()) to deletedBytes
        } catch (_: Exception) {
            false to deletedBytes
        }
    }

    private fun isInvalidPath(rawPath: String): Boolean {
        val trimmed = rawPath.trim()
        return trimmed.isEmpty() || trimmed.contains("..") || trimmed.contains('\u0000')
    }

    private fun normalizePathKey(path: String): String =
        path.trim().replace('\\', '/').replace(Regex("/+"), "/").trimEnd('/').lowercase()

    private fun isProtectedSystemOrAppDataFile(file: File): Boolean {
        if (isProtectedSystemOrAppDataPath(file.absolutePath)) return true
        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return true
        return isProtectedSystemOrAppDataPath(canonical)
    }

    private fun isProtectedSystemOrAppDataPath(rawPath: String): Boolean {
        val norm = normalizePathKey(rawPath)
        if (norm.isEmpty()) return true
        if (PROTECTED_SYSTEM_PREFIXES.any { norm == it || norm.startsWith("$it/") }) {
            return true
        }
        return ANDROID_APP_DATA_SEGMENT_REGEX.containsMatchIn(norm)
    }

    private fun isProtectedPersonalDirectoryPath(rawPath: String): Boolean {
        val norm = normalizePathKey(rawPath)
        if (norm.isEmpty()) return true
        val knownPrefixes = listOf("/storage/emulated/0", "/sdcard")
        for (prefix in knownPrefixes) {
            if (norm == prefix) return true
            if (norm.startsWith("$prefix/")) {
                val rel = norm.removePrefix(prefix)
                if (PROTECTED_PERSONAL_SUBDIRS.any { rel == it || rel.startsWith("$it/") }) {
                    return true
                }
            }
        }
        val normRoot = normalizePathKey(allowedStorageRoot.absolutePath)
        if (normRoot.isNotEmpty() && norm.startsWith("$normRoot/")) {
            val rel = norm.removePrefix(normRoot)
            if (PROTECTED_PERSONAL_SUBDIRS.any { rel == it || rel.startsWith("$it/") }) {
                return true
            }
        }
        return false
    }

    private fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) "%.2f GB".format(mb / 1024.0) else "%.1f MB".format(mb)
    }

    private companion object {
        const val ONE_CLICK_FALLBACK_MIN_CACHE_BYTES = 1_048_576L
        const val ONE_CLICK_EXTERNAL_MIN_CACHE_BYTES = 5L * 1024L * 1024L
        const val MAX_ONE_CLICK_EXTERNAL_CACHE_APPS = 30
        const val INTERNAL_CACHE_FALLBACK_THRESHOLD_BYTES = 512L * 1024L
        const val SHIZUKU_CIRCUIT_BREAKER_THRESHOLD = 2
        const val SHIZUKU_PACING_DELAY_MS = 120L
        const val TRIM_EXTERNAL_PACING_DELAY_MS = 20L
        const val TRIM_CACHES_SETTLE_DELAY_MS = 300L

        val PROTECTED_SYSTEM_PREFIXES = listOf(
            "/system",
            "/vendor",
            "/product",
            "/system_ext",
            "/apex",
            "/data",
            "/proc",
            "/sys",
            "/dev",
            "/oem",
            "/odm",
            "/mnt/vendor",
            "/efs",
            "/persist",
            "/cache"
        )

        val PROTECTED_PERSONAL_SUBDIRS = listOf(
            "/dcim",
            "/pictures",
            "/movies",
            "/documents",
            "/music",
            "/recordings",
            "/podcasts",
            "/audiobooks",
            "/alarms",
            "/ringtones",
            "/notifications",
            "/android/data",
            "/android/obb"
        )

        val ANDROID_APP_DATA_SEGMENT_REGEX = Regex("(^|/)android/(data|obb)(/|$)")
    }
}
