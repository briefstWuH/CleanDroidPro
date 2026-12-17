package de.cleandroid.pro.ui.viewmodel

import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import de.cleandroid.pro.CleanDroidApplication
import de.cleandroid.pro.accessibility.AccessibilityCacheAutomationBus
import de.cleandroid.pro.data.local.AppSizeSnapshotEntity
import de.cleandroid.pro.data.local.CleanDroidSettings
import de.cleandroid.pro.data.local.CleaningHistoryEntity
import de.cleandroid.pro.data.local.ExclusionRuleEntity
import de.cleandroid.pro.data.local.QuarantineItemEntity
import de.cleandroid.pro.data.local.SettingsBackupCodec
import de.cleandroid.pro.data.local.StorageSnapshotEntity
import de.cleandroid.pro.domain.cleaner.CacheCleanerGateway
import de.cleandroid.pro.domain.cleaner.CleaningOrchestrator
import de.cleandroid.pro.domain.cleaner.StorageMeter
import de.cleandroid.pro.domain.cleaner.TrimCachesCalculator
import de.cleandroid.pro.domain.model.AppGrowthInfo
import de.cleandroid.pro.domain.model.AppStorageInfo
import de.cleandroid.pro.domain.model.CleaningExecutionReport
import de.cleandroid.pro.domain.model.CleaningMethod
import de.cleandroid.pro.domain.model.DiagnosticCheck
import de.cleandroid.pro.domain.model.DryRunAction
import de.cleandroid.pro.domain.model.DryRunPlan
import de.cleandroid.pro.domain.model.FullScanResult
import de.cleandroid.pro.domain.model.ScanCategory
import de.cleandroid.pro.domain.model.ScannedFileItem
import de.cleandroid.pro.domain.model.ScheduleFrequency
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.domain.safety.FileSafetyGuard
import de.cleandroid.pro.domain.safety.QuarantineManager
import de.cleandroid.pro.domain.safety.ShellCommandValidator
import de.cleandroid.pro.domain.scanner.ScanProgress
import de.cleandroid.pro.domain.scanner.ScannerAggregationHelper
import de.cleandroid.pro.shizuku.PermissionRequestOutcome
import de.cleandroid.pro.shizuku.ShizukuCapabilities
import de.cleandroid.pro.shizuku.ShizukuSettingsCacheAutomation
import de.cleandroid.pro.shizuku.ShizukuUiAutomationGateway
import de.cleandroid.pro.ui.CleanDroidFormatters
import de.cleandroid.pro.util.PermissionHelper
import de.cleandroid.pro.widget.StorageWidgetProvider
import de.cleandroid.pro.widget.WidgetSnapshotStore
import de.cleandroid.pro.worker.ScheduledCleanWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Pure calculator determining per-app storage growth against the earliest snapshot in the lookback window.
 */
object AppGrowthCalculator {

    fun computeTopGrowingApps(
        currentApps: List<AppStorageInfo>,
        pastSnapshots: List<AppSizeSnapshotEntity>,
        limit: Int = 10
    ): List<AppGrowthInfo> {
        if (currentApps.isEmpty() || pastSnapshots.isEmpty() || limit <= 0) {
            return emptyList()
        }

        val earliestByPackage = HashMap<String, AppSizeSnapshotEntity>(pastSnapshots.size)
        for (snapshot in pastSnapshots) {
            val existing = earliestByPackage[snapshot.packageName]
            if (existing == null || snapshot.snapshotTimestampMillis < existing.snapshotTimestampMillis) {
                earliestByPackage[snapshot.packageName] = snapshot
            }
        }

        return currentApps
            .asSequence()
            .distinctBy { it.packageName }
            .mapNotNull { appInfo ->
                val baseline = earliestByPackage[appInfo.packageName] ?: return@mapNotNull null
                val deltaBytes = appInfo.totalBytes - baseline.totalBytes
                if (deltaBytes > 0L) {
                    AppGrowthInfo(
                        packageName = appInfo.packageName,
                        appName = appInfo.appName,
                        currentBytes = appInfo.totalBytes,
                        deltaBytes = deltaBytes
                    )
                } else {
                    null
                }
            }
            .sortedWith(
                compareByDescending<AppGrowthInfo> { it.deltaBytes }
                    .thenByDescending { it.currentBytes }
                    .thenBy { it.appName }
            )
            .take(limit)
            .toList()
    }
}

data class CleanDroidUiState(
    val isScanning: Boolean = false,
    val scanProgress: ScanProgress = ScanProgress("Bereit für Speicheranalyse", 0f),
    val scanResult: FullScanResult? = null,
    val pendingDryRunPlan: DryRunPlan? = null,
    val isCleaning: Boolean = false,
    val cleaningStatusText: String = "",
    val lastReport: CleaningExecutionReport? = null,
    val diagnosticChecks: List<DiagnosticCheck> = emptyList(),
    val isRunningDiagnostics: Boolean = false,
    val statusMessage: String? = null,
    val cleaningProgressFraction: Float = 0f,
    val pendingDryRunIsManual: Boolean = false,
    val pendingMediaTrashUris: List<Uri> = emptyList(),
    val pendingMediaTrashPaths: Set<String> = emptySet(),
    val shizukuRationaleVisible: Boolean = false,
    val pendingAutoLaunchFallbackPackage: String? = null
)

class CleanDroidViewModel(
    private val app: CleanDroidApplication
) : ViewModel() {

    private data class PendingMediaTrashContinuation(
        val plan: DryRunPlan,
        val triggerSource: String,
        val startedAtMillis: Long,
        val availableBeforeBytes: Long,
        val mediaActions: List<DryRunAction>,
        val nonMediaReport: CleaningExecutionReport?,
        val scanSnapshot: FullScanResult?
    )

    private data class PendingAccessibilityAutomation(
        val plan: DryRunPlan,
        val baseReport: CleaningExecutionReport,
        val triggerSource: String,
        val beforeAvailableBytes: Long,
        val beforeCacheByPackage: Map<String, Long>,
        val scanSnapshot: FullScanResult?,
        val notificationsEnabled: Boolean
    )

    private val _uiState = MutableStateFlow(CleanDroidUiState())
    val uiState: StateFlow<CleanDroidUiState> = _uiState.asStateFlow()

    val shizukuState: StateFlow<ShizukuConnectionState> = app.shizukuBridge.connectionState
    val shizukuCapabilities: StateFlow<ShizukuCapabilities> = app.shizukuBridge.capabilities
    val accessibilityServiceConnected: StateFlow<Boolean> = AccessibilityCacheAutomationBus.serviceConnected

    val history: StateFlow<List<CleaningHistoryEntity>> = app.database.historyDao()
        .observeAllHistory()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val totalFreedBytes: StateFlow<Long> = app.database.historyDao()
        .observeTotalFreedBytes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    val totalRuns: StateFlow<Int> = app.database.historyDao()
        .observeTotalRuns()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val storageSnapshots: StateFlow<List<StorageSnapshotEntity>> = app.database.snapshotDao()
        .observeRecentSnapshots(RECENT_STORAGE_SNAPSHOT_LIMIT)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val topGrowingApps: StateFlow<List<AppGrowthInfo>> = combine(
        uiState.map { it.scanResult }.distinctUntilChanged(),
        app.database.snapshotDao().observeAppSnapshotsSince(System.currentTimeMillis() - SEVEN_DAYS_MILLIS)
    ) { scanResult, snapshots ->
        AppGrowthCalculator.computeTopGrowingApps(
            currentApps = scanResult?.apps.orEmpty(),
            pastSnapshots = snapshots
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val quarantineItems: StateFlow<List<QuarantineItemEntity>> = app.database.quarantineDao()
        .observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val exclusions: StateFlow<List<ExclusionRuleEntity>> = app.database.exclusionDao()
        .observeAllRules()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val settings: StateFlow<CleanDroidSettings> = app.settingsRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CleanDroidSettings())

    private val allowedStorageRoot: File = Environment.getExternalStorageDirectory()

    private var pendingTriggerSource: String = TRIGGER_MANUAL_ONE_CLICK
    private var pendingMediaTrashContinuation: PendingMediaTrashContinuation? = null
    private var pendingAccessibilityAutomation: PendingAccessibilityAutomation? = null
    private var activeScanJob: Job? = null
    private var activeCleanJob: Job? = null

    private val orchestrator = CleaningOrchestrator(
        cacheGateway = object : CacheCleanerGateway {
            override fun currentShizukuState(): ShizukuConnectionState = app.shizukuBridge.refreshConnectionState()

            override suspend fun clearAppCacheOnly(
                packageName: String,
                excludedPackages: Set<String>,
                managedProfilePackages: Set<String>
            ): Pair<Boolean, String> {
                val res = app.shizukuBridge.clearPackageCacheOnly(packageName, excludedPackages, managedProfilePackages)
                return res.success to res.output
            }

            override suspend fun trimSystemCaches(targetBytes: Long): Pair<Boolean, String> {
                val res = app.shizukuBridge.trimSystemCaches(targetBytes)
                return res.success to res.output
            }

            override fun measureAppCaches(packages: Collection<String>): Map<String, Long> =
                app.scannerEngine.measureAppCaches(packages)

            override fun isCacheOnlyKnownBlocked(): Boolean = app.shizukuBridge.isCacheOnlyKnownBlocked()

            override fun isTrimCachesSupported(): Boolean = app.shizukuBridge.isTrimCachesSupported()

            override fun isExternalCacheSupported(): Boolean = app.shizukuBridge.isExternalCacheSupported()

            override suspend fun clearExternalAppCache(
                packageName: String,
                excludedPackages: Set<String>,
                managedProfilePackages: Set<String>
            ): Pair<Boolean, String> {
                val res = app.shizukuBridge.clearExternalAppCache(packageName, excludedPackages, managedProfilePackages)
                return res.success to res.output
            }
        },
        storageMeter = object : StorageMeter {
            override fun availableBytes(): Long = app.scannerEngine.measureAvailableDataBytes()
        },
        allowedStorageRoot = allowedStorageRoot,
        quarantineHandler = { file, category ->
            val retentionDays = app.settingsRepository.currentSettings().quarantineRetentionDays
            app.quarantineManager.quarantineFile(file, category, retentionDays) != null
        }
    )

    init {
        viewModelScope.launch {
            runCatching { app.quarantineManager.purgeExpired() }
        }
        viewModelScope.launch {
            AccessibilityCacheAutomationBus.completedResults.collect { result ->
                onAccessibilityAutomationCompleted(result)
            }
        }
        startFullScan()
        runDiagnostics()
    }

    fun startFullScan() {
        launchFullScan(clearStatusMessage = true, includeDuplicates = true)
    }

    fun cancelActiveOperation() {
        val cancelledScan = activeScanJob?.isActive == true
        val cancelledClean = activeCleanJob?.isActive == true
        val cancelledAuto = pendingAccessibilityAutomation != null ||
            AccessibilityCacheAutomationBus.activeSession.value != null
        activeScanJob?.cancel()
        activeCleanJob?.cancel()
        activeScanJob = null
        activeCleanJob = null
        if (cancelledScan || cancelledClean || cancelledAuto) {
            pendingMediaTrashContinuation = null
            pendingAccessibilityAutomation = null
            AccessibilityCacheAutomationBus.abort(abortedByUser = true)
            _uiState.update {
                it.copy(
                    isScanning = false,
                    isCleaning = false,
                    cleaningProgressFraction = 0f,
                    cleaningStatusText = "",
                    pendingMediaTrashUris = emptyList(),
                    pendingMediaTrashPaths = emptySet(),
                    pendingAutoLaunchFallbackPackage = null,
                    statusMessage = "Vorgang abgebrochen."
                )
            }
        }
    }

    private fun launchFullScan(clearStatusMessage: Boolean, includeDuplicates: Boolean = true) {
        if (_uiState.value.isScanning) return
        val previousScan = _uiState.value.scanResult
        activeScanJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isScanning = true,
                    scanProgress = ScanProgress("Starte Speicheranalyse…", 0.02f),
                    statusMessage = if (clearStatusMessage) null else it.statusMessage
                )
            }
            try {
                val currentExclusions = app.database.exclusionDao().getAllRulesSnapshot()
                val excludedPkgs = currentExclusions.filter { it.ruleType == "PACKAGE" }.map { it.targetValue }.toSet()
                val excludedPaths = currentExclusions.filter { it.ruleType == "PATH" }.map { it.targetValue }.toSet()
                val currentSettings = app.settingsRepository.currentSettings()
                var lastProgressMs = 0L
                var lastPhase = ""

                val rawResult = app.scannerEngine.runFullScan(
                    excludedPackages = excludedPkgs,
                    excludedPaths = excludedPaths,
                    largeFileThresholdBytes = currentSettings.largeFileThresholdMb * 1024L * 1024L,
                    oldApkDaysThreshold = currentSettings.oldApkDaysThreshold,
                    excludeWorkProfile = currentSettings.excludeWorkProfileByDefault,
                    tempFileMinAgeHours = currentSettings.tempFileMinAgeHours,
                    includeDuplicates = includeDuplicates,
                    onProgress = { progress ->
                        val nowMs = System.currentTimeMillis()
                        val isMilestone = progress.phase != lastPhase ||
                            progress.progressFraction <= 0.05f ||
                            progress.progressFraction >= 0.99f
                        if (isMilestone || (nowMs - lastProgressMs) >= PROGRESS_THROTTLE_MS) {
                            lastProgressMs = nowMs
                            lastPhase = progress.phase
                            _uiState.update { it.copy(scanProgress = progress) }
                        }
                    }
                )

                val result = if (!includeDuplicates && previousScan != null && previousScan.duplicateGroups.isNotEmpty()) {
                    val retainedDuplicates = withContext(Dispatchers.IO) {
                        previousScan.duplicateGroups.mapNotNull { group ->
                            val existingFiles = group.files.filter { item ->
                                !FileSafetyGuard.isPathExcluded(item.path, excludedPaths) && File(item.path).exists()
                            }
                            if (existingFiles.size > 1) group.copy(files = existingFiles) else null
                        }
                    }
                    val updatedReviewBytes = ScannerAggregationHelper.calculateReviewableBytes(
                        scannedFiles = rawResult.files,
                        duplicates = retainedDuplicates,
                        messengerGroups = rawResult.messengerGroups
                    )
                    rawResult.copy(
                        duplicateGroups = retainedDuplicates,
                        storageOverview = rawResult.storageOverview.copy(reviewableBytes = updatedReviewBytes)
                    )
                } else {
                    rawResult
                }

                _uiState.update { it.copy(scanResult = result) }
                persistSnapshotsAndRefreshWidget(
                    scanResult = result,
                    report = null,
                    forceDbSnapshot = false
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Speicheranalyse fehlgeschlagen: ${e.message ?: e::class.simpleName}")
                }
            } finally {
                if (activeScanJob === coroutineContext[Job]) {
                    activeScanJob = null
                }
                _uiState.update { it.copy(isScanning = false) }
            }
        }
    }

    fun prepareSafeOneClickDryRun() {
        val scan = _uiState.value.scanResult ?: return
        viewModelScope.launch {
            try {
                val rules = withContext(Dispatchers.IO) {
                    app.shizukuBridge.ensureCapabilitiesProbed()
                    app.database.exclusionDao().getAllRulesSnapshot()
                }
                val (availableBytes, totalBytes) = withContext(Dispatchers.IO) {
                    app.scannerEngine.measureAvailableDataBytes() to
                        app.scannerEngine.measureTotalDataBytes()
                }
                val (trimTarget, trimEstimate) = TrimCachesCalculator.compute(
                    availableBytes = availableBytes,
                    totalBytes = totalBytes,
                    allAppCacheBytes = scan.apps.sumOf { it.cacheBytes }
                )
                val plan = withContext(Dispatchers.Default) {
                    val excludedPkgs = rules.filter { it.ruleType == "PACKAGE" }.map { it.targetValue }.toSet()
                    val excludedPaths = rules.filter { it.ruleType == "PATH" }.map { it.targetValue }.toSet()
                    orchestrator.buildSafeDryRunPlan(
                        apps = scan.apps,
                        files = scan.files,
                        excludedPackages = excludedPkgs,
                        excludedPaths = excludedPaths,
                        includeAppCaches = true,
                        trimCachesTargetBytes = trimTarget,
                        trimCachesEstimatedBytes = trimEstimate
                    )
                }
                pendingTriggerSource = TRIGGER_MANUAL_ONE_CLICK
                _uiState.update {
                    it.copy(
                        pendingDryRunPlan = plan,
                        pendingDryRunIsManual = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Dry-Run-Vorschau fehlgeschlagen: ${e.message ?: e::class.simpleName}")
                }
            }
        }
    }

    fun prepareSelectiveAppsDryRun(packages: Set<String>) {
        if (packages.isEmpty()) return
        val scan = _uiState.value.scanResult ?: return
        viewModelScope.launch {
            try {
                val rules = withContext(Dispatchers.IO) {
                    app.shizukuBridge.ensureCapabilitiesProbed()
                    app.database.exclusionDao().getAllRulesSnapshot()
                }
                val plan = withContext(Dispatchers.Default) {
                    val excludedPkgs = rules.filter { it.ruleType == "PACKAGE" }.map { it.targetValue }.toSet()
                    val selectedApps = scan.apps.filter { it.packageName in packages }
                    if (selectedApps.isEmpty()) return@withContext null
                    orchestrator.buildSelectiveAppDryRunPlan(
                        apps = selectedApps,
                        excludedPackages = excludedPkgs
                    )
                } ?: return@launch
                pendingTriggerSource = TRIGGER_SELECTIVE_APP
                _uiState.update {
                    it.copy(
                        pendingDryRunPlan = plan,
                        pendingDryRunIsManual = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "App-Bereinigungsvorschau fehlgeschlagen: ${e.message ?: e::class.simpleName}")
                }
            }
        }
    }

    fun prepareBulkTrimCachesDryRun() {
        val scan = _uiState.value.scanResult
        viewModelScope.launch {
            try {
                val (availableBytes, totalBytes) = withContext(Dispatchers.IO) {
                    app.shizukuBridge.ensureCapabilitiesProbed()
                    app.scannerEngine.measureAvailableDataBytes() to
                        app.scannerEngine.measureTotalDataBytes()
                }
                val plan = withContext(Dispatchers.Default) {
                    val allCacheBytes = scan?.apps?.sumOf { it.cacheBytes } ?: 0L
                    val (targetBytes, estimatedReclaimBytes) = TrimCachesCalculator.compute(
                        availableBytes = availableBytes,
                        totalBytes = totalBytes,
                        allAppCacheBytes = allCacheBytes
                    )
                    orchestrator.buildBulkTrimCachesDryRunPlan(
                        targetBytes = targetBytes,
                        estimatedReclaimableBytes = estimatedReclaimBytes
                    )
                }
                pendingTriggerSource = TRIGGER_BULK_TRIM_CACHES
                _uiState.update {
                    it.copy(
                        pendingDryRunPlan = plan,
                        pendingDryRunIsManual = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Cache-Trim-Vorschau fehlgeschlagen: ${e.message ?: e::class.simpleName}")
                }
            }
        }
    }

    fun prepareManualFilesDryRun(files: List<ScannedFileItem>) {
        if (files.isEmpty()) return
        val scan = _uiState.value.scanResult ?: return
        viewModelScope.launch {
            try {
                val rules = withContext(Dispatchers.IO) {
                    app.database.exclusionDao().getAllRulesSnapshot()
                }
                val plan = withContext(Dispatchers.Default) {
                    val excludedPaths = rules.filter { it.ruleType == "PATH" }.map { it.targetValue }.toSet()
                    orchestrator.buildManualFilesDryRunPlan(
                        selectedFiles = files,
                        duplicateGroups = scan.duplicateGroups,
                        excludedPaths = excludedPaths
                    )
                }
                pendingTriggerSource = TRIGGER_MANUAL_REVIEW
                _uiState.update {
                    it.copy(
                        pendingDryRunPlan = plan,
                        pendingDryRunIsManual = true
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Dateiauswahl-Vorschau fehlgeschlagen: ${e.message ?: e::class.simpleName}")
                }
            }
        }
    }

    fun toggleDryRunAction(actionId: String) {
        _uiState.update { state ->
            val plan = state.pendingDryRunPlan ?: return@update state
            val updatedActions = plan.actions.map { action ->
                if (action.actionId == actionId) action.copy(selected = !action.selected) else action
            }
            val updatedEstimated = updatedActions
                .filter {
                    it.selected &&
                        it.method != CleaningMethod.NATIVE_ANDROID_FALLBACK &&
                        it.method != CleaningMethod.SKIPPED_PROTECTED
                }
                .sumOf { it.estimatedBytes }
            val updatedUsesShizuku = updatedActions.any {
                it.selected && (
                    it.method == CleaningMethod.SHIZUKU_CACHE_ONLY ||
                        it.method == CleaningMethod.SHIZUKU_TRIM_CACHES ||
                        it.method == CleaningMethod.SHIZUKU_EXTERNAL_CACHE
                    )
            }
            state.copy(
                pendingDryRunPlan = plan.copy(
                    actions = updatedActions,
                    totalEstimatedBytes = updatedEstimated,
                    usesShizuku = updatedUsesShizuku
                )
            )
        }
    }

    fun dismissDryRun() {
        _uiState.update {
            it.copy(
                pendingDryRunPlan = null,
                pendingDryRunIsManual = false
            )
        }
    }

    /**
     * Executes the reviewed Dry-Run plan.
     *
     * Zweistufiger Ablauf bei manueller Bereinigung mit aktiviertem Papierkorb (`pendingDryRunIsManual && trashModeEnabled`):
     * 1. Alle selektierten regulären Datei-Aktionen werden via [QuarantineManager.resolveMediaStoreUris] auf
     *    MediaStore-URIs geprüft (Verzeichnisse wie EMPTY_DIR/ORPHANED_DIR werden nie über MediaStore aufgelöst).
     * 2. Falls `mediaUris.isNotEmpty()`, werden zunächst alle Nicht-Media-Aktionen (inkl. Ordner & Nicht-Media-Dateien
     *    in die lokale Quarantäne) über [CleaningOrchestrator.executeReviewedPlan] ausgeführt.
     * 3. Danach werden `pendingMediaTrashUris` und `pendingMediaTrashPaths` im [CleanDroidUiState] veröffentlicht
     *    und der Zwischenstand in [pendingMediaTrashContinuation] gesichert, sodass die UI `MediaStore.createTrashRequest`
     *    starten kann. Sobald die UI [onMediaTrashCompleted] aufruft, wird der Abschlussbericht erzeugt, die
     *    Historie + Snapshot + Widget-Refresh geschrieben und abschließend ein neuer Scan gestartet.
     * 4. Ohne MediaStore-URIs (oder bei automatischen/Cache-/Nicht-Papierkorb-Plänen) läuft [executeReviewedPlan]
     *    direkt in einem Schritt durch.
     */
    fun confirmAndExecuteDryRun() {
        if (_uiState.value.isCleaning || _uiState.value.pendingMediaTrashUris.isNotEmpty()) return
        val plan = _uiState.value.pendingDryRunPlan ?: return
        val isManual = _uiState.value.pendingDryRunIsManual
        val triggerSource = pendingTriggerSource
        val scan = _uiState.value.scanResult

        activeCleanJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    pendingDryRunPlan = null,
                    pendingDryRunIsManual = false,
                    isCleaning = true,
                    cleaningProgressFraction = 0f,
                    cleaningStatusText = "Dry-Run bestätigt – sichere Bereinigung läuft…"
                )
            }

            var waitingForMediaTrash = false
            var lastCleanProgressMs = 0L
            val publishStepProgress: (Int, Int, String) -> Unit = { done, total, label ->
                val nowMs = System.currentTimeMillis()
                if (done == 0 || done >= total - 1 || (nowMs - lastCleanProgressMs) >= PROGRESS_THROTTLE_MS) {
                    lastCleanProgressMs = nowMs
                    val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                    _uiState.update {
                        it.copy(
                            cleaningStatusText = "Bereinige ($done/$total): $label",
                            cleaningProgressFraction = fraction
                        )
                    }
                }
            }
            try {
                val rules = app.database.exclusionDao().getAllRulesSnapshot()
                val excludedPkgs = rules.filter { it.ruleType == "PACKAGE" }.map { it.targetValue }.toSet()
                val excludedPaths = rules.filter { it.ruleType == "PATH" }.map { it.targetValue }.toSet()
                val managedPkgs = scan?.apps?.filter { it.isWorkProfileOrManaged }?.map { it.packageName }?.toSet().orEmpty()
                val currentSettings = app.settingsRepository.currentSettings()
                val oldApkAgeMillis = currentSettings.oldApkDaysThreshold * DAY_MILLIS
                val tempFileMinAgeMillis = currentSettings.tempFileMinAgeHours * HOUR_MILLIS
                val useQuarantineForManual = isManual && currentSettings.trashModeEnabled

                if (useQuarantineForManual) {
                    val regularFileEntries = plan.actions
                        .asSequence()
                        .filter { action ->
                            action.selected &&
                                action.method == CleaningMethod.MANUAL_SAFE_DELETE &&
                                action.category != ScanCategory.ORPHANED_DIR &&
                                action.category != ScanCategory.EMPTY_DIR
                        }
                        .mapNotNull { action ->
                            val file = File(action.targetPathOrPackage)
                            if (FileSafetyGuard.isSafeToDeleteFile(file, allowedStorageRoot) &&
                                !FileSafetyGuard.isPathExcluded(file.absolutePath, excludedPaths)
                            ) {
                                action to file
                            } else {
                                null
                            }
                        }
                        .distinctBy { it.second.absolutePath }
                        .toList()

                    if (regularFileEntries.isNotEmpty()) {
                        val (mediaUris, nonMediaFiles) = withContext(Dispatchers.IO) {
                            app.quarantineManager.resolveMediaStoreUris(
                                app,
                                regularFileEntries.map { it.second }
                            )
                        }

                        if (mediaUris.isNotEmpty()) {
                            val nonMediaPathSet = nonMediaFiles.map { it.absolutePath }.toSet()
                            val mediaEntries = regularFileEntries.filter { (_, file) ->
                                file.absolutePath !in nonMediaPathSet
                            }
                            val mediaActionIds = mediaEntries.map { it.first.actionId }.toSet()
                            val mediaPaths = mediaEntries.map { it.first.targetPathOrPackage }.toSet()
                            val nonMediaActions = plan.actions.filter { it.actionId !in mediaActionIds }

                            val startedAt = System.currentTimeMillis()
                            val availableBefore = withContext(Dispatchers.IO) {
                                app.scannerEngine.measureAvailableDataBytes()
                            }

                            val nonMediaReport = if (nonMediaActions.any { it.selected }) {
                                orchestrator.executeReviewedPlan(
                                    plan = plan.copy(actions = nonMediaActions, dryRunReviewed = true),
                                    excludedPackages = excludedPkgs,
                                    excludedPaths = excludedPaths,
                                    managedProfilePackages = managedPkgs,
                                    oldApkAgeMillis = oldApkAgeMillis,
                                    tempFileMinAgeMillis = tempFileMinAgeMillis,
                                    useQuarantineForManual = true,
                                    onStepProgress = publishStepProgress
                                )
                            } else {
                                null
                            }

                            pendingMediaTrashContinuation = PendingMediaTrashContinuation(
                                plan = plan,
                                triggerSource = triggerSource,
                                startedAtMillis = startedAt,
                                availableBeforeBytes = availableBefore,
                                mediaActions = mediaEntries.map { it.first },
                                nonMediaReport = nonMediaReport,
                                scanSnapshot = scan
                            )
                            waitingForMediaTrash = true
                            _uiState.update {
                                it.copy(
                                    cleaningStatusText = "System-Papierkorb für ${mediaUris.size} Mediendatei(en) bestätigen…",
                                    cleaningProgressFraction = if (nonMediaReport != null) 0.75f else 0.25f,
                                    pendingMediaTrashUris = mediaUris,
                                    pendingMediaTrashPaths = mediaPaths
                                )
                            }
                            return@launch
                        }
                    }
                }

                val cachedPackageNames = scan?.apps
                    ?.filter { it.cacheBytes > 0L }
                    ?.map { it.packageName }
                    .orEmpty()
                val report = orchestrator.executeReviewedPlan(
                    plan = plan.copy(dryRunReviewed = true),
                    excludedPackages = excludedPkgs,
                    excludedPaths = excludedPaths,
                    managedProfilePackages = managedPkgs,
                    oldApkAgeMillis = oldApkAgeMillis,
                    tempFileMinAgeMillis = tempFileMinAgeMillis,
                    useQuarantineForManual = useQuarantineForManual,
                    allCachedPackagesForTrimMeasurement = cachedPackageNames,
                    onStepProgress = publishStepProgress
                )

                finalizeCleaningExecution(
                    plan = plan,
                    report = report,
                    triggerSource = triggerSource,
                    scan = scan,
                    notificationsEnabled = currentSettings.notificationsEnabled
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pendingMediaTrashContinuation = null
                _uiState.update {
                    it.copy(
                        pendingMediaTrashUris = emptyList(),
                        pendingMediaTrashPaths = emptySet(),
                        statusMessage = "Bereinigung fehlgeschlagen: ${e.message ?: e::class.simpleName}"
                    )
                }
            } finally {
                if (activeCleanJob === coroutineContext[Job]) {
                    activeCleanJob = null
                }
                if (!waitingForMediaTrash) {
                    _uiState.update {
                        it.copy(
                            isCleaning = false,
                            cleaningProgressFraction = 0f,
                            cleaningStatusText = ""
                        )
                    }
                }
            }
        }
    }

    /**
     * Completes a two-stage manual cleaning run after the UI returns the result of
     * `MediaStore.createTrashRequest` for [CleanDroidUiState.pendingMediaTrashUris].
     */
    fun onMediaTrashCompleted(succeeded: Boolean) {
        val continuation = pendingMediaTrashContinuation
        pendingMediaTrashContinuation = null
        _uiState.update {
            it.copy(
                pendingMediaTrashUris = emptyList(),
                pendingMediaTrashPaths = emptySet()
            )
        }
        if (continuation == null) {
            _uiState.update {
                it.copy(
                    isCleaning = false,
                    cleaningProgressFraction = 0f,
                    cleaningStatusText = ""
                )
            }
            return
        }

        activeCleanJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isCleaning = true,
                    cleaningProgressFraction = 0.9f,
                    cleaningStatusText = "Bereinigung wird abgeschlossen…"
                )
            }
            try {
                val afterAvailable = withContext(Dispatchers.IO) {
                    app.scannerEngine.measureAvailableDataBytes()
                }
                val finishedAt = System.currentTimeMillis()
                val measuredFreed = (afterAvailable - continuation.availableBeforeBytes).coerceAtLeast(0L)
                val nonMedia = continuation.nonMediaReport
                val mediaLogs = continuation.mediaActions.map { action ->
                    if (succeeded) {
                        "OK [System-Papierkorb]: ${action.targetLabel}"
                    } else {
                        "ABGEBROCHEN [System-Papierkorb]: ${action.targetLabel}"
                    }
                }
                val mediaSucceeded = if (succeeded) continuation.mediaActions.size else 0
                val mediaFailed = if (succeeded) 0 else continuation.mediaActions.size
                val totalSucceeded = (nonMedia?.succeededCount ?: 0) + mediaSucceeded
                val totalFailed = (nonMedia?.failedCount ?: 0) + mediaFailed
                val quarantinedCount = nonMedia?.quarantinedCount ?: 0
                val mediaEstimated = continuation.mediaActions.sumOf { it.estimatedBytes }
                val totalEstimated = (nonMedia?.estimatedFreedBytes ?: 0L) + mediaEstimated

                val qualifierParts = buildList {
                    if (mediaSucceeded > 0) add("$mediaSucceeded im System-Papierkorb")
                    if (quarantinedCount > 0) add("$quarantinedCount in Quarantäne")
                }
                val countLabel = if (qualifierParts.isNotEmpty()) {
                    "$totalSucceeded bereinigt (${qualifierParts.joinToString(", ")})"
                } else {
                    "$totalSucceeded bereinigt"
                }
                val summary = "$countLabel, $totalFailed fehlgeschlagen/abgebrochen, real freigegeben: ${CleanDroidFormatters.formatBytes(measuredFreed)}"

                val combinedReport = CleaningExecutionReport(
                    planId = continuation.plan.planId,
                    startedAtMillis = continuation.startedAtMillis,
                    finishedAtMillis = finishedAt,
                    availableBeforeBytes = continuation.availableBeforeBytes,
                    availableAfterBytes = afterAvailable,
                    measuredFreedBytes = measuredFreed,
                    estimatedFreedBytes = totalEstimated,
                    succeededCount = totalSucceeded,
                    failedCount = totalFailed,
                    fallbackRequiredPackages = nonMedia?.fallbackRequiredPackages.orEmpty(),
                    summary = summary,
                    logs = nonMedia?.logs.orEmpty() + mediaLogs,
                    measuredCacheDeltaBytes = nonMedia?.measuredCacheDeltaBytes ?: 0L,
                    deletedFilesBytes = nonMedia?.deletedFilesBytes ?: 0L,
                    quarantinedCount = quarantinedCount
                )

                val currentSettings = app.settingsRepository.currentSettings()
                finalizeCleaningExecution(
                    plan = continuation.plan,
                    report = combinedReport,
                    triggerSource = continuation.triggerSource,
                    scan = continuation.scanSnapshot,
                    notificationsEnabled = currentSettings.notificationsEnabled
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Abschluss nach System-Papierkorb fehlgeschlagen: ${e.message ?: e::class.simpleName}")
                }
            } finally {
                if (activeCleanJob === coroutineContext[Job]) {
                    activeCleanJob = null
                }
                _uiState.update {
                    it.copy(
                        isCleaning = false,
                        cleaningProgressFraction = 0f,
                        cleaningStatusText = ""
                    )
                }
            }
        }
    }

    private suspend fun finalizeCleaningExecution(
        plan: DryRunPlan,
        report: CleaningExecutionReport,
        triggerSource: String,
        scan: FullScanResult?,
        notificationsEnabled: Boolean
    ) {
        if (report.fallbackRequiredPackages.isNotEmpty()) {
            val shizukuUiAuto = withContext(Dispatchers.IO) {
                app.shizukuBridge.ensureCapabilitiesProbed()
                app.shizukuBridge.refreshConnectionState() == ShizukuConnectionState.CONNECTED_READY &&
                    app.shizukuBridge.isUiAutomationSupported()
            }
            if (shizukuUiAuto) {
                val (beforeAvailable, beforeCaches) = withContext(Dispatchers.IO) {
                    app.scannerEngine.measureAvailableDataBytes() to
                        app.scannerEngine.measureAppCaches(report.fallbackRequiredPackages)
                }
                val pending = PendingAccessibilityAutomation(
                    plan = plan,
                    baseReport = report,
                    triggerSource = triggerSource,
                    beforeAvailableBytes = beforeAvailable,
                    beforeCacheByPackage = beforeCaches,
                    scanSnapshot = scan,
                    notificationsEnabled = notificationsEnabled
                )
                runShizukuSettingsAutoClean(pending, report.fallbackRequiredPackages)
                return
            }

            if (AccessibilityCacheAutomationBus.isServiceConnected()) {
                val (beforeAvailable, beforeCaches) = withContext(Dispatchers.IO) {
                    app.scannerEngine.measureAvailableDataBytes() to
                        app.scannerEngine.measureAppCaches(report.fallbackRequiredPackages)
                }
                val started = AccessibilityCacheAutomationBus.startQueue(
                    planId = report.planId,
                    packages = report.fallbackRequiredPackages
                )
                if (started) {
                    pendingAccessibilityAutomation = PendingAccessibilityAutomation(
                        plan = plan,
                        baseReport = report,
                        triggerSource = triggerSource,
                        beforeAvailableBytes = beforeAvailable,
                        beforeCacheByPackage = beforeCaches,
                        scanSnapshot = scan,
                        notificationsEnabled = notificationsEnabled
                    )
                    _uiState.update {
                        it.copy(
                            lastReport = report,
                            statusMessage = "Auto-Cache-Assistent leert ${report.fallbackRequiredPackages.size} App(s) automatisch…",
                            pendingAutoLaunchFallbackPackage = report.fallbackRequiredPackages.first()
                        )
                    }
                    return
                }
            }
        }

        val autoLaunchPkg = if (
            report.fallbackRequiredPackages.size == 1 &&
            (triggerSource == TRIGGER_SELECTIVE_APP || report.succeededCount == 0)
        ) {
            report.fallbackRequiredPackages.first()
        } else {
            null
        }
        val isFallbackHandOffOnly = report.succeededCount == 0 &&
            report.failedCount == 0 &&
            report.fallbackRequiredPackages.isNotEmpty()

        if (!isFallbackHandOffOnly) {
            app.database.historyDao().insert(
                CleaningHistoryEntity(
                    timestampMillis = report.finishedAtMillis,
                    triggerSource = triggerSource,
                    measuredFreedBytes = report.measuredFreedBytes,
                    estimatedFreedBytes = report.estimatedFreedBytes,
                    itemsCleanedCount = report.succeededCount,
                    shizukuUsed = plan.usesShizuku,
                    dryRunVerified = true,
                    summary = report.summary
                )
            )

            if (notificationsEnabled &&
                report.succeededCount > 0 &&
                PermissionHelper.hasNotificationPermission(app)
            ) {
                ScheduledCleanWorker.postCompletionNotification(app, report.measuredFreedBytes, report.succeededCount)
            }

            if (scan != null) {
                persistSnapshotsAndRefreshWidget(
                    scanResult = scan,
                    report = report,
                    forceDbSnapshot = true
                )
            }
        }

        _uiState.update {
            it.copy(
                lastReport = report,
                statusMessage = if (autoLaunchPkg != null) {
                    "Android App-Info geöffnet – tippe dort auf ‚Speicher & Cache‘ → ‚Cache leeren‘ (oder Auto-Cache-Assistent aktivieren)."
                } else {
                    report.summary
                },
                pendingAutoLaunchFallbackPackage = autoLaunchPkg
            )
        }
        if (autoLaunchPkg == null) {
            launchFullScan(clearStatusMessage = false, includeDuplicates = false)
        }
    }

    fun startAccessibilityCacheQueue(packages: List<String>) {
        val distinctPkgs = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (distinctPkgs.isEmpty()) return
        if (_uiState.value.isCleaning || activeCleanJob?.isActive == true) return
        activeCleanJob = viewModelScope.launch {
            var isShizukuPath = false
            try {
                val shizukuUiAuto = withContext(Dispatchers.IO) {
                    app.shizukuBridge.ensureCapabilitiesProbed()
                    app.shizukuBridge.refreshConnectionState() == ShizukuConnectionState.CONNECTED_READY &&
                        app.shizukuBridge.isUiAutomationSupported()
                }
                val accessibilityReady = AccessibilityCacheAutomationBus.isServiceConnected()
                if (!shizukuUiAuto && !accessibilityReady) {
                    _uiState.update {
                        it.copy(
                            statusMessage = "Auto-Cache-Assistent ist nicht aktiv – bitte Shizuku verbinden oder Bedienungshilfe aktivieren."
                        )
                    }
                    return@launch
                }

                val planId = "auto_${System.currentTimeMillis()}"
                val scan = _uiState.value.scanResult
                val currentSettings = app.settingsRepository.currentSettings()
                val (beforeAvailable, beforeCaches) = withContext(Dispatchers.IO) {
                    app.scannerEngine.measureAvailableDataBytes() to
                        app.scannerEngine.measureAppCaches(distinctPkgs)
                }
                val existingReport = _uiState.value.lastReport
                val baseReport = existingReport?.copy(planId = planId) ?: CleaningExecutionReport(
                    planId = planId,
                    startedAtMillis = System.currentTimeMillis(),
                    finishedAtMillis = System.currentTimeMillis(),
                    availableBeforeBytes = beforeAvailable,
                    availableAfterBytes = beforeAvailable,
                    measuredFreedBytes = 0L,
                    estimatedFreedBytes = distinctPkgs.sumOf { beforeCaches[it] ?: 0L },
                    succeededCount = 0,
                    failedCount = 0,
                    fallbackRequiredPackages = distinctPkgs,
                    summary = "Auto-Cache-Assistent gestartet…",
                    logs = emptyList()
                )
                val placeholderPlan = DryRunPlan(
                    planId = planId,
                    createdAtMillis = System.currentTimeMillis(),
                    actions = emptyList(),
                    skippedItems = emptyList(),
                    totalEstimatedBytes = baseReport.estimatedFreedBytes,
                    usesShizuku = shizukuUiAuto,
                    dryRunReviewed = true
                )
                val pending = PendingAccessibilityAutomation(
                    plan = placeholderPlan,
                    baseReport = baseReport,
                    triggerSource = TRIGGER_SELECTIVE_APP,
                    beforeAvailableBytes = beforeAvailable,
                    beforeCacheByPackage = beforeCaches,
                    scanSnapshot = scan,
                    notificationsEnabled = currentSettings.notificationsEnabled
                )

                if (shizukuUiAuto) {
                    isShizukuPath = true
                    _uiState.update {
                        it.copy(
                            isCleaning = true,
                            cleaningProgressFraction = 0.05f,
                            cleaningStatusText = "Shizuku Auto-Cache leert ${distinctPkgs.size} App(s)…",
                            statusMessage = "Shizuku Auto-Cache leert ${distinctPkgs.size} App(s) automatisch…"
                        )
                    }
                    runShizukuSettingsAutoClean(pending, distinctPkgs)
                } else {
                    val started = AccessibilityCacheAutomationBus.startQueue(planId, distinctPkgs)
                    if (!started) {
                        _uiState.update {
                            it.copy(statusMessage = "Auto-Cache-Assistent konnte nicht gestartet werden.")
                        }
                        return@launch
                    }
                    pendingAccessibilityAutomation = pending
                    _uiState.update {
                        it.copy(
                            pendingAutoLaunchFallbackPackage = distinctPkgs.first(),
                            statusMessage = "Auto-Cache-Assistent leert ${distinctPkgs.size} App(s) automatisch…"
                        )
                    }
                }
            } finally {
                if (activeCleanJob === coroutineContext[Job]) {
                    activeCleanJob = null
                }
                if (isShizukuPath) {
                    _uiState.update {
                        it.copy(
                            isCleaning = false,
                            cleaningProgressFraction = 0f,
                            cleaningStatusText = ""
                        )
                    }
                }
            }
        }
    }

    private suspend fun runShizukuSettingsAutoClean(
        pending: PendingAccessibilityAutomation,
        packages: List<String>
    ) {
        val distinctPkgs = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (distinctPkgs.isEmpty()) return

        pendingAccessibilityAutomation = pending
        AccessibilityCacheAutomationBus.beginExternalDiagnosticTrace(
            "SHIZUKU-AUTO-START: plan=${pending.plan.planId}, pkgs=${distinctPkgs.joinToString(",")}"
        )

        val gateway = object : ShizukuUiAutomationGateway {
            override suspend fun openAppDetailsSettings(packageName: String): Boolean {
                val res = app.shizukuBridge.openAppDetailsSettings(
                    packageName = packageName,
                    excludedPackages = emptySet(),
                    managedProfilePackages = emptySet()
                )
                if (res.success) return true
                return PermissionHelper.launchIntentSafely(
                    app,
                    PermissionHelper.createNativeAppDetailsIntent(packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                )
            }

            override suspend fun executeStep(stepAction: String): String {
                val res = app.shizukuBridge.executeVerifiedSettingsCacheStep(stepAction)
                return if (res.exitCode == 126) "ERROR;${res.output}" else res.output
            }

            override suspend fun bringAppToForeground(): Boolean =
                app.shizukuBridge.bringCleanDroidToForeground().success

            override suspend fun readCacheBytes(packageName: String): Long? =
                runCatching { app.scannerEngine.measureAppCaches(listOf(packageName))[packageName] }.getOrNull()
        }

        try {
            val automation = ShizukuSettingsCacheAutomation(
                gateway = gateway,
                onProgress = { idx, total, pkg ->
                    val fraction = if (total > 0) (idx.toFloat() / total).coerceIn(0f, 1f) else 0f
                    _uiState.update {
                        it.copy(
                            cleaningProgressFraction = fraction,
                            cleaningStatusText = "Shizuku Auto-Cache (${idx + 1}/$total): $pkg"
                        )
                    }
                }
            )
            val result = withContext(Dispatchers.IO) {
                automation.runQueue(pending.plan.planId, distinctPkgs)
            }
            finalizeAutomationResult(pending, result, viaShizuku = true)
        } finally {
            if (pendingAccessibilityAutomation?.plan?.planId == pending.plan.planId) {
                pendingAccessibilityAutomation = null
            }
        }
    }

    private suspend fun onAccessibilityAutomationCompleted(
        result: AccessibilityCacheAutomationBus.AutomationResult
    ) {
        val pending = pendingAccessibilityAutomation ?: return
        if (pending.plan.planId != result.planId) return
        pendingAccessibilityAutomation = null
        finalizeAutomationResult(pending, result, viaShizuku = false)
    }

    private suspend fun finalizeAutomationResult(
        pending: PendingAccessibilityAutomation,
        result: AccessibilityCacheAutomationBus.AutomationResult,
        viaShizuku: Boolean
    ) {
        if (pendingAccessibilityAutomation?.plan?.planId == pending.plan.planId) {
            pendingAccessibilityAutomation = null
        }

        delay(AUTO_CACHE_SETTLE_DELAY_MS)
        val (afterAvailable, afterCaches) = withContext(Dispatchers.IO) {
            app.scannerEngine.measureAvailableDataBytes() to
                app.scannerEngine.measureAppCaches(result.requestedPackages)
        }

        val cacheDelta = result.requestedPackages.sumOf { pkg ->
            val before = pending.beforeCacheByPackage[pkg] ?: 0L
            val after = afterCaches[pkg] ?: before
            (before - after).coerceAtLeast(0L)
        }
        val statFsDelta = (afterAvailable - pending.beforeAvailableBytes).coerceAtLeast(0L)
        val totalMeasuredFreed = (afterAvailable - pending.baseReport.availableBeforeBytes)
            .coerceAtLeast(pending.baseReport.measuredFreedBytes + statFsDelta)
        val totalCacheDelta = pending.baseReport.measuredCacheDeltaBytes + cacheDelta

        val okTag = if (viaShizuku) "OK [Shizuku Auto-Cache]" else "OK [Auto-Cache-Assistent]"
        val fallbackTag = if (viaShizuku) "FALLBACK [Shizuku Auto-Cache]" else "FALLBACK [Auto-Cache-Assistent]"
        val autoLogs = buildList {
            addAll(result.diagnosticLogs)
            result.clearedPackages.forEach { add("$okTag: $it") }
            result.alreadyEmptyPackages.forEach { add("OK [Bereits leer]: $it") }
            result.failedPackages.forEach { add("$fallbackTag: $it") }
        }
        val totalSucceeded = ShizukuSettingsCacheAutomation.computeDeduplicatedSucceededCount(
            baseSucceededCount = pending.baseReport.succeededCount,
            baseLogs = pending.baseReport.logs,
            clearedPackages = result.clearedPackages,
            alreadyEmptyPackages = result.alreadyEmptyPackages
        )
        val totalFailed = pending.baseReport.failedCount + result.failedPackages.size
        val headlineBytes = maxOf(totalMeasuredFreed, totalCacheDelta)
        val abortSuffix = if (result.abortedByUser) " (abgebrochen)" else ""

        val updatedReport = pending.baseReport.copy(
            finishedAtMillis = System.currentTimeMillis(),
            availableAfterBytes = afterAvailable,
            measuredFreedBytes = totalMeasuredFreed,
            measuredCacheDeltaBytes = totalCacheDelta,
            succeededCount = totalSucceeded,
            failedCount = totalFailed,
            fallbackRequiredPackages = result.failedPackages,
            summary = "$totalSucceeded bereinigt, $totalFailed offen/Fehler$abortSuffix, Cache/Speicher frei: ${CleanDroidFormatters.formatBytes(headlineBytes)}",
            logs = pending.baseReport.logs + autoLogs
        )

        if (totalSucceeded > 0 || !result.abortedByUser) {
            app.database.historyDao().insert(
                CleaningHistoryEntity(
                    timestampMillis = updatedReport.finishedAtMillis,
                    triggerSource = pending.triggerSource,
                    measuredFreedBytes = updatedReport.measuredFreedBytes,
                    estimatedFreedBytes = updatedReport.estimatedFreedBytes,
                    itemsCleanedCount = updatedReport.succeededCount,
                    shizukuUsed = pending.plan.usesShizuku,
                    dryRunVerified = true,
                    summary = updatedReport.summary
                )
            )
            if (pending.notificationsEnabled &&
                updatedReport.succeededCount > 0 &&
                PermissionHelper.hasNotificationPermission(app)
            ) {
                ScheduledCleanWorker.postCompletionNotification(
                    app,
                    maxOf(updatedReport.measuredFreedBytes, updatedReport.measuredCacheDeltaBytes),
                    updatedReport.succeededCount
                )
            }
            pending.scanSnapshot?.let { snap ->
                persistSnapshotsAndRefreshWidget(
                    scanResult = snap,
                    report = updatedReport,
                    forceDbSnapshot = true
                )
            }
        }

        _uiState.update {
            it.copy(
                lastReport = updatedReport,
                statusMessage = updatedReport.summary
            )
        }
        refreshAppCaches(result.requestedPackages)
    }

    fun consumeAutoLaunchFallbackPackage(packageName: String) {
        _uiState.update { state ->
            if (state.pendingAutoLaunchFallbackPackage == packageName) {
                state.copy(pendingAutoLaunchFallbackPackage = null)
            } else {
                state
            }
        }
    }

    fun refreshAppCaches(packages: Collection<String>) {
        val targets = packages.filter { it.isNotBlank() }.toSet()
        if (targets.isEmpty()) return
        viewModelScope.launch {
            val (updatedCaches, availableBytes) = withContext(Dispatchers.IO) {
                app.scannerEngine.measureAppCaches(targets) to
                    app.scannerEngine.measureAvailableDataBytes()
            }
            _uiState.update { state ->
                val scan = state.scanResult ?: return@update state
                val updatedApps = scan.apps.map { appInfo ->
                    val measuredCache = updatedCaches[appInfo.packageName]
                    if (measuredCache != null) appInfo.copy(cacheBytes = measuredCache) else appInfo
                }
                val safeFileBytes = scan.files.filter { it.eligibleForSafeAutoClean }.sumOf { it.sizeBytes }
                val safeCacheBytes = ScannerAggregationHelper.calculateSafeCacheBytes(updatedApps)
                val usedBytes = (scan.storageOverview.totalBytes - availableBytes).coerceAtLeast(0L)
                val updatedOverview = scan.storageOverview.copy(
                    availableBytes = availableBytes,
                    usedBytes = usedBytes,
                    safeReclaimableBytes = safeFileBytes + safeCacheBytes
                )
                state.copy(
                    scanResult = scan.copy(
                        storageOverview = updatedOverview,
                        apps = updatedApps
                    )
                )
            }
        }
    }

    fun restoreQuarantineItem(item: QuarantineItemEntity) {
        viewModelScope.launch {
            try {
                when (val result = app.quarantineManager.restoreItem(item)) {
                    is QuarantineManager.RestoreResult.Restored -> {
                        _uiState.update {
                            it.copy(statusMessage = "Wiederhergestellt: ${result.restoredPath}")
                        }
                        launchFullScan(clearStatusMessage = false)
                    }
                    is QuarantineManager.RestoreResult.Failed -> {
                        _uiState.update {
                            it.copy(statusMessage = "Wiederherstellung fehlgeschlagen: ${result.reason}")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Wiederherstellung fehlgeschlagen: ${e.message ?: e::class.simpleName}")
                }
            } finally {
                // Quarantine flow updates automatically via Room observation
            }
        }
    }

    fun purgeQuarantineItem(item: QuarantineItemEntity) {
        viewModelScope.launch {
            try {
                val purged = app.quarantineManager.purgeItem(item)
                _uiState.update {
                    it.copy(
                        statusMessage = if (purged) {
                            "Endgültig gelöscht: ${item.displayName}"
                        } else {
                            "Endgültige Löschung fehlgeschlagen: ${item.displayName}"
                        }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Endgültige Löschung fehlgeschlagen: ${e.message ?: e::class.simpleName}")
                }
            } finally {
                // Quarantine flow updates automatically via Room observation
            }
        }
    }

    fun addExclusion(targetValue: String, ruleType: String, displayLabel: String) {
        val clean = targetValue.trim()
        if (clean.isEmpty()) return
        val normalizedType = ruleType.trim().uppercase()
        viewModelScope.launch {
            try {
                app.database.exclusionDao().upsert(
                    ExclusionRuleEntity(
                        targetValue = clean,
                        ruleType = normalizedType,
                        displayLabel = displayLabel.ifBlank { clean },
                        addedAtMillis = System.currentTimeMillis()
                    )
                )
                recalculateScanExclusionsLocally()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Ausschluss konnte nicht gespeichert werden: ${e.message ?: e::class.simpleName}")
                }
            }
        }
    }

    fun removeExclusion(targetValue: String) {
        viewModelScope.launch {
            try {
                app.database.exclusionDao().deleteByTarget(targetValue)
                recalculateScanExclusionsLocally()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Ausschluss konnte nicht entfernt werden: ${e.message ?: e::class.simpleName}")
                }
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            try {
                app.database.historyDao().clearHistory()
                _uiState.update { it.copy(statusMessage = "Bereinigungshistorie geleert.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Historie konnte nicht geleert werden: ${e.message ?: e::class.simpleName}")
                }
            }
        }
    }

    fun dismissReport() {
        _uiState.update { it.copy(lastReport = null) }
    }

    fun dismissStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun postStatusMessage(msg: String) {
        _uiState.update { it.copy(statusMessage = msg) }
    }

    fun updateSchedule(
        frequency: ScheduleFrequency,
        requireCharging: Boolean = settings.value.scheduleRequireCharging
    ) {
        viewModelScope.launch {
            try {
                app.settingsRepository.setScheduleFrequency(frequency)
                app.settingsRepository.setScheduleRequireCharging(requireCharging)
                ScheduledCleanWorker.schedule(app, frequency, requireCharging)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Zeitplan konnte nicht aktualisiert werden: ${e.message ?: e::class.simpleName}")
                }
            }
        }
    }

    fun updateScheduleCategories(
        caches: Boolean,
        temp: Boolean,
        oldApks: Boolean,
        incompleteDownloads: Boolean
    ) {
        viewModelScope.launch {
            app.settingsRepository.setScheduleCategories(caches, temp, oldApks, incompleteDownloads)
        }
    }

    fun updateNotifications(enabled: Boolean) {
        viewModelScope.launch {
            app.settingsRepository.setNotificationsEnabled(enabled)
        }
    }

    fun updateLargeFileThresholdMb(mb: Long) {
        viewModelScope.launch {
            app.settingsRepository.setLargeFileThresholdMb(mb)
        }
    }

    fun updateOldApkDaysThreshold(days: Long) {
        viewModelScope.launch {
            app.settingsRepository.setOldApkDaysThreshold(days)
        }
    }

    fun updateTempFileMinAgeHours(hours: Long) {
        viewModelScope.launch {
            app.settingsRepository.setTempFileMinAgeHours(hours)
        }
    }

    fun updateExcludeWorkProfile(enabled: Boolean) {
        viewModelScope.launch {
            app.settingsRepository.setExcludeWorkProfile(enabled)
        }
    }

    fun updateTrashModeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            app.settingsRepository.setTrashModeEnabled(enabled)
        }
    }

    fun updateQuarantineRetentionDays(days: Long) {
        viewModelScope.launch {
            app.settingsRepository.setQuarantineRetentionDays(days)
        }
    }

    fun completeOnboarding() {
        viewModelScope.launch {
            app.settingsRepository.setOnboardingCompleted(true)
        }
    }

    fun exportSettingsJson(): String = SettingsBackupCodec.encode(settings.value, exclusions.value)

    fun importSettingsJson(rawJson: String) {
        viewModelScope.launch {
            try {
                val payload = SettingsBackupCodec.decode(rawJson).getOrElse { error ->
                    _uiState.update {
                        it.copy(statusMessage = "Backup-Import fehlgeschlagen: ${error.message ?: "Ungültiges JSON"}")
                    }
                    return@launch
                }
                app.settingsRepository.applyAll(payload.settings)
                ScheduledCleanWorker.schedule(
                    app,
                    payload.settings.scheduleFrequency,
                    payload.settings.scheduleRequireCharging
                )
                val exclusionDao = app.database.exclusionDao()
                for (rule in payload.exclusions) {
                    exclusionDao.upsert(rule)
                }
                recalculateScanExclusionsLocally()
                _uiState.update {
                    it.copy(statusMessage = "Backup importiert (${payload.exclusions.size} Ausschlussregel(n)).")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Backup-Import fehlgeschlagen: ${e.message ?: e::class.simpleName}")
                }
            }
        }
    }

    fun buildDiagnosticsReportText(): String =
        app.diagnosticsEngine.formatReportText(
            checks = _uiState.value.diagnosticChecks,
            automationTrace = AccessibilityCacheAutomationBus.getLastDiagnosticTrace()
        )

    fun buildExecutionLogCopyText(report: CleaningExecutionReport): String = buildString {
        appendLine("CleanDroid Pro – Abschlussbericht")
        appendLine("Zusammenfassung: ${report.summary}")
        appendLine("Real freigegeben (StatFs): ${CleanDroidFormatters.formatBytes(report.measuredFreedBytes)}")
        appendLine("Cache-Delta (StorageStatsManager): ${CleanDroidFormatters.formatBytes(report.measuredCacheDeltaBytes)}")
        appendLine("Gelöschte Dateien: ${CleanDroidFormatters.formatBytes(report.deletedFilesBytes)}")
        appendLine("In Quarantäne: ${report.quarantinedCount}")
        appendLine("Aktionen (Erfolg / Fehler): ${report.succeededCount} / ${report.failedCount}")
        if (report.fallbackRequiredPackages.isNotEmpty()) {
            appendLine("Offene Fallback-Apps: ${report.fallbackRequiredPackages.joinToString(", ")}")
        }
        val extraTrace = AccessibilityCacheAutomationBus.getLastDiagnosticTrace()
            .filter { it !in report.logs }
        val combinedLogs = report.logs + extraTrace
        if (combinedLogs.isNotEmpty()) {
            appendLine()
            appendLine("--- Ausführungsprotokoll (${combinedLogs.size}) ---")
            combinedLogs.forEach { appendLine(it) }
        }
    }.trimEnd()

    fun requestShizukuPermission() {
        when (app.shizukuBridge.requestPermission()) {
            PermissionRequestOutcome.RATIONALE_NEEDED -> {
                _uiState.update { it.copy(shizukuRationaleVisible = true) }
            }
            PermissionRequestOutcome.UNAVAILABLE -> {
                _uiState.update {
                    it.copy(
                        shizukuRationaleVisible = false,
                        statusMessage = "Shizuku-Dienst nicht aktiv – nativer Android-Fallback bleibt bereit."
                    )
                }
            }
            PermissionRequestOutcome.REQUESTED -> {
                _uiState.update { it.copy(shizukuRationaleVisible = false) }
            }
        }
    }

    fun forceRequestShizukuPermission() {
        _uiState.update { it.copy(shizukuRationaleVisible = false) }
        val outcome = app.shizukuBridge.forceRequestPermission()
        if (outcome == PermissionRequestOutcome.UNAVAILABLE) {
            _uiState.update {
                it.copy(statusMessage = "Shizuku-Dienst nicht aktiv – nativer Android-Fallback bleibt bereit.")
            }
        }
    }

    fun dismissShizukuRationale() {
        _uiState.update { it.copy(shizukuRationaleVisible = false) }
    }

    fun refreshShizukuState() {
        app.shizukuBridge.refreshConnectionState()
        runDiagnostics()
    }

    fun runDiagnostics() {
        if (_uiState.value.isRunningDiagnostics) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningDiagnostics = true) }
            try {
                val checks = app.diagnosticsEngine.runAllChecks()
                _uiState.update { it.copy(diagnosticChecks = checks) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(statusMessage = "Diagnose fehlgeschlagen: ${e.message ?: e::class.simpleName}")
                }
            } finally {
                _uiState.update { it.copy(isRunningDiagnostics = false) }
            }
        }
    }

    private suspend fun recalculateScanExclusionsLocally() {
        val currentScan = _uiState.value.scanResult ?: return
        val rules = app.database.exclusionDao().getAllRulesSnapshot()
        val excludedPackages = rules.filter { it.ruleType == "PACKAGE" }.map { it.targetValue }.toSet()
        val excludedPaths = rules.filter { it.ruleType == "PATH" }.map { it.targetValue }.toSet()

        val updatedApps = currentScan.apps.map { appInfo ->
            appInfo.copy(
                isExcluded = appInfo.packageName in excludedPackages || appInfo.packageName == app.packageName,
                isProtectedSystemPackage = appInfo.isProtectedSystemPackage ||
                    ShellCommandValidator.isProtectedPackage(appInfo.packageName)
            )
        }
        val updatedFiles = currentScan.files.map { file ->
            file.copy(isExcluded = FileSafetyGuard.isPathExcluded(file.path, excludedPaths))
        }
        val updatedDuplicates = currentScan.duplicateGroups.map { group ->
            group.copy(
                files = group.files.map { file ->
                    file.copy(isExcluded = FileSafetyGuard.isPathExcluded(file.path, excludedPaths))
                }
            )
        }
        val activeDuplicates = updatedDuplicates.mapNotNull { group ->
            val nonExcluded = group.files.filter { !it.isExcluded }
            if (nonExcluded.size > 1) group.copy(files = nonExcluded) else null
        }
        val updatedMessengerGroups = currentScan.messengerGroups.map { group ->
            val updatedGroupFiles = group.files.map { file ->
                file.copy(isExcluded = FileSafetyGuard.isPathExcluded(file.path, excludedPaths))
            }
            group.copy(
                totalBytes = updatedGroupFiles.filter { !it.isExcluded }.sumOf { it.sizeBytes },
                files = updatedGroupFiles
            )
        }

        val safeFileBytes = updatedFiles
            .filter { it.eligibleForSafeAutoClean }
            .sumOf { it.sizeBytes }
        val safeCacheBytes = ScannerAggregationHelper.calculateSafeCacheBytes(updatedApps)
        val reviewBytes = ScannerAggregationHelper.calculateReviewableBytes(
            scannedFiles = updatedFiles,
            duplicates = activeDuplicates,
            messengerGroups = updatedMessengerGroups
        )

        val updatedOverview = currentScan.storageOverview.copy(
            safeReclaimableBytes = safeFileBytes + safeCacheBytes,
            reviewableBytes = reviewBytes
        )

        val updatedScan = currentScan.copy(
            storageOverview = updatedOverview,
            apps = updatedApps,
            files = updatedFiles,
            duplicateGroups = updatedDuplicates,
            messengerGroups = updatedMessengerGroups
        )
        _uiState.update { it.copy(scanResult = updatedScan) }

        WidgetSnapshotStore.save(
            context = app,
            totalBytes = updatedOverview.totalBytes,
            usedBytes = updatedOverview.usedBytes,
            availableBytes = updatedOverview.availableBytes,
            safeReclaimableBytes = updatedOverview.safeReclaimableBytes,
            updatedAtMillis = System.currentTimeMillis()
        )
        StorageWidgetProvider.requestUpdate(app)
    }

    private suspend fun persistSnapshotsAndRefreshWidget(
        scanResult: FullScanResult,
        report: CleaningExecutionReport?,
        forceDbSnapshot: Boolean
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

        WidgetSnapshotStore.save(
            context = app,
            totalBytes = overview.totalBytes,
            usedBytes = usedBytes,
            availableBytes = availableBytes,
            safeReclaimableBytes = safeReclaimableBytes,
            updatedAtMillis = snapshotTime
        )
        StorageWidgetProvider.requestUpdate(app)

        val snapshotDao = app.database.snapshotDao()
        val latest = snapshotDao.getLatestSnapshot()
        val shouldInsert = forceDbSnapshot ||
            latest == null ||
            (snapshotTime - latest.timestampMillis) >= SNAPSHOT_THROTTLE_MILLIS

        if (shouldInsert) {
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
                .map { appInfo ->
                    AppSizeSnapshotEntity(
                        snapshotTimestampMillis = snapshotTime,
                        packageName = appInfo.packageName,
                        appName = appInfo.appName,
                        totalBytes = appInfo.totalBytes,
                        cacheBytes = appInfo.cacheBytes
                    )
                }
            if (topApps.isNotEmpty()) {
                snapshotDao.insertAppSnapshots(topApps)
            }
            snapshotDao.pruneStorageSnapshotsOlderThan(snapshotTime - STORAGE_SNAPSHOT_RETENTION_MILLIS)
            snapshotDao.pruneAppSnapshotsOlderThan(snapshotTime - APP_SNAPSHOT_RETENTION_MILLIS)
        }
    }

    private companion object {
        const val HOUR_MILLIS = 60L * 60L * 1000L
        const val DAY_MILLIS = 24L * HOUR_MILLIS
        const val SEVEN_DAYS_MILLIS = 7L * DAY_MILLIS
        const val SNAPSHOT_THROTTLE_MILLIS = 30L * 60L * 1000L
        const val STORAGE_SNAPSHOT_RETENTION_MILLIS = 90L * DAY_MILLIS
        const val APP_SNAPSHOT_RETENTION_MILLIS = 30L * DAY_MILLIS
        const val RECENT_STORAGE_SNAPSHOT_LIMIT = 30
        const val TOP_APP_SNAPSHOT_LIMIT = 30
        const val PROGRESS_THROTTLE_MS = 150L
        const val AUTO_CACHE_SETTLE_DELAY_MS = 300L

        const val TRIGGER_MANUAL_ONE_CLICK = "MANUAL_ONE_CLICK"
        const val TRIGGER_SELECTIVE_APP = "SELECTIVE_APP"
        const val TRIGGER_BULK_TRIM_CACHES = "TRIM_CACHES"
        const val TRIGGER_MANUAL_REVIEW = "MANUAL_REVIEW"
    }
}

class CleanDroidViewModelFactory(
    private val app: CleanDroidApplication
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return CleanDroidViewModel(app) as T
    }
}
