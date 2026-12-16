package de.cleandroid.pro.domain.cleaner

import de.cleandroid.pro.domain.model.AppStorageInfo
import de.cleandroid.pro.domain.model.CleaningExecutionReport
import de.cleandroid.pro.domain.model.CleaningMethod
import de.cleandroid.pro.domain.model.DryRunAction
import de.cleandroid.pro.domain.model.DryRunPlan
import de.cleandroid.pro.domain.model.ScanCategory
import de.cleandroid.pro.domain.model.ScannedFileItem
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.domain.safety.FileSafetyGuard
import de.cleandroid.pro.domain.safety.ShellCommandValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext

interface CacheCleanerGateway {
    fun currentShizukuState(): ShizukuConnectionState
    suspend fun clearAppCacheOnly(
        packageName: String,
        excludedPackages: Set<String>,
        managedProfilePackages: Set<String>
    ): Pair<Boolean, String>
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
 * - Never performs recursive directory deletions; deletes single validated files only.
 * - Falls back cleanly to native Android app-info dialogs when Shizuku is unavailable.
 */
class CleaningOrchestrator(
    private val cacheGateway: CacheCleanerGateway,
    private val storageMeter: StorageMeter,
    private val allowedStorageRoot: File
) {

    fun buildSafeDryRunPlan(
        apps: List<AppStorageInfo>,
        files: List<ScannedFileItem>,
        excludedPackages: Set<String>,
        excludedPaths: Set<String>,
        includeAppCaches: Boolean = true
    ): DryRunPlan {
        val actions = mutableListOf<DryRunAction>()
        val skipped = mutableListOf<DryRunAction>()
        val shizukuReady = cacheGateway.currentShizukuState() == ShizukuConnectionState.CONNECTED_READY
        val managedPackages = apps.filter { it.isWorkProfileOrManaged }.map { it.packageName }.toSet()

        if (includeAppCaches) {
            for (app in apps) {
                if (app.cacheBytes <= 0L) continue
                val validation = ShellCommandValidator.validatePackageForCacheClear(
                    packageName = app.packageName,
                    excludedPackages = excludedPackages,
                    managedProfilePackages = managedPackages
                )
                when (validation) {
                    is ShellCommandValidator.ValidationResult.Denied -> {
                        skipped.add(
                            DryRunAction(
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
                        if (shizukuReady) {
                            actions.add(
                                DryRunAction(
                                    targetLabel = app.appName,
                                    targetPathOrPackage = app.packageName,
                                    category = ScanCategory.APP_CACHE,
                                    estimatedBytes = app.cacheBytes,
                                    method = CleaningMethod.SHIZUKU_CACHE_ONLY,
                                    exactCommand = validation.canonicalCommand
                                )
                            )
                        } else {
                            actions.add(
                                DryRunAction(
                                    targetLabel = app.appName,
                                    targetPathOrPackage = app.packageName,
                                    category = ScanCategory.APP_CACHE,
                                    estimatedBytes = app.cacheBytes,
                                    method = CleaningMethod.NATIVE_ANDROID_FALLBACK,
                                    skipReason = "Shizuku nicht aktiv – nativer Android-Dialog als Fallback."
                                )
                            )
                        }
                    }
                }
            }
        }

        for (file in files) {
            val isExcluded = file.isExcluded ||
                excludedPaths.any { file.path.startsWith(it, ignoreCase = true) }

            if (!file.eligibleForSafeAutoClean || isExcluded || file.isDirectory) {
                skipped.add(
                    DryRunAction(
                        targetLabel = file.name,
                        targetPathOrPackage = file.path,
                        category = file.category,
                        estimatedBytes = file.sizeBytes,
                        method = CleaningMethod.SKIPPED_PROTECTED,
                        skipReason = when {
                            isExcluded -> "Auf Ausschlussliste"
                            file.isDirectory -> "Verzeichnisse werden nie automatisch rekursiv gelöscht"
                            file.isProtected -> "Geschützte Datei oder persönliches Verzeichnis"
                            else -> "Nur zur manuellen Prüfung freigegeben (${file.category.displayName})"
                        }
                    )
                )
            } else {
                actions.add(
                    DryRunAction(
                        targetLabel = file.name,
                        targetPathOrPackage = file.path,
                        category = file.category,
                        estimatedBytes = file.sizeBytes,
                        method = CleaningMethod.DIRECT_SAFE_DELETE
                    )
                )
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
            usesShizuku = shizukuReady && actions.any { it.method == CleaningMethod.SHIZUKU_CACHE_ONLY },
            dryRunReviewed = false
        )
    }

    suspend fun executeReviewedPlan(
        plan: DryRunPlan,
        excludedPackages: Set<String>,
        excludedPaths: Set<String>,
        managedProfilePackages: Set<String>,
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
        val total = plan.actions.size

        plan.actions.forEachIndexed { index, action ->
            coroutineContext.ensureActive()
            onStepProgress?.invoke(index, total, action.targetLabel)

            when (action.method) {
                CleaningMethod.SHIZUKU_CACHE_ONLY -> {
                    val (ok, output) = cacheGateway.clearAppCacheOnly(
                        packageName = action.targetPathOrPackage,
                        excludedPackages = excludedPackages,
                        managedProfilePackages = managedProfilePackages
                    )
                    if (ok) {
                        succeeded++
                        logs.add("OK [Shizuku --cache-only]: ${action.targetPathOrPackage} ($output)")
                    } else {
                        failed++
                        fallbackPackages.add(action.targetPathOrPackage)
                        logs.add("FALLBACK: ${action.targetPathOrPackage} -> $output")
                    }
                }

                CleaningMethod.DIRECT_SAFE_DELETE -> {
                    val file = File(action.targetPathOrPackage)
                    val verdict = FileSafetyGuard.evaluatePath(
                        rawPath = file.absolutePath,
                        fileSizeBytes = file.length(),
                        ageMillis = (System.currentTimeMillis() - file.lastModified()).coerceAtLeast(0L),
                        excludedPaths = excludedPaths
                    )
                    val safeHandle = FileSafetyGuard.isSafeToDeleteFile(file, allowedStorageRoot)
                    if (verdict.autoCleanAllowed && !verdict.isProtected && safeHandle) {
                        if (file.delete()) {
                            succeeded++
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

                CleaningMethod.NATIVE_ANDROID_FALLBACK -> {
                    fallbackPackages.add(action.targetPathOrPackage)
                    logs.add("NATIVER DIALOG: ${action.targetPathOrPackage}")
                }

                CleaningMethod.SKIPPED_PROTECTED -> {
                    logs.add("ÜBERSPRUNGEN: ${action.targetPathOrPackage}")
                }

                CleaningMethod.SHIZUKU_TRIM_CACHES,
                CleaningMethod.MANUAL_SAFE_DELETE -> {
                    logs.add("ÜBERSPRUNGEN (Welle-2-Stub): ${action.targetPathOrPackage}")
                }
            }
        }

        val afterAvailable = storageMeter.availableBytes()
        val measuredFreed = (afterAvailable - beforeAvailable).coerceAtLeast(0L)
        val finishedAt = System.currentTimeMillis()

        CleaningExecutionReport(
            planId = plan.planId,
            startedAtMillis = startedAt,
            finishedAtMillis = finishedAt,
            availableBeforeBytes = beforeAvailable,
            availableAfterBytes = afterAvailable,
            measuredFreedBytes = measuredFreed,
            estimatedFreedBytes = plan.totalEstimatedBytes,
            succeededCount = succeeded,
            failedCount = failed,
            fallbackRequiredPackages = fallbackPackages,
            summary = "$succeeded bereinigt, $failed fehlgeschlagen/Fallback, real freigegeben: ${formatBytes(measuredFreed)}",
            logs = logs
        )
    }

    private fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) "%.2f GB".format(mb / 1024.0) else "%.1f MB".format(mb)
    }
}
